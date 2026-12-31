package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.handler.AutoTierSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoTierTimingTest {
    private data class Link(
        val rate: Int, val first: Long, val gap: Long = 0, val gapAt: Int = 8,
        val blocked: TierDownload? = null, val threshold: Int = 16
    )

    private data class Case(
        val id: String,
        val target: String?,
        val limit: Long,
        val count: Int = 1,
        val peer: Boolean = false,
        val handover: Boolean = true,
        val link: Link? = null,
        val fault: String? = null,
        val proxy: Boolean = true
    )

    private val cases = listOf(
        Case("S1", "r1", 6_000),
        Case("stalled-body", "r1", 6_000),
        Case("revived", "r1", 7_000),
        Case("S2", "r1", 6_000, 2, peer = true),
        Case("S3", "r2", 21_000, 2, handover = false),
        Case("S4", "r1", 34_000, 2, peer = true),
        Case("S4-jitter", "r1", 34_000, 2, peer = true),
        Case("Z1", "r1", 17_000, handover = false),
        Case("Z2", "r2", 15_000, 2, peer = true),
        Case("Z3", "r1", 9_000),
        Case("C2", "r4", 32_000, 4, handover = false),
        Case("H1", "r1", 7_000, 30),
        Case("H1b", "r1", 6_000, 30),
        Case("H2", "r4", 32_000, 10, handover = false),
        Case("H2", "r7", 47_000, 10, handover = false),
        Case("H2", "r9", 47_000, 10, handover = false),
        Case("H2", "r15", 77_000, 15, handover = false),
        Case("H2", "r25", 137_000, 25, handover = false),
        Case("H3-fast", "p", 26_000, 40, peer = true, handover = false),
        Case("H3-hang", "p", 31_000, 40, peer = true, handover = false),
        Case("extra", "r3", 29_000, 3, peer = true),
        Case("K1", "r1", 6_000, link = Link(10, 400)),
        Case("K1", "r1", 42_000, handover = false, link = Link(10, 400)),
        Case("K2", "r1", 5_000),
        Case("K2", "r1", 38_200, handover = false),
        Case("K4", null, 299_900, link = Link(24, 1_200)),
        Case("K4", null, 270_000, handover = false, link = Link(24, 1_200)),
        Case("K-late", null, 299_900, link = Link(32, 1_600)),
        Case("K-late", null, 270_000, handover = false, link = Link(32, 1_600)),
        Case("K-slow", "r1", 6_000, link = Link(14, 200)),
        Case("K-google", "r1", 6_000, link = Link(10, 200, blocked = TierDownload.CLOUDFLARE)),
        Case("K-pause", null, 20_000, link = Link(64, 1_000, 1_000, blocked = TierDownload.GOOGLE)),
        Case("K-pause", null, 50_000, handover = false, link = Link(24, 300, 1_000)),
        Case("native", "r1", 6_000),
        Case("native", "r1", 6_000, peer = true),
        Case("native", "r1", 17_000, handover = false),
        Case("native", "r1", 21_000, peer = true, handover = false),
        Case("return", "a", 371_000, handover = false),
        Case("remembered", "r1", 36_000, 3, handover = false),
        Case("remembered", "r1", 36_000, 30, handover = false)
    ) + listOf(6, 30, 100).flatMap { count ->
        listOf(
            Case("G1", "reserve", if (count == 100) 1_150_000 else 870_000, count, handover = false),
            Case("G2", "reserve", if (count == 100) 980_000 else 800_000, count, handover = false)
        )
    }

    @Test
    fun `a pause keeps every passing Cloudflare stream and a slow stream costs at most one extra second`() {
        for (rate in listOf(14, 24, 32, 64)) for (gap in listOf(0L, 1_000L, 1_500L)) {
            for (handover in listOf(true, false)) for (threshold in listOf(16, 32)) {
                val link = Link(rate, 300, gap, 24, TierDownload.GOOGLE, threshold)
                compareWithDev(Case("K-grid", "r1", 25_000, handover = handover, link = link))
            }
        }
    }

    @Test
    fun `a second Cloudflare request can recover after a reset silence or stalled body`() {
        for (fault in listOf("reset", "silent", "stall")) for (proxy in listOf(false, true)) {
            for (handover in listOf(false, true)) for (rate in listOf(32, 64, 200)) {
                val link = Link(rate, 200, blocked = TierDownload.GOOGLE)
                compareWithDev(Case("K-first", "r1", 25_000, handover = handover, link = link,
                    fault = fault, proxy = proxy))
            }
        }
    }

    private fun compareWithDev(case: Case) {
        val dev = runCase(case, reference = true)
        val actual = runCase(case)
        if (dev == null) assertEquals(null, actual, case.toString())
        else assertTrue(actual != null && actual <= dev + 1_000, "$case dev=$dev actual=$actual")
    }

    @Test
    fun `time from outage to first selection stays within the dev budget`() {
        val results = cases.associateWith { runCase(it) }
        results.forEach { (case, ms) -> println("$case elapsedMs=$ms") }
        results.forEach { (case, ms) ->
            if (case.target == null) assertEquals(null, ms, "$case switched")
            else assertTrue(ms != null && ms in 0..case.limit, "$case took $ms ms")
        }
    }

    private fun runCase(case: Case, reference: Boolean = false): Long? = runBlocking {
        val clock = VirtualClock()
        val start = when {
            case.handover -> 100L
            case.id == "G2" -> 200_000L
            case.id == "return" || case.fault != null -> 0L
            case.id == "remembered" -> 400_000L
            else -> 30_000L
        }
        val main = when {
            case.id == "S3" -> listOf("p1", "p2")
            case.peer -> listOf("a", "p")
            else -> listOf("a")
        }
        val groups = listOf(TierGroup("m", main), TierGroup("r", (1..case.count).map { "r$it" }))
        val active = if (case.id == "S3" || case.id == "return") "r1" else "a"
        val settings = AutoTierSettings(groupIds = listOf("m", "r"), minKibPerSecond = case.link?.threshold ?: 16)
        val fake = FakeAutoTierEnv(clock, settings, groups, active)
        val ok = TierSample(50L, ProbeOutcome.OK)
        val error = TierSample(-1L, ProbeOutcome.ERROR)

        var streams = 0
        var googleStreams = 0
        var cloudflareRequests = 0
        var goodStreams = 0
        suspend fun stream(download: TierDownload, onData: () -> Unit): TierSample {
            val began = clock.now
            val link = checkNotNull(case.link)
            clock.sleep(link.first)
            val google = download == TierDownload.GOOGLE
            streams++
            if (google) googleStreams++
            try {
                var kib = 0.0
                var paused = false
                while (kib < 64) {
                    if (!paused && kib >= link.gapAt && link.gap > 0) {
                        paused = true
                        streams--
                        if (google) googleStreams--
                        try {
                            clock.sleep(link.gap)
                        } finally {
                            streams++
                            if (google) googleStreams++
                        }
                    }
                    onData()
                    clock.sleep(50)
                    assertTrue(googleStreams == 0 || googleStreams == streams, "Google shared the channel with Cloudflare")
                    kib += link.rate * 0.05 / streams
                }
            } finally {
                if (google) googleStreams--
                streams--
            }
            val elapsed = clock.now - began
            val passed = elapsed <= 64_000L / link.threshold
            if (passed) goodStreams++
            return TierSample(elapsed, if (passed) ProbeOutcome.OK else ProbeOutcome.SLOW)
        }

        suspend fun response(guid: String, google: Boolean, download: Boolean = true): TierSample {
            if (case.id == "native") {
                if (clock.now < start) return ok
                if (guid == "r1") clock.sleep(1_000) else withContext(NonCancellable) { clock.sleep(12_000) }
                return ok
            }
            if (case.id == "return" || case.id == "remembered") {
                if (guid == active) {
                    if (case.id == "remembered" && clock.now >= start) clock.sleep(12_000)
                    if (download && !google && clock.now in 295_000L..320_000L) {
                        clock.sleep(200)
                        return error
                    }
                } else {
                    if (case.id == "return" && clock.now < 330_000) return error
                    if (google) {
                        withContext(NonCancellable) { clock.sleep(if (case.id == "return") 200 else 12_000) }
                        return error
                    }
                }
                return ok
            }
            if (case.id.startsWith("G")) {
                if (clock.now < 30_000 || !download && (case.id == "G1" || guid != active || clock.now < start)) return ok
                if (google && (guid != active || clock.now < start)) clock.sleep(1_000)
                else if (guid == fake.active) clock.sleep(12_000)
                else withContext(NonCancellable) { clock.sleep(12_000) }
                return ok
            }
            if (case.id.startsWith("K")) {
                if (guid != active && clock.now >= 100) clock.sleep(1_000)
                if (case.id == "K-grid" && guid == active && clock.now >= start) return error
                return if (guid == active && clock.now > start) error else ok
            }
            if (clock.now < start && (case.id != "S3" || guid == active)) return ok
            if (guid == active) {
                if (case.id == "extra") return error
                if (case.id == "Z2" || case.id == "Z3" && clock.now < 2_000) {
                    clock.sleep(200)
                    return error
                }
                clock.sleep(12_000)
                return ok
            }
            if (case.id.startsWith("H3") && (guid == "p" || case.id == "H3-fast" || google)) {
                clock.sleep(200)
                return if (!google && guid == "p" && clock.now >= 50_000) ok else error
            }
            if (case.id == "revived" && (google || clock.now < start + 5_000)) return error
            if ((guid == case.target || case.id == "S2" && guid == "r2") && google == case.id.startsWith("S4")) {
                if (case.id == "S2") {
                    withContext(NonCancellable) { clock.sleep(3_900) }
                    return TierSample(3_900, ProbeOutcome.OK)
                }
                clock.sleep(if (google) 500 else 1_000)
                return ok
            }
            if (case.id.startsWith("H1") || case.id == "extra" && guid == "r2") {
                clock.sleep(200)
                return error
            }
            // A timed-out candidate still occupies a JNI permit until the native call returns.
            withContext(NonCancellable) { clock.sleep(12_000) }
            return ok
        }
        fake.probeHandler = { _, guid, download -> response(guid, false, download) }
        fake.googleHandler = { guid -> response(guid, true) }
        if (case.id != "native" && case.proxy) fake.startCore()
        var savedByGoogle = false
        val tunnel = object : AutoTierEnv by fake {
            override suspend fun measure(
                workers: CoroutineScope, snapshot: TierSnapshot, guid: String, download: TierDownload?,
                onData: () -> Unit
            ): TierSample {
                if (guid != fake.active || case.id == "native") return fake.measure(workers, snapshot, guid, download)
                if (guid == active && download == TierDownload.GOOGLE && clock.now in 295_000L..320_000L) {
                    savedByGoogle = true
                }
                return withinOrNull(snapshot.settings.timeoutSeconds * 1_000L, clock::sleep) {
                    if (guid == active && download != null && clock.now >= start && case.id.startsWith("K")) {
                        if (download == TierDownload.GOOGLE) assertTrue(case.proxy)
                        if (download == TierDownload.CLOUDFLARE && cloudflareRequests++ == 0 && case.fault != null) {
                            if (case.fault == "stall") {
                                clock.sleep(300)
                                onData()
                            }
                            clock.sleep(if (case.fault == "reset") 200 else 12_000)
                            return@withinOrNull error.copy(download = download)
                        }
                        if (case.link?.blocked == download) clock.sleep(12_000)
                        val result = if (case.id == "K2" || case.id == "K-late" && download == TierDownload.CLOUDFLARE) {
                            clock.sleep(if (download == TierDownload.GOOGLE) 12_000 else 200)
                            error
                        } else stream(download, onData)
                        return@withinOrNull result.copy(download = download)
                    }
                    if (case.id == "stalled-body" && clock.now >= start && download == TierDownload.CLOUDFLARE) {
                        clock.sleep(100)
                        onData()
                    }
                    response(guid, download == TierDownload.GOOGLE, download != null).copy(download = download)
                } ?: TierSample(-2L, ProbeOutcome.TIMEOUT, download)
            }
        }
        if (reference) {
            val snapshot = checkNotNull(fake.snapshot())
            suspend fun cloudflare(seconds: Int = settings.timeoutSeconds) = tunnel.measure(
                this, snapshot.copy(settings = settings.copy(timeoutSeconds = seconds)),
                active, TierDownload.CLOUDFLARE
            ).outcome == ProbeOutcome.OK

            clock.advanceUntil(start)
            val dev = async {
                if (case.handover) {
                    val first = async { cloudflare() }
                    val confirm = async {
                        clock.sleep(3_000)
                        cloudflare(if (first.isCompleted) settings.timeoutSeconds else 1)
                    }
                    try {
                        if (first.await() || confirm.await()) return@async null
                    } finally {
                        confirm.cancel()
                    }
                } else {
                    // K-grid starts with a failed short check. K-first starts with a download.
                    if (case.fault != null && cloudflare()) return@async null
                    clock.sleep(5_000)
                    if (cloudflare()) return@async null
                    clock.sleep(1_000)
                }
                clock.now - start
            }
            clock.advanceBy(case.limit)
            return@runBlocking dev.await()
        }
        val engine = AutoTierEngine(tunnel, TierJournal(), clock::now, clock::now, sleep = { ms ->
            val lateStart = case.id == "S4-jitter" && clock.now == start && ms == 1_000L
            clock.sleep(if (lateStart) ms + 50 else ms)
        })
        val job = launch { engine.run(this, fake.signals) }
        try {
            if (case.handover) {
                clock.advanceUntil(start)
                fake.setNetwork("cell", true)
                if (case.id == "H1") {
                    clock.advanceBy(1_050)
                    fake.setNetwork("cell", true, bumpHandover = true)
                    fake.startCore()
                }
            }
            clock.advanceUntil(start + case.limit)
            if (case.id == "remembered" || case.id == "return") {
                assertTrue(savedByGoogle, case.id)
                assertTrue(fake.downloads.none { it.second != active && it.third == TierDownload.GOOGLE })
            }
            if (case.target == null) assertTrue(goodStreams > 0, "No successful active download")
            val first = fake.switches.firstOrNull()
            if (first != null && case.target == "reserve") {
                assertTrue(first.third in groups.last().profiles)
                val candidates = fake.downloads.filter { it.second != active && it.first <= first.first }
                val tried = candidates.takeWhile { it.third == TierDownload.CLOUDFLARE }.map { it.second }
                assertEquals(groups.last().profiles.toSet(), tried.toSet(), case.id)
                assertTrue(candidates.any { it.second == first.third && it.third == TierDownload.GOOGLE })
            } else if (first != null) assertEquals(case.target, first.third, case.id)
            assertTrue(fake.maxObservedNativeConcurrency.get() <= 3)
            first?.first?.minus(start)
        } finally {
            job.cancel()
            clock.advanceBy(15_000)
            job.join()
        }
    }

    @Test
    fun `one available endpoint at 20 KiB per second keeps the active tunnel during handover`() = runBlocking {
        for ((working, timeout, stall) in listOf(
            Triple(TierDownload.CLOUDFLARE, 5, false), Triple(TierDownload.GOOGLE, 5, false),
            Triple(TierDownload.GOOGLE, 4, false), Triple(TierDownload.GOOGLE, 5, true)
        )) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", listOf("r1")))
            val settings = AutoTierSettings(groupIds = listOf("m", "r"), timeoutSeconds = timeout)
            val fake = FakeAutoTierEnv(clock, settings, groups, "a")
            fake.startCore()
            val requests = mutableListOf<TierDownload>()
            val tunnel = object : AutoTierEnv by fake {
                override suspend fun measure(
                    workers: CoroutineScope, snapshot: TierSnapshot, guid: String, download: TierDownload?,
                    onData: () -> Unit
                ): TierSample {
                    if (snapshot.network != "cell" || guid != "a" || download == null) {
                        return TierSample(50L, ProbeOutcome.OK, download)
                    }
                    requests.add(download)
                    if (download != working) {
                        val budget = snapshot.settings.timeoutSeconds * 1_000L
                        if (stall && budget > 1_200) {
                            clock.sleep(1_200)
                            onData()
                            clock.sleep(budget - 1_200)
                        } else clock.sleep(budget)
                        return TierSample(-2L, ProbeOutcome.TIMEOUT, download)
                    }
                    repeat(8) {
                        clock.sleep(400)
                        onData()
                    }
                    return TierSample(3_200, ProbeOutcome.OK, download)
                }
            }
            val engine = AutoTierEngine(tunnel, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(100)
                fake.setNetwork("cell", true)
                clock.advanceUntil(12_000)
                assertEquals(2, requests.count { it == TierDownload.CLOUDFLARE })
                val googleAttempts = when {
                    stall -> 2
                    working == TierDownload.GOOGLE -> 1
                    else -> 0
                }
                assertEquals(googleAttempts, requests.count { it == TierDownload.GOOGLE })
                assertTrue(fake.switches.isEmpty(), "working=$working timeout=$timeout stall=$stall")
                val sample = engine.cache.freshDownload("a", "cell", fake.profiles.getValue("a"),
                    ProbeMethod.DOWNLOAD_LOCAL_PROXY, ProbeCondition(working.url, timeout, 16), clock.now)
                assertEquals(3_200L, sample?.elapsedMs)
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `without a local proxy Google cannot occupy the retry slot`() = runBlocking {
        val clock = VirtualClock()
        val settings = AutoTierSettings(groupIds = listOf("m"), downloadSeconds = 30)
        val fake = FakeAutoTierEnv(clock, settings, listOf(TierGroup("m", listOf("a", "b"))), "a")
        fake.probeHandler = { _, guid, download ->
            if (guid == "a" && download) TierSample(-1L, ProbeOutcome.ERROR) else TierSample(50L, ProbeOutcome.OK)
        }
        fake.googleHandler = { error("Speculative native request") }
        val engine = AutoTierEngine(fake, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, fake.signals) }
        try {
            clock.advanceUntil(6_000)
            assertEquals(Triple(5_000L, "a", "b"), fake.switches.single())
            assertEquals(listOf(TierDownload.CLOUDFLARE, TierDownload.CLOUDFLARE),
                fake.downloads.filter { it.second == "a" }.map { it.third })
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `alternating batches advance both queues independently and active checks start with Cloudflare`() = runBlocking {
        for (winner in listOf("r1", "r4")) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", (1..6).map { "r$it" }))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
            val error = TierSample(-1L, ProbeOutcome.ERROR)
            fake.probeHandler = { _, guid, _ -> if (fake.active == guid && guid == winner) TierSample(100, ProbeOutcome.OK) else error }
            fake.googleHandler = { if (it == winner) TierSample(100, ProbeOutcome.OK) else error }
            val engine = AutoTierEngine(fake, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(56_000)
                val at = if (winner == "r1") 15_000L else 25_000L
                assertEquals(listOf(Triple(at, "a", winner)), fake.switches)
                val attempts = fake.downloads.filter { it.second != "a" && it.first <= at }
                assertEquals((1..6).map { "r$it" }, attempts.take(6).map { it.second })
                assertTrue(attempts.take(6).all { it.third == TierDownload.CLOUDFLARE })
                val google = attempts.filter { it.third == TierDownload.GOOGLE }
                assertEquals((1..google.size).map { "r$it" }, google.map { it.second })
                assertEquals(listOf(15_000L, 25_000L).filter { it <= at }, google.map { it.first }.distinct())
                if (winner == "r4") assertTrue(attempts.any { it.first == 20_000L && it.third == TierDownload.CLOUDFLARE })
                assertEquals(Triple(at + 15_000, winner, TierDownload.CLOUDFLARE), fake.downloads.last())
                fake.probeHandler = { _, _, _ -> TierSample(100, ProbeOutcome.OK) }
                fake.setNetwork("cell", true)
                clock.drain()
                assertEquals(TierDownload.CLOUDFLARE, fake.downloads.last { it.second == winner }.third)
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `a group update during Google keeps the full retry interval from the first failure`() = runBlocking {
        for (delay in listOf(1_000L, 12_000L)) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", listOf("r1", "r2")))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
            fake.startCore()
            fake.useLimiter = false
            fake.probeHandler = { _, guid, _ ->
                if (guid == "a") TierSample(-1L, ProbeOutcome.ERROR) else TierSample(100, ProbeOutcome.OK)
            }
            fake.googleHandler = {
                clock.sleep(delay)
                TierSample(-1L, ProbeOutcome.ERROR)
            }
            val engine = AutoTierEngine(fake, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(500)
                fake.groups = listOf(groups.first(), TierGroup("r", listOf("r2", "r1")))
                clock.advanceUntil(6_000)
                assertEquals(Triple(5_000L, "a", "r2"), fake.switches.single())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `a pending Google download cannot change the ready handover winner`() = runBlocking {
        val clock = VirtualClock()
        val groups = listOf(TierGroup("m", listOf("a", "p")), TierGroup("r", listOf("r1")))
        val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
        fake.startCore()
        val tunnel = object : AutoTierEnv by fake {
            override suspend fun measure(
                workers: CoroutineScope, snapshot: TierSnapshot, guid: String, download: TierDownload?,
                onData: () -> Unit
            ): TierSample {
                if (snapshot.network == "cell") {
                    if (download == TierDownload.GOOGLE) {
                        onData()
                        clock.sleep(12_000)
                    }
                    if (guid == "a") {
                        clock.sleep(200)
                        return TierSample(-1, ProbeOutcome.ERROR, download)
                    }
                    clock.sleep(if (guid == "p") 3_000 else 1_000)
                }
                return TierSample(50, ProbeOutcome.OK, download)
            }
        }
        val engine = AutoTierEngine(tunnel, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, fake.signals) }
        try {
            clock.advanceUntil(100)
            fake.setNetwork("cell", true)
            clock.advanceUntil(4_300)
            assertEquals("r1", fake.switches.single().third)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `one throwing candidate does not cancel its peers or bypass retry delay`() = runBlocking {
        for (handover in listOf(false, true)) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", listOf("r1", "r2")))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
            val errors = mutableListOf<String?>()
            val env = object : AutoTierEnv by fake {
                override fun failed(guid: String?, e: Exception) { errors.add(guid) }
            }
            fake.probeHandler = { network, guid, download ->
                when {
                    !download || handover && network != "cell" -> TierSample(50, ProbeOutcome.OK)
                    guid == "a" -> TierSample(-1, ProbeOutcome.ERROR)
                    guid == "r1" -> error("candidate failed")
                    else -> {
                        clock.sleep(100)
                        TierSample(100, ProbeOutcome.OK)
                    }
                }
            }
            val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                if (handover) {
                    clock.advanceUntil(100)
                    fake.setNetwork("cell", true)
                }
                clock.advanceUntil(6_000)
                assertEquals(listOf("r1"), errors)
                assertEquals("r2", fake.switches.single().third)
                assertEquals(0, fake.limiter.inFlight)
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `interruption on the second address preserves completed batches on the same route`() = runBlocking {
        for (gap in listOf("missing", "stale", "reload")) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", (1..6).map { "r$it" }))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
            val failed = TierSample(-1, ProbeOutcome.ERROR)
            var missing = 0
            var interrupted = false
            val env = object : AutoTierEnv by fake {
                override fun snapshot(): TierSnapshot? {
                    if (missing == 0) return fake.snapshot()
                    missing--
                    return null
                }
            }
            fake.probeHandler = { _, _, _ -> failed }
            fake.googleHandler = { guid ->
                if (guid == "r6" && !interrupted) {
                    interrupted = true
                    if (gap == "stale") missing = 2
                    if (gap == "reload") clock.sleep(500)
                }
                if (guid == "r6") TierSample(50, ProbeOutcome.OK) else failed
            }
            val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(24_999)
                if (gap == "missing") missing = 1
                if (gap == "reload") {
                    clock.advanceUntil(25_050)
                    fake.setNetwork("wifi1", true, bumpHandover = true)
                }
                clock.advanceUntil(61_000)
                assertEquals("r6", fake.switches.firstOrNull()?.third, gap)
                val switchedAt = fake.switches.first().first
                val attempts = fake.downloads.filter { it.second != "a" && it.first in 25_000L..switchedAt }
                if (gap != "missing") assertTrue(attempts.count { it.second == "r6" } >= 2, gap)
                if (gap == "reload") assertEquals(listOf("r6"), attempts.filter { it.first > 25_000 }.map { it.second })
                assertTrue(attempts.all { it.third == TierDownload.GOOGLE }, gap)
                assertEquals(1, fake.downloads.count {
                    it.first <= switchedAt && it.second == "r1" && it.third == TierDownload.GOOGLE
                }, gap)
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `new probe conditions start a fresh candidate rotation`() = runBlocking {
        for (settingsChanged in listOf(true, false)) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", (1..6).map { "r$it" }))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
            fake.probeHandler = { _, _, _ -> TierSample(-1L, ProbeOutcome.ERROR) }
            val engine = AutoTierEngine(fake, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(6_000)
                if (settingsChanged) fake.settings = fake.settings.copy(minKibPerSecond = 32)
                else fake.checkUrl = "https://check.example/changed"
                clock.advanceUntil(15_000)
                val attempts = fake.downloads.filter { it.second != "a" }
                val first = listOf("r1", "r2", "r3")
                assertEquals(first + first, attempts.map { it.second })
                assertTrue(attempts.all { it.third == TierDownload.CLOUDFLARE })
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    private fun FakeAutoTierEnv.withLocalDownloads(
        clock: VirtualClock,
        response: suspend (TierDownload, () -> Unit) -> TierSample
    ): AutoTierEnv {
        val fake = this
        startCore()
        return object : AutoTierEnv by fake {
            override suspend fun measure(
                workers: CoroutineScope, snapshot: TierSnapshot, guid: String, download: TierDownload?,
                onData: () -> Unit
            ): TierSample {
                if (guid != snapshot.active || download == null) return fake.measure(workers, snapshot, guid, download)
                fake.downloads.add(Triple(clock.now, guid, download))
                return withinOrNull(snapshot.settings.timeoutSeconds * 1_000L, clock::sleep) {
                    response(download, onData).copy(download = download)
                } ?: TierSample(-2, ProbeOutcome.TIMEOUT, download)
            }
        }
    }

    @Test
    fun `F1a and F1b core reload during Google does not restart fast recovery`() = runBlocking {
        for (reload in listOf(1_000L, 2_000L, 3_900L)) for (revived in listOf(false, true)) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("p")), TierGroup("r", listOf("r1", "r2")))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "r1")
            val error = TierSample(-1L, ProbeOutcome.ERROR)
            val ok = TierSample(50, ProbeOutcome.OK)
            fake.probeHandler = { _, guid, download ->
                withContext(NonCancellable) {
                    when {
                        clock.now < 100 -> if (guid == "p") error else ok
                        guid == "r1" || guid == "p" && clock.now < 1_000 -> {
                            clock.sleep(200)
                            error
                        }
                        else -> {
                            val ms = when {
                                guid == "r2" -> 1_000L
                                revived -> 400L
                                download -> 12_000L
                                else -> 100L
                            }
                            clock.sleep(ms)
                            TierSample(ms, ProbeOutcome.OK)
                        }
                    }
                }
            }
            val env = fake.withLocalDownloads(clock) { download, _ ->
                if (clock.now < 100) ok else {
                    clock.sleep(200)
                    if (download == TierDownload.GOOGLE) clock.sleep(12_000)
                    error
                }
            }
            val journal = TierJournal()
            val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(100)
                fake.setNetwork("cell", true)
                clock.advanceUntil(100 + reload)
                val events = checkNotNull(journal.reply(TierCursor(), clock::now).events)
                assertEquals(1, events.count { it.guid == "r1" && it.time == 300L && it.outcome == ProbeOutcome.ERROR })
                assertEquals(Triple(300L, "r1", TierDownload.GOOGLE), fake.downloads.last())
                fake.setNetwork("cell", true, bumpHandover = true)
                fake.startCore()
                val dev = reload + if (revived) 600 else 5_200
                clock.advanceUntil(100 + dev + 1_000)
                val first = fake.switches.firstOrNull()
                assertEquals(if (revived) "p" else "r2", first?.third, "reload=$reload dev=$dev")
                assertTrue(checkNotNull(first).first - 100 <= dev + 1_000)
            } finally {
                job.cancel()
                clock.advanceBy(15_000)
                job.join()
            }
        }
    }

    @Test
    fun `F2 stale failed check restarts immediately without Google or a retry pause`() = runBlocking {
        for (retry in listOf(5, 60)) for (groupsChanged in listOf(true, false)) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", listOf("r1", "r2")))
            val settings = AutoTierSettings(groupIds = listOf("m", "r"), retrySeconds = retry)
            val fake = FakeAutoTierEnv(clock, settings, groups, "a")
            val ok = TierSample(50, ProbeOutcome.OK)
            fake.probeHandler = { _, guid, _ ->
                if (clock.now < 30_000) ok else withContext(NonCancellable) {
                    clock.sleep(if (guid == "a") 12_000 else 1_000)
                    TierSample(1_000, ProbeOutcome.OK)
                }
            }
            val env = fake.withLocalDownloads(clock) { _, _ ->
                if (clock.now >= 30_000) clock.sleep(12_000)
                ok
            }
            val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(32_000)
                if (groupsChanged) fake.groups = listOf(groups.first(), TierGroup("r", listOf("r2", "r1")))
                else fake.settings = settings.copy(minKibPerSecond = 17)
                val dev = if (groupsChanged) 11_000L else 16_000L + retry * 1_000L
                clock.advanceUntil(30_000 + dev + 1_000)
                assertEquals(Triple(35_000L, "a", TierDownload.CLOUDFLARE), fake.downloads.first { it.first >= 35_000 })
                val first = fake.switches.firstOrNull()
                assertEquals(if (groupsChanged) "r2" else "r1", first?.third, "retry=$retry dev=$dev")
                assertTrue(checkNotNull(first).first - 30_000 <= dev + 1_000)
            } finally {
                job.cancel()
                clock.advanceBy(15_000)
                job.join()
            }
        }
    }

    @Test
    fun `F3 the only candidate throwing cannot cancel a healthy active download`() = runBlocking {
        for (duration in listOf(500L, 2_000L)) {
            val clock = VirtualClock()
            val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", listOf("r1")))
            val fake = FakeAutoTierEnv(clock, AutoTierSettings(groupIds = listOf("m", "r")), groups, "a")
            val failures = mutableListOf<String?>()
            fake.probeHandler = { network, guid, download ->
                if (network == "cell" && guid == "r1" && download) error("bad candidate")
                TierSample(50, ProbeOutcome.OK)
            }
            val tunnel = fake.withLocalDownloads(clock) { _, onData ->
                if (clock.now < 100) TierSample(50, ProbeOutcome.OK) else {
                    onData()
                    clock.sleep(duration)
                    TierSample(duration, ProbeOutcome.OK)
                }
            }
            val env = object : AutoTierEnv by tunnel {
                override fun failed(guid: String?, e: Exception) { failures.add(guid) }
            }
            val journal = TierJournal()
            val engine = AutoTierEngine(env, journal, clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(100)
                fake.setNetwork("cell", true)
                clock.advanceUntil(100 + duration + 1_000)
                val events = checkNotNull(journal.reply(TierCursor(), clock::now).events)
                assertTrue(events.any {
                    it.guid == "a" && it.kind == TierEventKind.DOWNLOAD && it.time >= 100 &&
                        it.outcome == ProbeOutcome.OK && it.elapsed == duration
                }, "active download missing after $duration ms")
                clock.advanceUntil(120_000)
                assertEquals(if (duration < 1_000) emptyList<String>() else listOf("r1"), failures)
                assertTrue(fake.switches.isEmpty())
            } finally {
                job.cancelAndJoin()
            }
        }
    }

    @Test
    fun `only the throwing reserve waits for the configured retry`() = runBlocking {
        val clock = VirtualClock()
        val settings = AutoTierSettings(groupIds = listOf("m", "r"), retrySeconds = 7)
        val groups = listOf(TierGroup("m", listOf("a")), TierGroup("r", listOf("r1")))
        val fake = FakeAutoTierEnv(clock, settings, groups, "a")
        val failures = mutableListOf<Long>()
        fake.useLimiter = false
        fake.probeHandler = { network, guid, _ ->
            if (network == "cell" && guid == "r1") error("early probe failed")
            TierSample(100, if (network == "cell") ProbeOutcome.ERROR else ProbeOutcome.OK)
        }
        val env = object : AutoTierEnv by fake {
            override fun failed(guid: String?, e: Exception) {
                assertEquals("r1", guid)
                failures.add(clock.now)
            }
        }
        val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
        val job = launch { engine.run(this, fake.signals) }
        try {
            clock.advanceUntil(100)
            fake.setNetwork("cell", true)
            clock.advanceUntil(8_100)
            assertEquals(listOf(1_100L), failures)
            assertEquals(Triple(3_100L, "a", TierDownload.CLOUDFLARE), fake.downloads.first { it.first > 1_100 })
            assertEquals(1, fake.downloads.count { it.second == "r1" })
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun `S5 exceptions after a failure wait the full configured retry`() = runBlocking {
        for (seconds in listOf(5, 7)) {
            val clock = VirtualClock()
            val settings = AutoTierSettings(groupIds = listOf("m"), retrySeconds = seconds)
            val fake = FakeAutoTierEnv(clock, settings, listOf(TierGroup("m", listOf("a", "b"))), "a")
            fake.probeHandler = { _, _, _ -> TierSample(-1L, ProbeOutcome.ERROR) }
            val failures = mutableListOf<Long>()
            val env = object : AutoTierEnv by fake {
                override fun snapshot(): TierSnapshot? {
                    if (clock.now >= 60 && failures.size < 10) error("snapshot unavailable")
                    return fake.snapshot()
                }

                override fun failed(guid: String?, e: Exception) {
                    failures.add(clock.now)
                }
            }
            val engine = AutoTierEngine(env, TierJournal(), clock::now, clock::now, clock::sleep)
            val job = launch { engine.run(this, fake.signals) }
            try {
                clock.advanceUntil(4_000L * seconds)
                assertEquals((1..4).map { it * 1_000L * seconds }, failures)
            } finally {
                job.cancelAndJoin()
            }
        }
    }
}
