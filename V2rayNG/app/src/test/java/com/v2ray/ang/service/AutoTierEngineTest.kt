package com.v2ray.ang.service

import com.v2ray.ang.core.CoreServiceManager.RunningVpn
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCheckKind
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierDiscoveryCoverage
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistory
import com.v2ray.ang.dto.TierNextCheck
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierProbeResult
import com.v2ray.ang.dto.TierWaitReason
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.RefreshBinding
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class VirtualClock {
    private data class Waiter(val wakeAt: Long, val seq: Long, val cont: CompletableDeferred<Unit>) : Comparable<Waiter> {
        override fun compareTo(other: Waiter): Int =
            compareValuesBy(this, other, Waiter::wakeAt, Waiter::seq)
    }

    var now: Long = 0L
        private set
    private var seq = 0L
    private val waiters = PriorityQueue<Waiter>()

    suspend fun sleep(ms: Long) {
        if (ms <= 0L) {
            yield()
            return
        }
        val waiter = synchronized(this) {
            Waiter(now + ms, ++seq, CompletableDeferred()).also { waiters.add(it) }
        }
        try {
            waiter.cont.await()
        } finally {
            synchronized(this) { waiters.remove(waiter) }
        }
    }

    suspend fun advanceBy(ms: Long) = advanceUntil(now + ms)

    suspend fun advanceUntil(target: Long) {
        drain()
        while (true) {
            val next = synchronized(this) {
                while (waiters.peek()?.cont?.isCancelled == true) waiters.poll()
                val head = waiters.peek()
                if (head != null && head.wakeAt <= target) waiters.poll() else null
            } ?: break
            now = maxOf(now, next.wakeAt)
            next.cont.complete(Unit)
            drain()
        }
        now = maxOf(now, target)
        drain()
    }

    suspend fun drain() {
        repeat(64) { yield() }
    }
}

internal class FakeAutoTierEnv(
    private val clock: VirtualClock,
    var settings: AutoTierSettings,
    var groups: List<TierGroup>,
    initialActive: String,
    initialNetwork: Any = "wifi1"
) : AutoTierEnv {
    val profiles = mutableMapOf<String, ProfileItem>()
    var refresh: RefreshBinding? = null
    var active: String = initialActive
    var runToken: Any = Any()
    private var manualSelection: Any? = null
    var network: Any? = initialNetwork
    var ready: Boolean = true
    var reloading: Boolean = false
    var handoverVersion: Long = 0L
    var switchSucceeds: Boolean = true
    var triggerRollbackOnFail: Boolean = false
    var useLimiter: Boolean = true
    var checkUrl = "https://check.example/first"
    override fun delayTestUrl() = checkUrl
    val signals = MutableStateFlow(TierSignal(initialNetwork, true, 0L))
    val switches = mutableListOf<Triple<Long, String, String>>()
    // Keep the original probe order assertions separate from the active Google requests.
    // downloads below records every download attempt, including both active addresses.
    val probeLog = mutableListOf<Triple<Long, String, Boolean>>()
    val limiter = NativeProbeLimiter(AutoTierPolicy.MAX_CANDIDATES, clock::sleep)
    private val activeNativeNow = AtomicInteger(0)
    val maxObservedNativeConcurrency = AtomicInteger(0)
    var probeHandler: suspend (network: Any, guid: String, download: Boolean) -> TierSample =
        { _, _, _ -> TierSample(100L, ProbeOutcome.OK) }
    var googleHandler: (suspend (guid: String) -> TierSample)? = null
    val downloads = mutableListOf<Triple<Long, String, TierDownload>>()

    fun startCore(selected: List<String> = settings.groupIds) {
        val content = """{"inbounds":[],"outbounds":[{"tag":"proxy"}],"routing":{"rules":[]}}"""
        runToken = RunningVpn(active, profiles.getValue(active), content).start(selected, null, { throw it }) {}
    }

    init {
        for (g in groups) {
            for (id in g.profiles) {
                profiles[id] = ProfileItem(configType = EConfigType.VLESS, subscriptionId = g.id, server = "$id.example")
            }
        }
    }

    fun setNetwork(net: Any?, isReady: Boolean, bumpHandover: Boolean = false) {
        network = net
        ready = isReady
        if (bumpHandover) {
            handoverVersion++
            runToken = Any()
        }
        signals.value = signals.value.copy(network = net, ready = isReady, handover = handoverVersion)
    }

    fun setPaused(paused: Boolean) {
        settings = settings.copy(paused = paused)
        signals.value = signals.value.copy(pause = signals.value.pause + 1)
    }

    /** A real rollback starts a new core session. */
    var rollbackRenewsRun = true
    val rollbackTimes = mutableListOf<Long>()

    fun selectManually(guid: String) {
        manualSelection = Any()
        active = guid
        runToken = Any()
    }

    fun updateProfileVersion(guid: String, newServer: String) {
        val old = checkNotNull(profiles[guid])
        profiles[guid] = old.copy(server = newServer)
    }

    override fun isTransientlyUnavailable(): Boolean = reloading

    override fun inFlightNativeProbes(): Int = limiter.inFlight

    override fun snapshot(): TierSnapshot? {
        if (reloading || !ready) return null
        val net = network ?: return null
        if (!settings.enabled && refresh?.target == null) return null
        val cfg = profiles[active]?.takeIf(AutoTierPolicy::isEligibleProfile) ?: return null
        val activeGroups = groups.filter { it.id in settings.groupIds }.map { group ->
            group.copy(profiles = group.profiles.filterNot { it == refresh?.rejected })
        }
        if (refresh != null) return TierSnapshot(
            runToken, active, cfg, net, settings, activeGroups, delayTestUrl(), manualSelection, refresh,
        )
        if (activeGroups.none { g -> g.profiles.any { it != active } }) return null
        return TierSnapshot(runToken, active, cfg, net, settings, activeGroups, delayTestUrl(), manualSelection)
            .takeIf { it.contains(active, cfg) }
    }

    override fun eligible(guid: String): ProfileItem? =
        profiles[guid]?.takeIf(AutoTierPolicy::isEligibleProfile)

    override suspend fun measure(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        download: TierDownload?,
        onData: () -> Unit
    ): TierSample {
        if (download != null) downloads.add(Triple(clock.now, guid, download))
        if (guid != active || download != TierDownload.GOOGLE) probeLog.add(Triple(clock.now, guid, download != null))
        suspend fun attempt(): TierSample {
            val result = if (download == TierDownload.GOOGLE) {
                googleHandler?.invoke(guid) ?: if (guid == active) TierSample(-1L, ProbeOutcome.ERROR)
                    else probeHandler(snapshot.network, guid, true)
            } else probeHandler(snapshot.network, guid, download != null)
            return result.copy(download = download)
        }
        if (!useLimiter) return attempt()
        var sample = TierSample(-1L, ProbeOutcome.TIMEOUT)
        var timedOut = false
        limiter.measure(workers, snapshot.settings.timeoutSeconds * 1000L, { timedOut = true }) {
            val current = activeNativeNow.incrementAndGet()
            maxObservedNativeConcurrency.accumulateAndGet(current, ::maxOf)
            try {
                sample = attempt()
                sample.elapsed
            } finally {
                activeNativeNow.decrementAndGet()
            }
        }
        return if (timedOut) TierSample(-1L, ProbeOutcome.TIMEOUT, download) else sample
    }

    var failTarget: String? = null

    override fun rejectRefresh(refresh: RefreshBinding): Boolean {
        if (this.refresh != refresh) return false
        this.refresh = refresh.afterFailure()
        return true
    }

    override fun switch(
        snapshot: TierSnapshot,
        target: String,
        candidate: ProfileItem,
        onRestored: () -> Unit,
        valid: () -> Boolean
    ): Boolean {
        if (!valid()) return false
        if (!switchSucceeds || target == failTarget) {
            if (triggerRollbackOnFail) {
                if (rollbackRenewsRun) runToken = Any()
                onRestored()
            }
            rollbackTimes.add(clock.now)
            return false
        }
        refresh = null
        switches.add(Triple(clock.now, active, target))
        active = target
        runToken = Any()
        return true
    }

    override fun canCommit(snapshot: TierSnapshot, target: String, candidate: ProfileItem): Boolean {
        return !reloading && ready && settings == snapshot.settings && network == snapshot.network && runToken === snapshot.run &&
            active == snapshot.active && eligible(active) == snapshot.config && eligible(target) == candidate
    }

    override fun searching(active: Boolean) {}
}

class AutoTierEngineTest {
    private val pauseGroups = listOf(TierGroup("main", listOf("a")), TierGroup("reserve", listOf("r")))
    private val pauseSettings = AutoTierSettings(groupIds = listOf("main", "reserve"))

    private fun pauseTest(
        active: String,
        settings: AutoTierSettings = pauseSettings,
        body: suspend (VirtualClock, FakeAutoTierEnv, TierJournal) -> Unit
    ) = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val env = FakeAutoTierEnv(clock, settings, pauseGroups, active)
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            body(clock, env, journal)
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun FakeAutoTierEnv.displace(target: String? = null) {
        profiles["m"] = profiles.getValue("a").copy(server = "new.example")
        groups = listOf(TierGroup("main", listOf("m")), pauseGroups.last())
        refresh = RefreshBinding("a", "source", "main", "m", target, null)
    }

    @Test
    fun `removed row skips active checks and prefers a slower working primary over a faster reserve`() =
        pauseTest("a") { clock, env, _ ->
            env.displace()
            env.probeHandler = { _, id, download ->
                assertTrue(download)
                if (id == "m") clock.sleep(500)
                TierSample(100, ProbeOutcome.OK)
            }
            clock.advanceBy(600)
            assertEquals("m", env.active)
            assertTrue(env.probeLog.none { it.second == "a" })
        }

    @Test
    fun `deletion retains tunnel while all candidates fail then accepts a tested reserve`() =
        pauseTest("a") { clock, env, _ ->
            env.displace()
            env.probeHandler = { _, id, download ->
                if (clock.now > 0 && id == "r" && download) TierSample(100, ProbeOutcome.OK)
                else TierSample(-1L, ProbeOutcome.ERROR)
            }
            clock.advanceBy(4_999)
            assertEquals("a", env.active)
            clock.advanceBy(1_000)
            assertEquals("r", env.active)
        }

    @Test
    fun `removed row cannot bypass pin or a later manual selection`() =
        pauseTest("a", pauseSettings.copy(paused = true)) { clock, env, _ ->
            env.displace()
            clock.advanceBy(20_000)
            assertTrue(env.probeLog.isEmpty())
            env.probeHandler = { _, _, _ ->
                clock.sleep(1_000)
                TierSample(100, ProbeOutcome.OK)
            }
            env.setPaused(false)
            clock.advanceBy(500)
            env.refresh = null
            env.selectManually("r")
            clock.advanceBy(2_000)
            assertTrue(env.switches.isEmpty())
            assertEquals("r", env.active)
        }

