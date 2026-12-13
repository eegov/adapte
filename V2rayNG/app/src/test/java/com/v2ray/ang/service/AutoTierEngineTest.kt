package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AutoTierSettings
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
    var active: String = initialActive
    var runToken: Any = Any()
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
    val probeLog = mutableListOf<Triple<Long, String, Boolean>>()
    val limiter = NativeProbeLimiter(AutoTierPolicy.MAX_CANDIDATES, clock::sleep)
    private val activeNativeNow = AtomicInteger(0)
    val maxObservedNativeConcurrency = AtomicInteger(0)
    var probeHandler: suspend (network: Any, guid: String, download: Boolean) -> TierSample =
        { _, _, _ -> TierSample(100L, ProbeOutcome.OK) }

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
        signals.value = TierSignal(net, isReady, handoverVersion)
    }

    fun selectManually(guid: String) {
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
        if (settings.groupIds.isEmpty()) return null
        val cfg = profiles[active]?.takeIf(AutoTierPolicy::isEligibleProfile) ?: return null
        val activeGroups = groups.filter { it.id in settings.groupIds }
        if (activeGroups.none { g -> g.profiles.any { it != active } }) return null
        return TierSnapshot(runToken, active, cfg, net, settings, activeGroups, delayTestUrl())
            .takeIf { it.contains(active, cfg) }
    }

    override fun eligible(guid: String): ProfileItem? =
        profiles[guid]?.takeIf(AutoTierPolicy::isEligibleProfile)

    override suspend fun measure(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        download: Boolean
    ): TierSample {
        probeLog.add(Triple(clock.now, guid, download))
        if (!useLimiter) {
            return probeHandler(snapshot.network, guid, download)
        }
        var sample = TierSample(-1L, ProbeOutcome.TIMEOUT)
        var timedOut = false
        limiter.measure(workers, snapshot.settings.timeoutSeconds * 1000L, { timedOut = true }) {
            val current = activeNativeNow.incrementAndGet()
            maxObservedNativeConcurrency.accumulateAndGet(current, ::maxOf)
            try {
                sample = probeHandler(snapshot.network, guid, download)
                sample.elapsed
            } finally {
                activeNativeNow.decrementAndGet()
            }
        }
        return if (timedOut) TierSample(-1L, ProbeOutcome.TIMEOUT) else sample
    }

    override fun switch(
        snapshot: TierSnapshot,
        target: String,
        candidate: ProfileItem,
        onRestored: () -> Unit,
        valid: () -> Boolean
    ): Boolean {
        if (!valid()) return false
        if (!switchSucceeds) {
            if (triggerRollbackOnFail) onRestored()
            return false
        }
        switches.add(Triple(clock.now, active, target))
        active = target
        runToken = Any()
        return true
    }

    override fun canCommit(snapshot: TierSnapshot, target: String, candidate: ProfileItem): Boolean {
        return !reloading && ready && network == snapshot.network && runToken === snapshot.run &&
            active == snapshot.active && eligible(active) == snapshot.config && eligible(target) == candidate
    }

    override fun searching(active: Boolean) {}
}

class AutoTierEngineTest {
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
        val failoverEvent = requireNotNull(journal.since(0)).events.first { it.kind == TierEventKind.SWITCH }
        assertEquals("b1", failoverEvent.guid)
        assertEquals("p1", failoverEvent.decision?.previousGuid)
        assertNull(failoverEvent.decision?.candidateCheckMs)
        assertEquals(300L, failoverEvent.decision?.candidateDownloadMs)
        assertEquals(false, failoverEvent.decision?.recovery)

        // Return to normal wifi2 -> checks primary in first cycle, confirms after <=10s + probe time
        val returnedAt = clock.now
        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(5_000)
        assertEquals("b1", env.active, "Must not switch blindly on first probe")
        clock.advanceBy(10_000)
        assertEquals("p1", env.active, "Must recover to primary after short confirmation pause")
        val recoveryDuration = env.switches.last().first - returnedAt
        assertTrue(recoveryDuration in 10_000L..13_000L, "Expected ~10s + probes, got $recoveryDuration")

        val recoveryEvent = requireNotNull(journal.since(0)).events.first { it.kind == TierEventKind.SWITCH }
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
        val env = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("primary", "backup")), groups, "b1", "mobile")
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
        assertEquals(90_000L, requireNotNull(journal.since(0)).nextRecovery, "b1->b2 switch must preserve 90s recovery timer")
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
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        clock.advanceBy(1_000)

        // Start probe on wifi2, then switch to wifi3 before stale probe finishes
        env.setNetwork("wifi2", true, bumpHandover = true)
        clock.advanceBy(100)
        env.setNetwork("wifi3", true, bumpHandover = true)
        env.selectManually("manual")
        staleGate.complete(Unit)
        clock.advanceBy(2_000)

        val checkCond = ProbeCondition(env.delayTestUrl(), env.settings.timeoutSeconds)
        assertNull(engine.cache.freshCheck("p1", "wifi3", env.profiles["p1"]!!, checkCond, clock.now))
        assertEquals("manual", env.active)
        assertTrue(env.switches.isEmpty())

        // Stop cleanly
        job.cancelAndJoin()
        assertFalse(job.isActive)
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

        val events = requireNotNull(journal.since(0)).events
        val failed = events.firstOrNull { it.kind == TierEventKind.SWITCH_FAILED }
        assertNotNull(failed)
        assertEquals("p1", failed!!.guid)
        assertEquals("b1", failed.decision?.previousGuid)
        assertTrue(failed.decision?.recovery == true)
        assertEquals(100L, failed.decision?.candidateCheckMs)
        assertEquals(100L, failed.decision?.candidateDownloadMs)
        assertTrue(events.any { it.kind == TierEventKind.ROLLBACK && it.guid == "b1" })
        assertEquals("b1", env.active)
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
        clock.advanceBy(10_500)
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
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, env.signals) }
        try {
            clock.advanceBy(35_000)
            assertEquals(2, env.limiter.inFlight)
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

        val snapshot = requireNotNull(journal.since(0))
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
        assertTrue(steadyActiveChecks in 100..125, "Steady active checks=$steadyActiveChecks")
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