    @Test
    fun `stop while testing replacements cannot publish a late download`() = runBlocking {
        val clock = VirtualClock()
        val env = FakeAutoTierEnv(clock, pauseSettings, pauseGroups, "a")
        env.displace()
        env.probeHandler = { _, _, _ ->
            withContext(NonCancellable) { clock.sleep(1_000) }
            TierSample(100, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(500)
        assertTrue(env.probeLog.isNotEmpty())
        job.cancel()
        clock.advanceBy(1_000)
        job.join()
        assertTrue(env.switches.isEmpty())
    }

    @Test
    fun `a failed rotation resumes automatic testing without the rejected candidate`() = pauseTest("a") { clock, env, _ ->
        env.displace("m")
        env.failTarget = "m"
        env.triggerRollbackOnFail = true
        env.rollbackRenewsRun = true
        env.probeHandler = { _, _, _ -> TierSample(100, ProbeOutcome.OK) }
        clock.advanceBy(1_000)
        assertEquals(1, env.rollbackTimes.size)
        assertEquals("r", env.active)
        assertTrue(env.probeLog.none { it.second == "m" })
    }

    @Test
    fun `a failed reload restores once and a later revision can retry`() = pauseTest("a", pauseSettings.copy(paused = true)) { clock, env, _ ->
        env.displace("m")
        env.switchSucceeds = false
        env.triggerRollbackOnFail = true
        clock.advanceBy(20_000)
        assertEquals("a", env.active)
        assertEquals(1, env.rollbackTimes.size)
        assertTrue(env.probeLog.isEmpty())
        env.displace("m")
        env.switchSucceeds = true
        env.setPaused(true) // The daemon receives the subscription publication signal even while pinned.
        clock.advanceBy(6_000)
        assertEquals("m", env.active)
    }

    @Test
    fun `same node reload preserves pin and does not search for a different server`() =
        pauseTest("a", pauseSettings.copy(paused = true)) { clock, env, _ ->
            env.displace("m")
            clock.advanceBy(10_000)
            assertEquals("m", env.active)
            assertTrue(env.settings.paused)
            assertTrue(env.probeLog.isEmpty())
        }

    @Test
    fun `manual backup start waits for both primary checks without a network change`() =
        pauseTest("r") { clock, env, _ ->
            clock.advanceUntil(44_999)
            assertFalse(env.probeLog.any { it.second == "a" && it.third })
            clock.advanceUntil(54_999)
            assertEquals("r", env.active)
            clock.advanceUntil(55_000)
            assertEquals(listOf(Triple(55_000L, "r", "a")), env.switches)
        }

    @Test
    fun `same network failure requires two misses before moving to the reserve`() =
        pauseTest("a") { clock, env, _ ->
            env.probeHandler = { _, guid, _ ->
                if (guid == "a" && clock.now > 0) TierSample(-1L, ProbeOutcome.ERROR)
                else TierSample(100L, ProbeOutcome.OK)
            }
            clock.advanceUntil(19_999)
            assertEquals("a", env.active)
            clock.advanceUntil(20_000)
            assertEquals(listOf(Triple(20_000L, "a", "r")), env.switches)
        }

    @Test
    fun `a pinned server is never probed or replaced even when it is dead and the network changes`() =
        pauseTest("a", pauseSettings.copy(paused = true)) { clock, env, journal ->
            env.probeHandler = { _, guid, _ ->
                if (guid == "a") TierSample(-1, ProbeOutcome.ERROR) else TierSample(50, ProbeOutcome.OK)
            }
            clock.advanceBy(600_000)
            env.setNetwork("lte", true)
            clock.advanceBy(600_000)
            env.setNetwork("lte", true, bumpHandover = true)
            clock.advanceBy(600_000)
            assertEquals(emptyList<Any>(), env.probeLog)
            assertEquals(emptyList<Any>(), env.switches)
            assertEquals(TierPhase.UNKNOWN, journal.reply(TierCursor(), clock::now).status.phase)
        }

    @Test
    fun `pausing during a failover search cancels it and resuming checks at once`() = pauseTest("a") { clock, env, journal ->
        env.probeHandler = { _, guid, _ ->
            if (guid == "a") TierSample(-1, ProbeOutcome.ERROR) else {
                clock.sleep(3_000)
                TierSample(50, ProbeOutcome.OK)
            }
        }
        clock.advanceUntil(6_000)
        assertEquals("r", env.probeLog.last().second)
        assertEquals(TierPhase.SEARCHING, journal.reply(TierCursor(), clock::now).status.phase)
        env.setPaused(true)
        clock.drain()
        val probes = env.probeLog.size
        clock.advanceUntil(100_000)
        assertEquals(probes, env.probeLog.size)
        assertEquals(emptyList<Any>(), env.switches)

        env.setPaused(false)
        clock.drain()
        assertEquals(Triple(100_000L, "a", true), env.probeLog[probes])
        clock.advanceUntil(110_000)
        assertEquals(listOf("a" to "r"), env.switches.map { it.second to it.third })
    }

    @Test
    fun `pausing between recovery confirmations drops the first success`() = pauseTest("r") { clock, env, journal ->
        while (!journal.snapshot().confirming && clock.now < 300_000) clock.advanceBy(500)
        assertTrue(journal.snapshot().confirming)
        env.setPaused(true)
        clock.drain()
        assertFalse(journal.snapshot().confirming)
        val probes = env.probeLog.size
        clock.advanceBy(600_000)
        assertEquals(probes, env.probeLog.size)
        assertEquals("r", env.active)

        val resumedAt = clock.now
        env.setPaused(false)
        clock.advanceBy(20_000)
        assertEquals(resumedAt, env.probeLog[probes].first)
        assertEquals("r", env.active)
        clock.advanceBy(300_000)
        assertEquals("a", env.active)
    }

    @Test
    fun `a stored pause stops the switch even before its signal arrives`() = pauseTest("a") { clock, env, _ ->
        env.probeHandler = { _, guid, _ ->
            if (guid == "a") TierSample(-1, ProbeOutcome.ERROR) else {
                env.settings = env.settings.copy(paused = true)
                TierSample(50, ProbeOutcome.OK)
            }
        }
        clock.advanceBy(60_000)
        assertEquals("r", env.probeLog.last().second)
        assertEquals(emptyList<Any>(), env.switches)
    }

    @Test
    fun `a network change during the pause does not shortcut the failover after resuming`() =
        pauseTest("a") { clock, env, _ ->
            clock.advanceUntil(1_000)
            env.setPaused(true)
            clock.drain()
            env.setNetwork("lte", true)
            clock.advanceUntil(600_000)
            env.probeHandler = { _, guid, _ ->
                if (guid == "a") TierSample(-1, ProbeOutcome.ERROR) else TierSample(50, ProbeOutcome.OK)
            }
            val probes = env.probeLog.size
            env.setPaused(false)
            clock.advanceUntil(604_999)
            assertEquals(Triple(600_000L, "a", true), env.probeLog[probes])
            assertEquals(emptyList<Any>(), env.switches)
            clock.advanceUntil(606_000)
            assertEquals(listOf("a" to "r"), env.switches.map { it.second to it.third })
        }

    @Test
    fun `every pause version change reaches the engine as a new signal`() = runBlocking {
        val pause = MutableStateFlow(0L)
        val seen = mutableListOf<TierSignal>()
        val job = launch { tierSignals(MutableStateFlow("wifi"), MutableStateFlow(4L), pause).collect { seen.add(it) } }
        repeat(20) { yield() }
        pause.value = 1L
        repeat(20) { yield() }
        job.cancelAndJoin()
        assertEquals(listOf(TierSignal("wifi", true, 4L, 0L), TierSignal("wifi", true, 4L, 1L)), seen)
    }

    @Test
    fun `resuming a healthy server does not wait for the idle interval`() = pauseTest("a") { clock, env, _ ->
        clock.advanceUntil(10_000)
        env.setPaused(true)
        clock.advanceUntil(12_000)
        val probes = env.probeLog.size
        env.setPaused(false)
        clock.drain()
        assertEquals(12_000L, env.probeLog[probes].first)
        assertEquals("a", env.probeLog[probes].second)
    }

    private fun TierJournal.snapshot(): TierHistory {
        val (status, events) = reply(TierCursor()) { 0L }
        return TierHistory(requireNotNull(events), status.nextRecovery, status.confirming, status.cursor.version)
    }

    @Test
    fun `status follows the engine including unlogged discovery and loss of a usable snapshot`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("g", listOf("a", "b")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("g")), groups, "a")
        env.probeHandler = { _, guid, _ ->
            clock.sleep(if (guid == "a") 50 else 100)
            if (guid == "a") TierSample(50, ProbeOutcome.OK) else TierSample(-1, ProbeOutcome.TLS)
        }
        val engine = AutoTierEngine(env, journal, clock::now, { 10_000L + clock.now }, clock::sleep)
        fun status() = journal.reply(TierCursor(), clock::now).status
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            assertEquals(TierPhase.EVALUATING, status().phase)
            assertNull(status().lastProbe)
            clock.advanceBy(75)
            assertEquals(TierProbeResult(50, ProbeOutcome.OK), status().lastProbe)
            clock.advanceBy(75)
            val active = journal.reply(TierCursor(), clock::now)
            assertEquals(TierPhase.DISCOVERING, active.status.phase)
            assertEquals(TierProbeResult(100, ProbeOutcome.OK), active.status.lastProbe)
            assertEquals(10_100L, requireNotNull(active.events).first().time)
            clock.advanceBy(100)
            val idle = journal.reply(active.status.cursor, clock::now)
            assertNull(idle.events)
            assertEquals(TierPhase.WAITING, idle.status.phase)
            assertEquals(1, idle.status.currentTier)
            assertEquals(TierDiscoveryCoverage(1, 1, 1, 0, 1), idle.status.discovery)
            assertEquals(TierNextCheck(TierCheckKind.ACTIVE_CYCLE, 15_100L, TierWaitReason.CACHE_EXPIRY), idle.status.nextCheck)
            assertEquals(TierProbeResult(200, ProbeOutcome.TLS), idle.status.lastProbe)
            assertEquals(250L, idle.status.respondedAtElapsedMs)
            env.setNetwork(null, false)
            clock.drain()
            assertEquals(TierPhase.OFFLINE, status().phase)
            assertNull(status().currentTier)
            assertNull(status().discovery)
            assertNull(status().nextCheck)
            env.reloading = true
            env.setNetwork("wifi1", true)
            clock.drain()
            assertEquals(TierPhase.UNKNOWN, status().phase)
            assertNull(status().currentTier)
            assertNull(status().discovery)
            assertNull(status().nextCheck)
            assertEquals(idle.status.lastProbe, status().lastProbe)
        } finally {
            job.cancelAndJoin()
        }
        assertEquals(TierPhase.UNKNOWN, status().phase)
    }

    @Test
    fun `discovery covers only eligible peers of the current tier and refreshes profile identity`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(
            TierGroup("g", listOf("a", "b", "b", "c", "d", "custom", "misplaced")),
            TierGroup("reserve", listOf("r", "s"))
        )
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = groups.map { it.id }), groups, "a")
        env.profiles["custom"] = env.profiles.getValue("custom").copy(configType = EConfigType.CUSTOM)
        env.profiles["misplaced"] = env.profiles.getValue("misplaced").copy(subscriptionId = "other")
        env.probeHandler = { _, guid, _ ->
            if (guid != env.active) clock.sleep(100)
            TierSample(50, ProbeOutcome.OK)
        }
        fun status() = journal.reply(TierCursor(), clock::now).status
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceUntil(99)
            assertEquals(TierDiscoveryCoverage(3, 0, 0, 0, 0), status().discovery)
            val known = status().cursor
            clock.advanceUntil(100)
            val partial = journal.reply(known, clock::now)
            assertNull(partial.events)
            assertEquals(TierDiscoveryCoverage(3, 2, 2, 2, 0), partial.status.discovery)
            assertFalse(requireNotNull(partial.status.discovery).includesActive)
            assertEquals(TierNextCheck(TierCheckKind.DISCOVERY, 1100, TierWaitReason.INITIAL_PAUSE), partial.status.nextCheck)
            clock.advanceUntil(2_300)
            assertEquals(TierDiscoveryCoverage(3, 3, 3, 3, 0), status().discovery)
            env.updateProfileVersion("b", "replacement.example")
            env.profiles.remove("c")
            env.setNetwork("wifi1", true, bumpHandover = true)
            clock.drain()
            assertEquals(TierDiscoveryCoverage(2, 1, 1, 1, 0), status().discovery)
            env.selectManually("r")
            env.setNetwork("wifi1", true, bumpHandover = true)
            clock.drain()
            assertEquals(2, status().currentTier)
            assertEquals(TierDiscoveryCoverage(1, 1, 1, 1, 0), status().discovery)
        } finally {
            job.cancelAndJoin()
        }
        assertNull(status().currentTier)
        assertNull(status().discovery)
        assertNull(status().nextCheck)
    }

    @Test
    fun `discovery ages during sleep without probing and repeated measurements count peers once`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("g", listOf("a", "b", "c")))
        val settings = AutoTierSettings(intervalSeconds = 120, groupIds = listOf("g"))
        val env = FakeAutoTierEnv(clock, settings, groups, "a")
        val cache = TierProbeCache(checkOkTtlMs = 500, failureTtlMs = 300)
        val scheduler = TierDiscoveryScheduler(cache, initialPassMaxProbes = 0)
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep, cache, scheduler)
        env.probeHandler = { _, guid, _ ->
            if (guid != env.active) clock.sleep(100)
            if (guid == "b") TierSample(-1L, ProbeOutcome.ERROR) else TierSample(50L, ProbeOutcome.OK)
        }
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceUntil(400)
            val first = journal.reply(TierCursor(), clock::now).status
            assertEquals(TierDiscoveryCoverage(2, 2, 2, 1, 1), first.discovery)
            assertEquals(TierNextCheck(TierCheckKind.DISCOVERY, 90_100, TierWaitReason.BATCH_INTERVAL), first.nextCheck)
            val probes = env.probeLog.size
            fun coverage() = journal.reply(first.cursor, clock::now).also { assertNull(it.events) }.status.discovery
            clock.advanceBy(1)
            assertEquals(TierDiscoveryCoverage(2, 2, 2, 1, 0), coverage())
            clock.advanceUntil(600)
            assertEquals(1, coverage()?.fresh)
            clock.advanceBy(1)
            assertEquals(TierDiscoveryCoverage(2, 2, 2, 0, 0), coverage())
            assertEquals(probes, env.probeLog.size)
            clock.advanceUntil(90_200)
            assertEquals(TierDiscoveryCoverage(2, 2, 4, 1, 1), coverage())
            env.setNetwork("mobile", true)
            clock.drain()
            assertEquals(TierDiscoveryCoverage(2, 0, 0, 0, 0), journal.reply(TierCursor(), clock::now).status.discovery)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `replacement and removal during refresh invalidate coverage before slots reopen`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("g", listOf("a", "b", "c")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("g")), groups, "a")
        var busy = false
        val observed = object : AutoTierEnv by env {
            override fun inFlightNativeProbes() = if (busy) 2 else env.inFlightNativeProbes()
        }
        val cache = TierProbeCache(checkOkTtlMs = 500)
        val engine = AutoTierEngine(observed, journal, clock::now, clock::now, clock::sleep, cache)
        env.probeHandler = { _, guid, _ ->
            if (guid != env.active) clock.sleep(100)
            TierSample(50L, ProbeOutcome.OK)
        }
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceUntil(650)
            val before = journal.reply(TierCursor(), clock::now).status
            assertEquals(TierPhase.DISCOVERING, before.phase)
            assertEquals(TierDiscoveryCoverage(2, 2, 2, 0, 0), before.discovery)
            env.updateProfileVersion("b", "updated.example")
            env.profiles.remove("c")
            busy = true
            clock.advanceUntil(750)
            val reply = journal.reply(before.cursor, clock::now)
            assertNull(reply.events)
            assertEquals(TierWaitReason.SLOTS_BUSY, reply.status.nextCheck?.reason)
            assertEquals(before.lastProbe, reply.status.lastProbe)
            assertEquals(TierDiscoveryCoverage(1, 0, 0, 0, 0), reply.status.discovery)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `a ranking check does not count as discovery and polling never reloads profiles`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("g", listOf("a", "b", "c")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("g")), groups, "a")
        env.probeHandler = { _, guid, _ -> TierSample(if (guid == "a") 200L else 300L, ProbeOutcome.OK) }
        var reads = 0
        val observed = object : AutoTierEnv by env {
            override fun eligible(guid: String): ProfileItem? {
                reads++
                return env.eligible(guid)
            }
        }
        val engine = AutoTierEngine(observed, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            val initial = journal.reply(TierCursor(), clock::now)
            val checked = requireNotNull(initial.events).filter { it.kind == TierEventKind.CHECK }.map { it.guid }
            assertTrue(checked.containsAll(listOf("b", "c")))
            assertEquals(TierDiscoveryCoverage(2, 0, 0, 0, 0), initial.status.discovery)
            val before = reads
            repeat(100) {
                val reply = journal.reply(initial.status.cursor, clock::now)
                assertNull(reply.events)
                assertEquals(initial.status, reply.status)
            }
            assertEquals(before, reads)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `discovery exactly at the cycle margin is deferred to the active cycle`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("g", listOf("a", "b", "c", "d")))
        val settings = AutoTierSettings(intervalSeconds = 5, groupIds = listOf("g"))
        val env = FakeAutoTierEnv(clock, settings, groups, "a")
        env.probeHandler = { _, guid, _ ->
            if (guid != env.active) clock.sleep(100)
            TierSample(50L, ProbeOutcome.OK)
        }
        val cache = TierProbeCache()
        val scheduler = TierDiscoveryScheduler(cache, initialBatchPauseMs = 4400)
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep, cache, scheduler)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceUntil(4999)
            val plan = journal.reply(TierCursor(), clock::now).status.nextCheck
            assertEquals(TierNextCheck(TierCheckKind.ACTIVE_CYCLE, 5000, TierWaitReason.CYCLE_MARGIN), plan)
            assertFalse(env.probeLog.any { it.second == "d" })
            clock.advanceBy(1)
            assertTrue(env.probeLog.any { it.first == 5000L && it.second == "a" })
        } finally {
            job.cancelAndJoin()
        }
    }

    private fun handoverEnv(clock: VirtualClock): FakeAutoTierEnv {
        val groups = listOf(
            TierGroup("primary", (1..5).map { "p$it" }),
            TierGroup("backup", (1..196).map { "b$it" })
        )
        val settings = AutoTierSettings(10, 2, 4, 20, 60, 16, groups.map { it.id })
        return FakeAutoTierEnv(clock, settings, groups, "p1", "old")
    }

    @Test
    fun `handover retry updates the summary while the first download is still running`() = runBlocking {
        assertEquals(TierProbeResult(3_100L, ProbeOutcome.TLS), handoverRetryStatus())
    }

    @Test
    fun `handover retry cannot update the summary after a network or profile change`() = runBlocking {
        val previous = TierProbeResult(1_100L, ProbeOutcome.OK)
        assertEquals(previous, handoverRetryStatus { it.network = "other" })
        assertEquals(previous, handoverRetryStatus { it.updateProfileVersion("p1", "changed.example") })
    }

    private suspend fun CoroutineScope.handoverRetryStatus(
        beforeCompletion: (FakeAutoTierEnv) -> Unit = {}
    ): TierProbeResult? {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        val journal = TierJournal()
        env.probeHandler = { network, guid, _ ->
            when {
                network == "old" -> TierSample(50L, ProbeOutcome.OK)
                guid != "p1" -> {
                    clock.sleep(100L)
                    TierSample(100L, ProbeOutcome.OK)
                }
                clock.now == 0L -> {
                    clock.sleep(3_900L)
                    TierSample(3_900L, ProbeOutcome.OK)
                }
                else -> {
                    clock.sleep(100L)
                    TierSample(-1L, ProbeOutcome.TLS)
                }
            }
        }
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            env.setNetwork("new", true)
            clock.advanceUntil(3_099L)
            val before = journal.reply(TierCursor(), clock::now).status
            assertEquals(TierProbeResult(1_100L, ProbeOutcome.OK), before.lastProbe)
            assertEquals(2, env.inFlightNativeProbes())
            beforeCompletion(env)
            clock.advanceUntil(3_200L)
            val reply = journal.reply(before.cursor, clock::now)
            assertEquals(1, env.inFlightNativeProbes())
            assertTrue(env.switches.isEmpty())
            assertNull(reply.events)
            return reply.status.lastProbe
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `handover from primary preserves healthy and recovering profiles`() = runBlocking {
        measureHandover(false, "stable", null, 1)
        measureHandover(false, "blip", null, 4)
        measureHandover(false, "slow", null, 4)
        measureHandover(false, "blocked", 4_000L, 4)
        measureHandover(false, "bounce", null, 3)
        measureHandover(false, "reload", 5_000L, 7)
    }

    @Test
    fun `handover from backup needs two successful rounds on one stable network`() = runBlocking {
        measureHandover(true, "stable", 3_950L, 8)
        measureHandover(true, "stalledBackup", 3_950L, 8)
        measureHandover(true, "blip", null, 3)
        measureHandover(true, "slow", null, 3)
        measureHandover(true, "blocked", null, 3)
        measureHandover(true, "flaky", null, 7)
        measureHandover(true, "bounce", 5_950L, 14)
        measureHandover(true, "reacquired", 5_950L, 13)
        measureHandover(true, "reload", 3_950L, 13)
    }

    private suspend fun CoroutineScope.measureHandover(
        returning: Boolean,
        scenario: String,
        expectedAt: Long?,
        probes: Int
    ) {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        if (returning) env.selectManually("b1")
        val journal = TierJournal()
        env.probeHandler = { network, guid, download ->
            val duration = when {
                network == "old" -> 50L
                scenario == "stalledBackup" && guid == "b1" -> 4_500L
                guid.startsWith("b") -> if (download) 800L else 150L
                scenario == "slow" -> if (download) 3_800L else 3_000L
                scenario == "blocked" || network == "hop" || (!returning && scenario == "reload") -> 4_500L
                scenario == "blip" && clock.now < 2_400L -> -150L
                scenario == "flaky" && clock.now >= 2_000L -> -150L
                else -> if (download && returning) 800L else 150L
            }
            if (network != "old") clock.sleep(kotlin.math.abs(duration))
            if (duration < 0L) TierSample(-1L, ProbeOutcome.ERROR) else TierSample(duration, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.drain()
        env.probeLog.clear()
        if (scenario == "bounce") {
            repeat(2) {
                env.setNetwork("hop", true)
                clock.advanceBy(900L)
                env.setNetwork(null, false)
                clock.advanceBy(100L)
            }
        }
        env.setNetwork("new", true)
        if (scenario == "reload") {
            clock.advanceBy(1_000L)
            env.setNetwork("new", true, bumpHandover = true)
        } else if (scenario == "reacquired") {
            clock.advanceBy(1_500L)
            env.setNetwork(null, false)
            clock.advanceBy(500L)
            env.setNetwork("new", true)
        }
        clock.advanceUntil(8_000L)
        val expected = expectedAt?.let {
            if (returning) Triple(it, "b1", "p1") else Triple(it, "p1", "b1")
        }
        assertEquals(listOfNotNull(expected), env.switches, scenario)
        // Count starts (including cancelled requests) before ordinary ranking/discovery.
        val attempts = when {
            !returning -> env.probeLog.count { it.third }
            expectedAt != null -> env.probeLog.size
            scenario == "flaky" -> env.probeLog.takeWhile { it.first <= 3_000L }.size
            else -> env.probeLog.takeWhile { it.first == 0L }.size
        }
        assertEquals(probes, attempts, scenario)
        assertTrue(env.maxObservedNativeConcurrency.get() <= 3)
        job.cancelAndJoin()
    }

    private suspend fun CoroutineScope.withSecondBatchReserve(
        test: suspend (VirtualClock, FakeAutoTierEnv) -> Unit
    ) {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        env.probeHandler = { network, guid, download ->
            val restricted = network == "restricted" || network == "restricted-again"
            val blocked = restricted && (guid.startsWith("p") || guid in listOf("b1", "b2"))
            val duration = when {
                network == "old" -> 0L
                blocked -> 100L
                download -> 650L
                else -> 120L
            }
            clock.sleep(duration)
            if (blocked) TierSample(-1L, ProbeOutcome.ERROR) else TierSample(duration, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            env.probeLog.clear()
            env.setNetwork("restricted", true)
            clock.advanceBy(12_000L)
            assertEquals("b3", env.active)
            assertEquals(Triple(5_950L, "p1", "b3"), env.switches.single())
            assertEquals(11, env.probeLog.size)
            env.setNetwork("working", true)
            clock.advanceBy(3_770L)
            assertEquals("p1", env.active)
            assertEquals(clock.now, env.switches.last().first)
            clock.advanceBy(4_000L)
            env.probeLog.clear()
            test(clock, env)
            assertTrue(env.maxObservedNativeConcurrency.get() <= 3)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `repeat return stays fast when backup is found in second batch`() = runBlocking {
        withSecondBatchReserve { clock, env ->
            val first = env.switches.last().first
            env.setNetwork("restricted-again", true)
            clock.advanceBy(12_000L)
            assertEquals("b3", env.active)
            assertEquals(5_950L, env.switches.last().first - first - 4_000L)
            assertEquals(
                listOf("p1", "p2", "b1", "p1", "p2", "b1", "b2", "p1", "p3", "b3", "b4"),
                env.probeLog.map { it.second }
            )
            env.probeLog.clear()
            val start = clock.now
            assertEquals(16_000L, start - first)
            env.setNetwork("working-again", true)
            clock.advanceBy(15_000L)
            val second = env.switches.drop(3).single()
            assertEquals(8, env.probeLog.count { it.first <= second.first })
            assertEquals("p1", second.third)
            assertEquals(3_770L, second.first - start, "Switches: ${env.switches}")
        }
    }

    @Test
    fun `same live network probes b3 first and still waits for both active failures`() = runBlocking {
        withSecondBatchReserve { clock, env ->
            val start = clock.now
            env.setNetwork("restricted", true)
            clock.advanceBy(3_099L)
            assertEquals("p1", env.active)
            assertEquals(listOf("p1", "p2", "b3", "p1"), env.probeLog.map { it.second })
            assertTrue(env.probeLog.all { it.third })
            clock.advanceBy(1L)
            assertEquals(Triple(start + 3_100L, "p1", "b3"), env.switches.drop(2).single())
        }
    }

    @Test
    fun `ready primary peer still wins against a hinted backup`() = runBlocking {
        withSecondBatchReserve { clock, env ->
            val normal = env.probeHandler
            env.probeHandler = { network, guid, download ->
                if (guid == "p2") TierSample(80L, ProbeOutcome.OK) else normal(network, guid, download)
            }
            env.setNetwork("restricted", true)
            clock.advanceBy(3_100L)
            assertEquals(listOf("p1", "p2", "b3", "p1"), env.probeLog.map { it.second })
            assertEquals("p2", env.active)
        }
    }

    @Test
    fun `failed b3 hint falls back to ordinary search and cannot survive rollback`() = runBlocking {
        withSecondBatchReserve { clock, env ->
            val normal = env.probeHandler
            env.probeHandler = { network, guid, download ->
                when (guid) {
                    "b3" -> TierSample(-1L, ProbeOutcome.ERROR)
                    "b2" -> TierSample(80L, ProbeOutcome.OK)
                    else -> normal(network, guid, download)
                }
            }
            env.switchSucceeds = false
            env.triggerRollbackOnFail = true
            env.setNetwork("restricted", true)
            clock.advanceBy(3_300L)
            assertEquals("p1", env.active)
            assertEquals(listOf("p1", "p2", "b3", "p1", "p2", "b1", "b2"), env.probeLog.map { it.second })
            env.switchSucceeds = true
            env.setNetwork("working", true)
            clock.advanceBy(500L)
            env.probeLog.clear()
            env.setNetwork("restricted", true)
            clock.advanceBy(3_300L)
            assertEquals(listOf("p1", "p2", "b1", "p1", "p2", "b1", "b2"), env.probeLog.map { it.second })
            assertEquals("b2", env.active)
        }
    }

    @Test
    fun `reserve hint expires at ten minutes and cannot follow a replaced or removed profile or group`() = runBlocking {
        for (change in listOf("ttl", "config", "profile", "group")) {
            withSecondBatchReserve { clock, env ->
                when (change) {
                    "ttl" -> {
                        env.setNetwork(null, false)
                        clock.advanceUntil(env.switches.first().first + 600_000L)
                    }
                    "config" -> env.updateProfileVersion("b3", "replacement.example")
                    else -> {
                        val groups = env.groups
                        val profile = env.profiles.getValue("b3")
                        if (change == "group") env.groups = groups.take(1) else env.profiles.remove("b3")
                        env.setNetwork("another", true)
                        clock.advanceBy(500L)
                        env.groups = groups
                        env.profiles["b3"] = profile
                    }
                }
                env.probeLog.clear()
                val start = clock.now
                env.setNetwork("restricted", true)
                clock.advanceBy(6_000L)
                assertEquals("b1", env.probeLog.first { it.second.startsWith("b") }.second, change)
                assertEquals(11, env.probeLog.size, change)
                assertEquals(Triple(start + 5_950L, "p1", "b3"), env.switches.drop(2).single(), change)
            }
        }
    }

    @Test
    fun `a successful active retry separates the handover search from a later outage`() = runBlocking {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        // Fit both outages and the next network change inside the original 20 s holdoff.
        env.settings = env.settings.copy(intervalSeconds = 5)
        env.selectManually("b1")
        var recovered = false
        env.probeHandler = { network, guid, download ->
            val blocked = network == "restricted" && !recovered &&
                (guid.startsWith("p") || guid == "b1" || guid == "b2")
            val duration = when {
                network == "old" -> 0L
                blocked -> 100L
                network == "restricted" -> 50L
                download -> 650L
                else -> 120L
            }
            clock.sleep(duration)
            if (blocked) TierSample(-1L, ProbeOutcome.ERROR) else TierSample(duration, ProbeOutcome.OK)
        }
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            env.setNetwork("working", true)
            clock.advanceBy(3_770L)
            assertEquals("p1", env.active)
            val first = clock.now
            env.probeLog.clear()
            env.setNetwork("restricted", true)
            clock.advanceBy(3_150L)
            val search = journal.reply(TierCursor(), clock::now).status
            assertEquals(TierPhase.SEARCHING, search.phase)
            assertEquals(TierProbeResult(first + 3_100L, ProbeOutcome.ERROR), search.lastProbe)
            clock.advanceUntil(first + 4_000L)
            assertEquals(listOf("p1", "p2", "b1", "p1", "p2", "b1", "b2"), env.probeLog.map { it.second })
            recovered = true
            clock.advanceBy(2_000L)
            assertTrue(journal.snapshot().events.any {
                it.time > first && it.guid == "p1" && it.kind == TierEventKind.DOWNLOAD && it.outcome == ProbeOutcome.OK
            })
            recovered = false
            clock.advanceUntil(first + 16_000L)
            assertEquals("b3", env.active)
            assertTrue(clock.now - env.switches.last().first > AutoTierPolicy.HANDOVER_CONFIRM_MS)
            env.probeLog.clear()
            val ready = clock.now
            env.setNetwork("working-again", true)
            clock.advanceBy(5_000L)
            assertEquals("b3", env.active)
            clock.advanceBy(8_000L)
            assertEquals(Triple(ready + 12_310L, "b3", "p1"), env.switches.drop(2).single())
            // The five-second interval adds one ordinary active check during confirmation.
            assertEquals(11, env.probeLog.size)
            assertTrue(env.maxObservedNativeConcurrency.get() <= 3)
        } finally {
            job.cancelAndJoin()
        }
    }

    private enum class RepeatReturn { STABLE, DUPLICATE, FLAP, FAILED_CONFIRMATION, SAME_NETWORK_FAILURE }

    @Test
    fun `repeat return distinguishes a physical handover from a relapse`() = runBlocking {
        for (scenario in RepeatReturn.entries) {
            val clock = VirtualClock()
            val env = handoverEnv(clock)
            val journal = TierJournal()
            var failedHere = false
            var secondRound = false
            var primaryDownloads = 0
            env.probeHandler = { network, guid, download ->
                val primary = guid.startsWith("p")
                val duration = when {
                    network == "old" -> 0L
                    primary && network == "restricted" -> 4_500L
                    primary && failedHere -> 100L
                    download -> 650L
                    else -> 120L
                }
                clock.sleep(duration)
                val failedConfirmation = secondRound && scenario == RepeatReturn.FAILED_CONFIRMATION &&
                    guid == "p1" && download && ++primaryDownloads == 2
                if ((primary && failedHere) || failedConfirmation) TierSample(-1L, ProbeOutcome.ERROR)
                else TierSample(duration, ProbeOutcome.OK)
            }
            val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, env.signals) }
            clock.drain()
            env.setNetwork("restricted", true)
            clock.advanceBy(12_000L)
            assertEquals("b1", env.active)
            env.probeLog.clear()
            val firstReady = clock.now
            env.setNetwork("working", true)
            clock.advanceBy(5_000L)
            val first = env.switches.last().first
            assertEquals("p1", env.active)
            assertEquals(3_770L, first - firstReady)
            assertEquals(8, env.probeLog.size)
            env.probeLog.clear()
            if (scenario == RepeatReturn.SAME_NETWORK_FAILURE) {
                failedHere = true
                clock.advanceUntil(first + 13_000L)
                failedHere = false
                clock.advanceBy(4_000L)
            } else {
                clock.advanceUntil(first + 4_000L)
                env.setNetwork("restricted", true)
                clock.advanceBy(12_000L)
            }
            assertEquals(listOf("b1", "p1", "b1"), env.switches.map { it.third })
            val relapse = scenario == RepeatReturn.SAME_NETWORK_FAILURE
            assertEquals(if (relapse) 12_850L else 8_000L, env.switches.last().first - first)
            assertEquals(if (relapse) 5 else 4, env.probeLog.size)
            env.probeLog.clear()
            secondRound = true
            val start = clock.now
            env.setNetwork("working-again", true)
            if (scenario == RepeatReturn.DUPLICATE) {
                repeat(5) {
                    clock.advanceBy(600L)
                    env.setNetwork("working-again", true)
                }
            } else if (scenario == RepeatReturn.FLAP) {
                clock.advanceBy(1_800L)
                assertEquals("b1", env.active)
                env.setNetwork(null, false)
                clock.advanceBy(300L)
                env.setNetwork("stable", true)
            }
            val stableAt = if (scenario == RepeatReturn.FLAP) start + 2_100L else start
            val decisionAt = stableAt + if (relapse) 12_310L else 3_770L
            clock.advanceUntil(decisionAt - 1L)
            assertEquals("b1", env.active, scenario.name)
            val attempts = env.probeLog.size
            clock.advanceBy(1L)
            val expected = when (scenario) {
                RepeatReturn.SAME_NETWORK_FAILURE -> 10
                RepeatReturn.FLAP -> 13
                else -> 8
            }
            assertEquals(expected, attempts, scenario.name)
            val events = journal.snapshot().events
            val firstPass = events.single { it.kind == TierEventKind.RECOVERY && it.time >= stableAt }
            assertEquals(if (relapse) 1_420L else 770L, firstPass.time - stableAt)
            val downloads = events.filter { it.guid == "p1" && it.kind == TierEventKind.DOWNLOAD && it.time >= stableAt }
            assertEquals(2, downloads.size)
            if (scenario == RepeatReturn.FAILED_CONFIRMATION) {
                assertEquals(ProbeOutcome.ERROR, downloads.first().outcome)
                clock.advanceBy(10_000L)
                assertEquals(3, env.switches.size)
                assertEquals("b1", env.active)
            } else {
                assertTrue(downloads.all { it.outcome == ProbeOutcome.OK })
                assertEquals(Triple(decisionAt, "b1", "p1"), env.switches.drop(3).single())
            }
            assertTrue(env.maxObservedNativeConcurrency.get() <= 3)
            job.cancelAndJoin()
        }
    }

    @Test
    fun `a second return after rapid reversal must use the ordinary confirmation pause`() = runBlocking {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        env.selectManually("b1")
        env.probeHandler = { network, guid, _ ->
            if (network == "blocked" && guid.startsWith("p")) {
                clock.sleep(4_500L)
                TierSample(-1L, ProbeOutcome.TIMEOUT)
            } else {
                TierSample(50L, ProbeOutcome.OK)
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.drain()
        env.setNetwork("working", true)
        clock.advanceBy(3_100L)
        assertEquals("p1", env.active)
        env.setNetwork("blocked", true)
        clock.advanceBy(4_100L)
        assertEquals("b1", env.active)
        env.setNetwork("working", true)
        clock.advanceBy(5_000L)
        assertEquals(listOf("p1", "b1"), env.switches.map { it.third })
        env.setNetwork("blocked", true)
        clock.advanceBy(12_000L)
        assertEquals("b1", env.active)
        assertEquals(2, env.switches.size)
        job.cancelAndJoin()
    }

    @Test
    fun `a replacement session cannot confirm the preceding recovery`() = runBlocking {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        env.selectManually("b1")
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.drain()
        env.setNetwork("new", true)
        clock.advanceBy(1_000L)
        assertTrue(journal.snapshot().events.any { it.kind == TierEventKind.RECOVERY })
        env.runToken = Any()
        clock.advanceBy(10_000L)
        assertTrue(env.switches.isEmpty())
        job.cancelAndJoin()
    }

    @Test
    fun `ready backup respects higher priority and failed launch cannot reuse it on retry`() = runBlocking {
        for (primaryWorks in listOf(true, false)) {
            val clock = VirtualClock()
            val env = handoverEnv(clock)
            val journal = TierJournal()
            env.switchSucceeds = primaryWorks
            var backupWorks = true
            env.triggerRollbackOnFail = true
            env.probeHandler = { network, guid, _ ->
                when {
                    network == "old" -> TierSample(50L, ProbeOutcome.OK)
                    guid == "b1" && backupWorks -> TierSample(50L, ProbeOutcome.OK)
                    guid == "p2" && primaryWorks -> {
                        clock.sleep(500L)
                        TierSample(500L, ProbeOutcome.OK)
                    }
                    else -> {
                        clock.sleep(100L)
                        TierSample(-1L, ProbeOutcome.ERROR)
                    }
                }
            }
            val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, env.signals) }
            clock.drain()
            env.probeLog.clear()
            env.setNetwork("new", true)
            clock.advanceBy(3_300L)
            if (primaryWorks) {
                assertEquals(Triple(3_100L, "p1", "p2"), env.switches.single())
            } else {
                val events = journal.snapshot().events
                val failure = events.single { it.kind == TierEventKind.SWITCH_FAILED }
                assertEquals("b1", failure.guid)
                assertEquals(50L, failure.decision?.candidateDownloadMs)
                assertTrue(events.any { it.kind == TierEventKind.ROLLBACK && it.guid == "p1" })
                backupWorks = false
                env.switchSucceeds = true
                clock.advanceBy(2_000L)
                assertTrue(env.switches.isEmpty())
                assertEquals(listOf("p1", "p2", "b1", "b2"), env.probeLog.filter { it.first >= 5_000L }.map { it.second })
            }
            job.cancelAndJoin()
        }
    }

    @Test
    fun `failed early download falls back to the ordinary parallel search`() = runBlocking {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        env.probeHandler = { network, guid, _ ->
            when {
                network == "old" || guid == "b2" -> TierSample(50L, ProbeOutcome.OK)
                guid == "b1" -> TierSample(-1L, ProbeOutcome.ERROR)
                else -> {
                    clock.sleep(100L)
                    TierSample(-1L, ProbeOutcome.TIMEOUT)
                }
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.drain()
        env.probeLog.clear()
        env.setNetwork("new", true)
        clock.advanceBy(3_500L)
        assertEquals(Triple(3_200L, "p1", "b2"), env.switches.single())
        assertEquals(listOf("p1", "p2", "b1", "p1", "p2", "b1", "b2"), env.probeLog.map { it.second })
        job.cancelAndJoin()
    }

    @Test
    fun `brief outage and repeated callbacks do not switch or wait for a stuck backup`() = runBlocking {
        val clock = VirtualClock()
        val env = handoverEnv(clock)
        val gate = CompletableDeferred<Unit>()
        var attempts = 0
        env.probeHandler = { network, guid, download ->
            when {
                network != "new" || !download -> TierSample(50L, ProbeOutcome.OK)
                guid == "p1" && ++attempts == 1 -> TierSample(-1L, ProbeOutcome.TIMEOUT)
                guid == "p1" -> {
                    clock.sleep(100L)
                    TierSample(100L, ProbeOutcome.OK)
                }
                else -> {
                    withContext(NonCancellable) { gate.await() }
                    TierSample(500L, ProbeOutcome.OK)
                }
            }
        }
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            env.probeLog.clear()
            env.setNetwork("new", true)
            clock.advanceBy(1_000L)
            env.setNetwork("new", true)
            clock.advanceBy(2_050L)
            env.setNetwork("new", true)
            clock.advanceBy(50L)
            assertEquals(2, attempts)
            assertEquals(listOf("p2", "b1"), env.probeLog.filter { it.third && it.second != "p1" }.map { it.second })
            assertEquals(2, env.limiter.inFlight)
            assertTrue(journal.snapshot().events.any {
                it.guid == "p1" && it.time == 3_100L && it.outcome == ProbeOutcome.OK
            })
            gate.complete(Unit)
            clock.advanceBy(20_000L)
            assertTrue(env.switches.isEmpty())
            assertFalse(journal.snapshot().events.any { it.kind == TierEventKind.SEARCH })
            assertTrue(env.maxObservedNativeConcurrency.get() <= 3)
        } finally {
            gate.complete(Unit)
            job.cancelAndJoin()
        }
    }

    @Test
    fun `a prepared backup cannot survive changes during confirmation or stop`() = runBlocking {
        for (change in listOf("network", "manual", "run", "settings", "profile", "stop")) {
            val clock = VirtualClock()
            val env = handoverEnv(clock)
            var attempts = 0
            env.probeHandler = { network, guid, download ->
                when {
                    network != "new" || !download -> TierSample(50L, ProbeOutcome.OK)
                    guid == "p1" && ++attempts == 1 -> TierSample(-1L, ProbeOutcome.TIMEOUT)
                    guid == "p1" && attempts == 2 -> {
                        clock.sleep(1_000L)
                        TierSample(-1L, ProbeOutcome.TIMEOUT)
                    }
                    guid == "b1" && env.profiles.getValue(guid).server == "b1.example" ->
                        TierSample(200L, ProbeOutcome.OK)
                    guid == "p1" || guid == "p3" -> TierSample(50L, ProbeOutcome.OK)
                    else -> TierSample(-1L, ProbeOutcome.ERROR)
                }
            }
            val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, env.signals) }
            clock.drain()
            env.setNetwork("new", true)
            clock.advanceBy(3_500L)
            assertTrue(env.probeLog.contains(Triple(1_000L, "b1", true)), change)
            when (change) {
                "network" -> env.setNetwork("next", true)
                "manual" -> env.selectManually("p3")
                "run" -> env.runToken = Any()
                "settings" -> env.settings = env.settings.copy(timeoutSeconds = 3)
                "profile" -> env.updateProfileVersion("b1", "changed.example")
                "stop" -> job.cancelAndJoin()
            }
            clock.advanceBy(8_000L)
            assertTrue(env.switches.isEmpty(), change)
            assertEquals(if (change == "manual") "p3" else "p1", env.active, change)
            job.cancelAndJoin()
        }
    }

    @Test
    fun `a late loss from the old network cannot pause the new upstream`() {
        val upstream = TierUpstream<String>()
        assertEquals(null, upstream.current.value)
        upstream.available("cellular")
        upstream.available("wifi")
        upstream.lost("cellular")
        assertEquals("wifi", upstream.current.value)
        upstream.lost("wifi")
        assertEquals(null, upstream.current.value)
        upstream.available("cellular")
        assertEquals("cellular", upstream.current.value)
    }

    @Test
    fun `successful active downloads mask repeated short probe failures despite a healthy backup`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = groups.map { it.id }), groups, "p1")
        env.probeHandler = { _, guid, download ->
            if (guid == "p1" && !download) TierSample(-1L, ProbeOutcome.ERROR)
            else TierSample(100L, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceBy(120_000L)
            assertTrue(env.probeLog.count { it.second == "p1" && !it.third } >= 4)
            assertTrue(env.probeLog.count { it.second == "p1" && it.third } >= 4)
            assertTrue(env.probeLog.count { it.second == "b1" && !it.third } >= 2)
            assertFalse(env.probeLog.any { it.second == "b1" && it.third })
            assertTrue(env.switches.isEmpty())
            assertEquals("p1", env.active)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `a failed tunnel download confirms the short failure and switches to the healthy backup`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = groups.map { it.id }), groups, "p1")
        env.probeHandler = { _, guid, _ ->
            if (guid == "p1" && clock.now > 0) TierSample(-1L, ProbeOutcome.ERROR)
            else TierSample(50L, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceBy(15_000L)
            assertTrue(env.switches.isEmpty())
            assertTrue(env.probeLog.contains(Triple(15_000L, "p1", false)))
            clock.advanceBy(5_000L)
            assertTrue(env.probeLog.contains(Triple(20_000L, "p1", true)))
            assertTrue(env.probeLog.contains(Triple(20_000L, "b1", true)))
            assertEquals(listOf(Triple(20_000L, "p1", "b1")), env.switches)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `only the current active download uses the running proxy across profile switches`() {
        val groups = listOf(TierGroup("g", listOf("a", "b")))
        val env = FakeAutoTierEnv(VirtualClock(), AutoTierSettings(groupIds = listOf("g")), groups, "a")
        env.startCore()
        val first = requireNotNull(env.snapshot())
        env.selectManually("b")
        env.startCore()
        val second = requireNotNull(env.snapshot())
        assertEquals(ProbeMethod.CHECK, first.probeMethod("a", false))
        assertEquals(ProbeMethod.CHECK, first.probeMethod("b", false))
        assertEquals(ProbeMethod.DOWNLOAD_LOCAL_PROXY, first.probeMethod("a", true))
        assertEquals(ProbeMethod.DOWNLOAD_NATIVE, first.probeMethod("b", true))
        assertEquals(ProbeMethod.DOWNLOAD_NATIVE, second.probeMethod("a", true))
        assertEquals(ProbeMethod.DOWNLOAD_LOCAL_PROXY, second.probeMethod("b", true))
    }

    @Test
    fun `enabling tiers on a live VPN probes natively and fails over to a core with a listener`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("primary", listOf("a")), TierGroup("backup", listOf("b")))
        val settings = AutoTierSettings(groupIds = listOf("primary", "backup"))
        val env = FakeAutoTierEnv(clock, settings, groups, "a")
        env.startCore(emptyList())
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val condition = ProbeCondition(
            "https://speed.cloudflare.com/__down?bytes=${AutoTierPolicy.SAMPLE_BYTES}",
            settings.timeoutSeconds, settings.minKibPerSecond
        )
        fun assertDownload(guid: String, method: ProbeMethod) {
            val cached = engine.cache.freshDownload(guid, "wifi1", env.profiles.getValue(guid), method, condition, clock.now)
            assertNotNull(cached)
            val event = journal.snapshot().events.first { it.guid == guid && it.kind == TierEventKind.DOWNLOAD }
            assertEquals(method.name, event.method)
        }
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.drain()
            assertDownload("a", ProbeMethod.DOWNLOAD_NATIVE)
            env.probeHandler = { _, guid, _ ->
                if (guid == "a") TierSample(-1L, ProbeOutcome.ERROR) else TierSample(100L, ProbeOutcome.OK)
            }
            clock.advanceBy(20_000L)
            assertEquals(listOf(Triple(20_000L, "a", "b")), env.switches)
            assertDownload("b", ProbeMethod.DOWNLOAD_NATIVE)
            env.startCore()
            clock.advanceBy(15_000L)
            assertDownload("b", ProbeMethod.DOWNLOAD_LOCAL_PROXY)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `round trip failover to backup and fast recovery back to primary after network change`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "p1", "wifi1")
        env.probeHandler = { net, guid, download ->
            if (net == "mobile" && guid == "p1") {
                clock.sleep(100)
                TierSample(-1L, ProbeOutcome.TIMEOUT)
            } else {
                val ms = if (download) 300L else 120L
                clock.sleep(ms)
                TierSample(ms, ProbeOutcome.OK)
            }
        }
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)
        assertEquals("p1", env.active)

        // Move to restricted mobile -> failover to backup b1
        env.setNetwork("mobile", true, bumpHandover = true)
        clock.advanceBy(10_000)
        assertEquals("b1", env.active)
        val backup = journal.reply(TierCursor(), clock::now).status
        assertEquals(2, backup.currentTier)
        assertEquals(TierWaitReason.SWITCHED, backup.nextCheck?.reason)
        val failoverEvent = journal.snapshot().events.first { it.kind == TierEventKind.SWITCH }
        assertEquals("b1", failoverEvent.guid)
        assertEquals("p1", failoverEvent.decision?.previousGuid)
        assertNull(failoverEvent.decision?.candidateCheckMs)
        assertEquals(300L, failoverEvent.decision?.candidateDownloadMs)
        assertEquals(false, failoverEvent.decision?.recovery)

        val returnedAt = clock.now
        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(3_000)
        assertEquals("b1", env.active, "Must not switch blindly on first probe")
        clock.advanceBy(2_000)
        assertEquals("p1", env.active)
        assertEquals(3_420L, env.switches.last().first - returnedAt)
        assertEquals(1, journal.reply(TierCursor(), clock::now).status.currentTier)
        val recoveryEvent = journal.snapshot().events.first { it.kind == TierEventKind.SWITCH }
        assertEquals("p1", recoveryEvent.guid)
        val decision = requireNotNull(recoveryEvent.decision)
        assertEquals("b1", decision.previousGuid)
        assertEquals(120L, decision.previousCheckMs)
        assertEquals(120L, decision.candidateCheckMs)
        assertEquals(300L, decision.candidateDownloadMs)
        assertTrue(decision.recovery)
        assertTrue(env.maxObservedNativeConcurrency.get() <= AutoTierPolicy.MAX_CANDIDATES)
        job.cancelAndJoin()
    }

    @Test
    fun `primary with 1600ms check and passing download recovers and does not bounce back to backup`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        env.probeHandler = { net, guid, download ->
            when {
                net == "mobile" && guid == "p1" -> TierSample(-1L, ProbeOutcome.TIMEOUT)
                guid == "p1" && !download -> TierSample(1600L, ProbeOutcome.OK)
                guid == "p1" && download -> TierSample(1800L, ProbeOutcome.OK)
                else -> TierSample(100L, ProbeOutcome.OK)
            }
        }
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(15_000)
        assertEquals("p1", env.active, "Usable primary (1600ms check, 1800ms download) must recover")
        val switchesAfterRecovery = env.switches.size

        // Run for 6 minutes past optimization cooldown -> must NOT bounce back to backup
        clock.advanceBy(360_000)
        assertEquals("p1", env.active, "Must stay on primary without ping-ponging to backup")
        assertEquals(switchesAfterRecovery, env.switches.size)
        job.cancelAndJoin()
    }

    @Test
    fun `unusable slow primary 3000ms and dead primary do not ping-pong with fast backup`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1", "p2")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "p1", "wifi1")
        env.probeHandler = { _, guid, download ->
            when {
                guid == "p2" -> TierSample(-1L, ProbeOutcome.TIMEOUT)
                guid == "p1" && !download -> TierSample(3000L, ProbeOutcome.OK)
                guid == "p1" && download -> TierSample(3500L, ProbeOutcome.OK)
                guid == "b1" && !download -> TierSample(100L, ProbeOutcome.OK)
                else -> TierSample(300L, ProbeOutcome.OK)
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(20_000)
        assertEquals("b1", env.active)
        assertEquals(1, env.switches.size)

        // Stay for 10 minutes -> must NOT jump back to sluggish 3000ms p1 or dead p2
        clock.advanceBy(600_000)
        assertEquals("b1", env.active)
        assertEquals(1, env.switches.size)
        job.cancelAndJoin()
    }

    @Test
    fun `frequent network callbacks and handover reload do not block recovery`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        env.setNetwork("wifi2", isReady = false)
        clock.advanceBy(200)
        env.setNetwork("wifi2", isReady = true)
        clock.advanceBy(200)
        env.setNetwork("wifi2", isReady = true)
        clock.advanceBy(800)
        env.reloading = true
        clock.advanceBy(300)
        env.reloading = false
        env.setNetwork("wifi2", isReady = true, bumpHandover = true)
        clock.advanceBy(3_000)
        env.setNetwork("wifi2", isReady = true)
        clock.advanceBy(3_000)
        env.setNetwork("wifi2", isReady = true)
        clock.advanceBy(6_000)

        assertEquals("p1", env.active, "Must recover despite callback burst and handover reload")
        job.cancelAndJoin()
    }

    @Test
    fun `fast recovery beats backup speed optimization and backup optimization preserves recovery timer`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1", "b2")))
        val settings = AutoTierSettings(groupIds = listOf("primary", "backup"), recoverySeconds = 90)
        val env = FakeAutoTierEnv(clock, settings, groups, "b1", "mobile")
        env.probeHandler = { net, guid, _ ->
            when {
                net == "mobile" && guid == "p1" -> TierSample(-1L, ProbeOutcome.TIMEOUT)
                guid == "b1" -> TierSample(600L, ProbeOutcome.OK)
                else -> TierSample(100L, ProbeOutcome.OK)
            }
        }
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(15_000)
        assertEquals("b2", env.active)
        assertEquals(90_000L, journal.snapshot().nextRecovery, "b1->b2 switch must preserve 90s recovery timer")
        // Recovery must NOT have run before 90s (only background CHECK discovery may probe p1, not DOWNLOAD recovery)
        val recoveryDownloadsBefore90s = env.probeLog.count { it.second == "p1" && it.third }
        assertEquals(0, recoveryDownloadsBefore90s, "Normal recovery must respect 90s interval on same network")
        clock.advanceBy(90_000)
        assertTrue(env.probeLog.any { it.second == "p1" }, "Recovery check must fire on first cycle after 90s")

        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(15_000)
        assertEquals("p1", env.active)
        job.cancelAndJoin()
    }

    @Test
    fun `single backup blip during confirmation does not wipe recovery progress`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        var failBackupOnce = false
        env.probeHandler = { net, guid, _ ->
            when {
                net == "mobile" && guid == "p1" -> TierSample(-1L, ProbeOutcome.TIMEOUT)
                guid == "b1" && failBackupOnce -> {
                    failBackupOnce = false
                    TierSample(-1L, ProbeOutcome.TIMEOUT)
                }
                else -> TierSample(100L, ProbeOutcome.OK)
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(1_000)
        failBackupOnce = true
        clock.advanceBy(12_000)
        assertEquals("p1", env.active, "Backup blip during confirmation must not abort recovery")
        job.cancelAndJoin()
    }

    @Test
    fun `updating profile config for same GUID invalidates confirmation and cache`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(1_000)
        val checkCond = ProbeCondition(env.delayTestUrl(), env.settings.timeoutSeconds)
        assertNotNull(engine.cache.freshCheck("p1", "wifi2", env.profiles["p1"]!!, checkCond, clock.now))

        env.updateProfileVersion("p1", "p1-v2.example")
        // Cache immediately ignores old version for same GUID
        assertNull(engine.cache.freshCheck("p1", "wifi2", env.profiles["p1"]!!, checkCond, clock.now))
        clock.advanceBy(12_000)
        assertEquals("b1", env.active)
        job.cancelAndJoin()
    }

    @Test
    fun `manual selection, stop, and late probe from old network cannot switch or poison cache`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        env.profiles["manual"] = ProfileItem(configType = EConfigType.VLESS, subscriptionId = "other", server = "m.example")
        val staleGate = CompletableDeferred<Unit>()
        env.probeHandler = { net, guid, _ ->
            if (net == "wifi2" && guid == "p1") {
                staleGate.await()
                TierSample(50L, ProbeOutcome.OK)
            } else {
                TierSample(100L, ProbeOutcome.OK)
            }
        }
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        // Start probe on wifi2, then switch to wifi3 before stale probe finishes
        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(100)
        val lastProbe = journal.reply(TierCursor(), clock::now).status.lastProbe
        env.setNetwork("wifi3", true, bumpHandover = true)
        env.selectManually("manual")
        staleGate.complete(Unit)
        clock.advanceBy(2_000)

        assertEquals(lastProbe, journal.reply(TierCursor(), clock::now).status.lastProbe)
        val checkCond = ProbeCondition(env.delayTestUrl(), env.settings.timeoutSeconds)
        assertNull(engine.cache.freshCheck("p1", "wifi3", env.profiles["p1"]!!, checkCond, clock.now))
        assertEquals("manual", env.active)
        assertTrue(env.switches.isEmpty())

        // Stop cleanly
        job.cancelAndJoin()
        assertFalse(job.isActive)
    }

    @Test
    fun `manual selection does not inherit the previous automatic switch cooldown`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("g", listOf("slow", "fast")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("g")), groups, "slow")
        env.probeHandler = { _, guid, _ -> TierSample(if (guid == "slow") 900L else 50L, ProbeOutcome.OK) }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(40_000L)
        assertEquals("fast", env.active)
        env.selectManually("slow")
        clock.advanceBy(40_000L)
        assertEquals("fast", env.active)
        job.cancelAndJoin()
    }

    @Test
    fun `returning manually from outside auto groups clears the cooldown even for the same guid`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("g", listOf("a", "b")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("g")), groups, "a")
        var fastest = "b"
        env.probeHandler = { _, guid, _ -> TierSample(if (guid == fastest) 50L else 900L, ProbeOutcome.OK) }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(40_000L)
        assertEquals("b", env.active)
        fastest = "a"
        clock.advanceBy(30_000L)
        assertEquals("b", env.active)
        env.selectManually("outside")
        clock.advanceBy(10_000L)
        env.selectManually("b")
        clock.advanceBy(35_000L)
        assertEquals("a", env.active)
        job.cancelAndJoin()
    }

    @Test
    fun `a rollback that renews the core session keeps the usual retry pace`() {
        fun attempts(active: String, groups: List<TierGroup>, renews: Boolean): Pair<List<Long>, Int> = runBlocking {
            val clock = VirtualClock()
            val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = groups.map { it.id }), groups, active)
            env.switchSucceeds = false
            env.triggerRollbackOnFail = true
            env.rollbackRenewsRun = renews
            env.probeHandler = { _, guid, _ -> TierSample(if (guid == "slow") 900L else 50L, ProbeOutcome.OK) }
            val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, env.signals) }
            clock.advanceBy(600_000L)
            job.cancelAndJoin()
            env.rollbackTimes.toList() to env.probeLog.size
        }
        val cases = mapOf(
            "ranking" to ("slow" to listOf(TierGroup("g", listOf("slow", "fast")))),
            "recovery" to ("r" to listOf(TierGroup("main", listOf("a")), TierGroup("reserve", listOf("r"))))
        )
        for ((name, case) in cases) {
            val same = attempts(case.first, case.second, renews = false)
            val renewed = attempts(case.first, case.second, renews = true)
            assertTrue(same.first.isNotEmpty(), name)
            assertEquals(same.first, renewed.first, name)
        }
    }

    @Test
    fun `failed switch records SWITCH_FAILED with decision and ROLLBACK when restored`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        env.switchSucceeds = false
        env.triggerRollbackOnFail = true
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(15_000)

        val events = journal.snapshot().events
        val failed = events.firstOrNull { it.kind == TierEventKind.SWITCH_FAILED }
        assertNotNull(failed)
        assertEquals("p1", failed!!.guid)
        assertEquals("b1", failed.decision?.previousGuid)
        assertTrue(failed.decision?.recovery == true)
        assertEquals(100L, failed.decision?.candidateCheckMs)
        assertEquals(100L, failed.decision?.candidateDownloadMs)
        assertTrue(events.any { it.kind == TierEventKind.ROLLBACK && it.guid == "b1" })
        assertEquals("b1", env.active)
        assertEquals(2, journal.reply(TierCursor(), clock::now).status.currentTier)
        job.cancelAndJoin()
    }

    @Test
    fun `a response from an old check URL cannot be used for a new URL`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("single", listOf("a", "b")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("single")), groups, "a", "wifi")
        var attempted = false
        env.probeHandler = { _, guid, _ ->
            if (guid == "b") {
                if (!attempted) {
                    attempted = true
                    clock.sleep(500)
                } else clock.sleep(5_000)
            }
            TierSample(50L, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(200)
        assertTrue(attempted)
        env.checkUrl = "https://check.example/second"
        clock.advanceBy(1_000)
        val profile = env.profiles.getValue("b")
        for (url in listOf("https://check.example/first", env.checkUrl)) {
            val condition = ProbeCondition(url, env.settings.timeoutSeconds)
            assertEquals(null, engine.cache.freshCheck("b", "wifi", profile, condition, clock.now))
        }
        job.cancelAndJoin()
    }

    @Test
    fun `handover during recovery confirmation repeats verification promptly`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("primary", listOf("p1")), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        var downloads = 0
        env.probeHandler = { net, guid, download ->
            if (net == "wifi" && guid == "p1" && download && ++downloads == 2) clock.sleep(2_000)
            TierSample(100L, ProbeOutcome.OK)
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)
        env.setNetwork("wifi", isReady = true)
        clock.advanceBy(3_500)
        assertEquals(2, downloads)
        env.setNetwork("wifi", isReady = true, bumpHandover = true)
        clock.advanceBy(11_000)
        assertEquals("p1", env.active)
        assertEquals(4, downloads)
        job.cancelAndJoin()
    }

    @Test
    fun `discovery leaves a slot for the active check when native calls hang`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("single", listOf("a", "b", "c", "d")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("single"), timeoutSeconds = 2), groups, "a", "wifi")
        val gate = CompletableDeferred<Unit>()
        env.probeHandler = { _, guid, _ ->
            if (guid != "a") withContext(NonCancellable) { gate.await() }
            TierSample(50L, ProbeOutcome.OK)
        }
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceBy(35_000)
            assertEquals(2, env.limiter.inFlight)
            val plan = journal.reply(TierCursor(), clock::now).status.nextCheck
            assertEquals(TierNextCheck(TierCheckKind.ACTIVE_CYCLE, 45_000, TierWaitReason.SLOTS_BUSY), plan)
            assertTrue(env.probeLog.any { it.second == "a" && it.first >= 30_000 })
        } finally {
            gate.complete(Unit)
            job.cancelAndJoin()
        }
    }

    @Test
    fun `jni limit never exceeds 3 including calls that outlive timeout`() = runBlocking {
        val clock = VirtualClock()
        val ids = (0 until 12).map { "p$it" }
        val groups = listOf(TierGroup("single", ids))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("single"), timeoutSeconds = 2), groups, "p0", "wifi1")
        val stuckGate = CompletableDeferred<Unit>()
        env.probeHandler = { _, guid, download ->
            if (guid == "p1" || guid == "p2") {
                // NonCancellable simulates a JNI call that outlives coroutine cancellation and keeps its slot
                withContext(NonCancellable) { stuckGate.await() }
                TierSample(100L, ProbeOutcome.OK)
            } else {
                val ms = if (download) 200L else 150L
                clock.sleep(ms)
                TierSample(ms, ProbeOutcome.OK)
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(10_000)
        assertEquals(2, env.limiter.inFlight)
        assertTrue(env.maxObservedNativeConcurrency.get() <= AutoTierPolicy.MAX_CANDIDATES)
        // Verify other peers still get probed via the 1 remaining slot without deadlock
        assertTrue(env.probeLog.any { it.second !in setOf("p0", "p1", "p2") })
        stuckGate.complete(Unit)
        clock.advanceBy(2_000)
        assertEquals(0, env.limiter.inFlight)
        assertTrue(env.maxObservedNativeConcurrency.get() <= AutoTierPolicy.MAX_CANDIDATES)
        job.cancelAndJoin()
    }

    @Test
    fun `five plus 196 profiles rotate beyond cached leaders within the default probe budget`() = runBlocking {
        val clock = VirtualClock()
        val primary = (1..5).map { "p$it" }
        val backup = (1..196).map { "b$it" }
        val groups = listOf(TierGroup("primary", primary), TierGroup("backup", backup))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = groups.map { it.id }), groups, "b1")
        // Return samples immediately so only the scheduler advances time. Keep b1 active:
        // the primary is too slow for recovery and even the fastest peer gains less than 100 ms.
        env.probeHandler = { _, guid, _ ->
            val ms = when (guid) {
                in primary -> 2_200L
                "b1" -> 200L
                "b2", "b3", "b4" -> 160L
                "b196" -> 110L
                else -> 450L
            }
            TierSample(ms, ProbeOutcome.OK)
        }
        val journal = TierJournal()
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        val ranked = mutableSetOf<String>()
        data class Coverage(val unique: Int, val oldestSeconds: Long, val fresh: Int)
        data class Reading(val minute: Int, val primary: Coverage, val backup: Coverage, val ranked: Int)
        val readings = mutableListOf<Reading>()
        fun coverage(ids: List<String>): Coverage {
            val last = env.probeLog.filter { !it.third && it.second in ids }.associate { it.second to it.first }
            val ages = last.values.map { clock.now - it }
            return Coverage(ages.size, ages.max() / 1_000L, ages.count { it <= TierProbeCache.CHECK_OK_TTL_MS })
        }
        try {
            for (minute in 1..60) {
                clock.advanceUntil(minute * 60_000L)
                // Discovery is absent from the journal. Sample each minute before old events roll off.
                journal.snapshot().events.filter {
                    it.kind == TierEventKind.CHECK && it.guid in backup && it.guid != "b1"
                }.forEach { ranked.add(it.guid) }
                if (minute == 2 || minute == 10 || minute == 60) {
                    readings.add(Reading(minute, coverage(primary), coverage(backup), ranked.size))
                }
            }
            assertEquals(
                listOf(
                    Reading(2, Coverage(5, 75L, 5), Coverage(121, 120L, 121), 4),
                    Reading(10, Coverage(5, 60L, 5), Coverage(133, 600L, 133), 9),
                    Reading(60, Coverage(5, 45L, 5), Coverage(196, 3_578L, 24), 44)
                ),
                readings
            )
            assertTrue("b196" in ranked)
            assertTrue(env.switches.isEmpty())
            assertFalse(env.probeLog.any { it.third && it.second != "b1" })
            // 41 ranking rounds, 80 recovery rounds, 120 initial and 40 two-slot discovery batches.
            assertEquals(41 * 3 + 80 * 3 + 120 + 40 * 2, env.probeLog.count { it.second != "b1" })
            assertTrue(env.maxObservedNativeConcurrency.get() <= AutoTierPolicy.MAX_CANDIDATES)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `100-profile single group fast discovery, tail promotion with fresh check, and steady-state budget`() = runBlocking {
        val clock = VirtualClock()
        val journal = TierJournal()
        val ids = (0 until 100).map { "p$it" }
        val savedOrder = ids.toList()
        val groups = listOf(TierGroup("mega", ids))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("mega")), groups, "p0", "wifi1")
        // Mark p50 as ineligible CUSTOM profile to verify eligibility filtering
        env.profiles["p50"] = env.profiles["p50"]!!.copy(configType = EConfigType.CUSTOM)
        // p99 at the very tail is fastest; p10 fails initially then recovers later; others are ~450ms
        var p10Recovered = false
        var p99CheckMs = 80L
        env.probeHandler = { _, guid, download ->
            when {
                guid == "p10" && !p10Recovered -> {
                    clock.sleep(100)
                    TierSample(-1L, ProbeOutcome.TIMEOUT)
                }
                guid == "p99" -> {
                    val ms = if (download) 220L else p99CheckMs
                    clock.sleep(ms)
                    TierSample(ms, ProbeOutcome.OK)
                }
                guid == "p0" -> {
                    val ms = if (download) 300L else 500L
                    clock.sleep(ms)
                    TierSample(ms, ProbeOutcome.OK)
                }
                else -> {
                    val ms = if (download) 350L else 450L
                    clock.sleep(ms)
                    TierSample(ms, ProbeOutcome.OK)
                }
            }
        }
        val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }

        // Measure exact time and probe counts for the initial pass over 98 eligible peers (100 profiles minus active p0 and ineligible p50)
        val initialEligible = ids.filter { it != "p0" && it != "p50" }
        val checkCond = ProbeCondition(env.delayTestUrl(), env.settings.timeoutSeconds)
        var initialFinishedAt = -1L
        while (clock.now < 90_000L) {
            clock.advanceBy(1_000L)
            val discovered = initialEligible.count { id ->
                val p = env.profiles[id]!!
                engine.cache.freshCheck(id, "wifi1", p, checkCond, clock.now) != null ||
                    engine.cache.isKnownFailed(id, "wifi1", p, clock.now)
            }
            if (discovered == 98) {
                initialFinishedAt = clock.now
                break
            }
        }
        assertTrue(initialFinishedAt in 1_000L..85_000L, "Initial pass finished at ${initialFinishedAt}ms")
        // Zero probes for ineligible p50
        assertFalse(env.probeLog.any { it.second == "p50" })
        // Zero 64 KiB downloads for non-active profiles during background discovery!
        val nonActiveDownloads = env.probeLog.count { it.second != "p0" && it.third }
        assertEquals(0, nonActiveDownloads, "Background discovery must never run 64 KiB downloads")
        val initialPeerChecks = env.probeLog.count { it.second != "p0" && !it.third }
        assertEquals(98, initialPeerChecks, "Exactly 98 peer CHECK probes during initial pass")
        val initialTotalChecks = env.probeLog.count { !it.third }
        val initialTotalDownloads = env.probeLog.count { it.third }
        assertEquals(1, initialTotalDownloads, "Only 1 active DOWNLOAD during initial pass")

        // Change p99's live latency from cached 80ms to 95ms before TierRanking promotes it,
        // proving TierDecision uses FRESH measured time (95ms), NEVER cached 80ms!
        p99CheckMs = 95L
        clock.advanceUntil(115_000L) // crosses 90s ranking round + 10s confirmation -> switches p0 -> p99
        assertEquals("p99", env.active, "Tail profile p99 must be promoted via cache-guided ranking")

        val snapshot = journal.snapshot()
        val fasterEvent = snapshot.events.firstOrNull { it.kind == TierEventKind.FASTER }
        assertNotNull(fasterEvent)
        assertEquals("p99", fasterEvent!!.guid)
        assertEquals("p0", fasterEvent.decision?.previousGuid)
        assertEquals(500L, fasterEvent.decision?.previousCheckMs)
        assertEquals(95L, fasterEvent.decision?.candidateCheckMs, "Must record fresh 95ms, not cached 80ms")
        assertEquals(220L, fasterEvent.decision?.candidateDownloadMs)
        assertEquals(false, fasterEvent.decision?.recovery)
        assertTrue(snapshot.events.size <= TierJournal.MAX_EVENTS)
        assertTrue(snapshot.events.any { it.kind == TierEventKind.NETWORK }, "Decision history must not be evicted by discovery")

        // Verify saved profile order was never mutated
        assertEquals(savedOrder, env.groups.single().profiles)

        // Now measure steady-state budget over 1 full hour (3600s) and verify failed p10 is rechecked after 3 min
        p10Recovered = true
        val steadyStartLogIndex = env.probeLog.size
        clock.advanceBy(3_600_000)
        val steadyProbes = env.probeLog.drop(steadyStartLogIndex)
        val steadyNonActiveChecks = steadyProbes.count { it.second != env.active && !it.third }
        val steadyNonActiveDownloads = steadyProbes.count { it.second != env.active && it.third }
        val steadyActiveChecks = steadyProbes.count { it.second == env.active && !it.third }
        val steadyActiveDownloads = steadyProbes.count { it.second == env.active && it.third }
        assertEquals(0, steadyNonActiveDownloads, "No background 64 KiB downloads in steady state")
        // Steady-state discovery <= 120/hr (p99 is 95ms <= 99ms so TierRanking stays quiet)
        assertTrue(steadyNonActiveChecks in 1..TierDiscoveryScheduler.STEADY_MAX_PROBES_PER_HOUR,
            "Steady non-active checks=$steadyNonActiveChecks")
        // Verify p10 was rechecked after FAILURE_TTL_MS and is now cached OK
        assertTrue(steadyProbes.any { it.second == "p10" }, "Failed node p10 must be rechecked periodically")
        assertTrue(env.maxObservedNativeConcurrency.get() <= AutoTierPolicy.MAX_CANDIDATES)
        assertTrue(initialTotalChecks in 98..105, "Initial total checks=$initialTotalChecks")
        assertTrue(steadyActiveChecks in 215..240, "Steady active checks=$steadyActiveChecks")
        assertTrue(steadyActiveDownloads in 10..14, "Steady active downloads=$steadyActiveDownloads")
        assertEquals(1, env.switches.size)
        job.cancelAndJoin()
    }

    @Test
    fun `100-profile primary group recovers tail working node after network switch without waiting 50 minutes`() = runBlocking {
        val clock = VirtualClock()
        val primaryIds = (0 until 100).map { "p$it" }
        val groups = listOf(TierGroup("primary", primaryIds), TierGroup("backup", listOf("b1")))
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
        env.probeHandler = { net, guid, download ->
            when {
                guid == "b1" -> {
                    val ms = if (download) 250L else 120L
                    clock.sleep(ms)
                    TierSample(ms, ProbeOutcome.OK)
                }
                net == "wifi2" && guid == "p99" -> {
                    val ms = if (download) 280L else 110L
                    clock.sleep(ms)
                    TierSample(ms, ProbeOutcome.OK)
                }
                else -> {
                    clock.sleep(100)
                    TierSample(-1L, ProbeOutcome.TIMEOUT)
                }
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        // Switch to wifi2: p0..p98 are dead, only tail p99 works!
        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(130_000)
        assertEquals("p99", env.active, "Must discover tail p99 and recover within ~2 minutes")
        assertTrue(env.maxObservedNativeConcurrency.get() <= AutoTierPolicy.MAX_CANDIDATES)
        job.cancelAndJoin()
    }
}
