package com.v2ray.ang.service

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.AutoTierSettings
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoTierPolicyTest {
    private val tiers = listOf(TierGroup("home", listOf("a")), TierGroup("backup", listOf("b")))
    private val policy = AutoTierPolicy()

    @Test
    fun `only opted in groups can trigger a probe`() = runBlocking {
        assertNull(policy.evaluate("a", tiers.take(1), 0) { _, _ -> error("disabled") })
        assertNull(policy.evaluate("outside", tiers, 0) { _, _ -> error("manual selection") })
    }

    @Test
    fun `empty and truncated downloads fail even if the server responds immediately`() {
        assertFalse(AutoTierPolicy.fullSample(ByteArray(0).inputStream()))
        assertFalse(AutoTierPolicy.fullSample(ByteArray(16384).inputStream()))
        assertFalse(AutoTierPolicy.fullSample(ByteArray(65535).inputStream()))
        val input = ByteArray(70000).inputStream()
        assertTrue(AutoTierPolicy.fullSample(input))
        assertEquals(70000 - 65536, input.available())
    }

    @Test
    fun `a local sample reports progress and ignores the remaining body length`() {
        for (length in listOf(0, 65_535, 65_536, 66_000, 255_084)) {
            val input = ByteArray(length).inputStream()
            var reads = 0
            assertEquals(length >= 65_536, AutoTierPolicy.fullSample(input) { reads++ })
            assertEquals(if (length == 0) 0 else 8, reads)
            assertEquals((length - 65_536).coerceAtLeast(0), input.available())
        }
    }

    @Test
    fun `download must finish within budget`() {
        assertTrue(AutoTierPolicy.downloadPassed(4000))
        assertFalse(AutoTierPolicy.downloadPassed(4001))
        assertFalse(AutoTierPolicy.downloadPassed(-1))
    }

    @Test
    fun `one bad result does not switch and success resets failures`() = runBlocking {
        assertNull(policy.evaluate("a", tiers, 0) { _, _ -> false })
        assertEquals(5000L, policy.interval)
        assertNull(policy.evaluate("a", tiers, 5000) { _, bulk -> bulk })
        assertEquals(15000L, policy.interval)
        assertNull(policy.evaluate("a", tiers, 35000) { _, _ -> false })
    }

    @Test
    fun `successful ping cannot conceal a stalled download`() = runBlocking {
        val probe: suspend (String, Boolean) -> Boolean = { guid, bulk -> !bulk || guid == "b" }
        assertNull(policy.evaluate("a", tiers, 0, probe))
        assertEquals("b", policy.evaluate("a", tiers, 5000, probe))
    }

    @Test
    fun `total outage keeps selection until a candidate passes`() = runBlocking {
        repeat(4) { assertNull(policy.evaluate("a", tiers, it * 30000L) { _, _ -> false }) }
        assertEquals("b", policy.evaluate("a", tiers, 120000L) { guid, bulk -> guid == "b" && bulk })
    }

    @Test
    fun `rank wins over lower tier and empty subscriptions are skipped`() = runBlocking {
        val groups = listOf(TierGroup("empty", emptyList()), TierGroup("home", listOf("a", "c")), tiers.last())
        repeat(2) { i ->
            val choice = policy.evaluate("a", groups, i * 5000L) { guid, _ -> guid != "a" }
            assertEquals(if (i == 0) null else "c", choice)
        }
    }

    @Test
    fun `recovery needs two spaced confirmations for the same profile`() = runBlocking {
        val policy = AutoTierPolicy(AutoTierSettings(recoverySeconds = 90))
        val preferred = mutableListOf<Long>()
        for (now in listOf(0L, 30000L, 90000L, 99999L, 100000L)) {
            val result = policy.evaluate("b", tiers, now) { guid, bulk ->
                if (guid == "a") {
                    assertTrue(bulk)
                    preferred.add(now)
                }
                true
            }
            assertEquals(if (now == 100000L) "a" else null, result)
        }
        assertEquals(listOf(90000L, 100000L), preferred)
    }

    @Test
    fun `failed recovery is not sticky`() = runBlocking {
        for (now in listOf(0L, 90000L, 100000L, 190000L)) {
            assertNull(policy.evaluate("b", tiers, now) { guid, _ -> guid == "b" || now != 100000L })
        }
    }

    @Test
    fun `immediate recovery checks on first cycle and confirms after short pause`() = runBlocking {
        val fast = AutoTierPolicy(AutoTierSettings(recoverySeconds = 90))
        fast.armImmediateRecovery()
        val probed = mutableListOf<Long>()
        assertNull(fast.evaluate("b", tiers, 0L) { guid, _ ->
            if (guid == "a") probed.add(0L)
            true
        })
        assertTrue(fast.confirming)
        assertEquals(10000L, fast.sleepInterval(0L))
        assertNull(fast.evaluate("b", tiers, 9999L) { guid, _ ->
            if (guid == "a") probed.add(9999L)
            true
        })
        assertEquals("a", fast.evaluate("b", tiers, 10000L) { guid, _ ->
            if (guid == "a") probed.add(10000L)
            true
        })
        assertEquals(listOf(0L, 10000L), probed)
    }

    @Test
    fun `candidate budget rotates past unresponsive groups and nodes`() = runBlocking {
        val groups = tiers + (1..4).map { TierGroup("g$it", listOf("x$it", "y$it")) }
        val tried = mutableSetOf<String>()
        repeat(5) {
            var count = 0
            policy.evaluate("a", groups, it * 30000L) { guid, _ ->
                if (guid != "a") {
                    count++
                    tried.add(guid)
                }
                false
            }
            assertTrue(count <= 3)
        }
        assertTrue("y4" in tried)
    }

    @Test
    fun `steady tunnel only performs periodic downloads`() = runBlocking {
        val downloads = mutableListOf<Long>()
        for (now in listOf(0L, 30000L, 60000L, 299999L, 300000L)) {
            policy.evaluate("a", tiers, now) { guid, bulk ->
                assertEquals("a", guid)
                if (bulk) downloads.add(now)
                true
            }
        }
        assertEquals(listOf(0L, 300000L), downloads)
    }

    @Test
    fun `both tiers start together and slower preferred success wins`() = runBlocking {
        val groups = listOf(TierGroup("home", listOf("a", "c")), tiers.last())
        val backupStarted = CompletableDeferred<Unit>()
        val events = mutableListOf<Boolean>()
        val policy = AutoTierPolicy { events.add(it) }
        policy.evaluate("a", groups, 0) { _, _ -> false }
        val winner = withTimeout(3_000) {
            policy.evaluate("a", groups, 5000) { guid, _ ->
                when (guid) {
                    "c" -> backupStarted.await()
                    "b" -> backupStarted.complete(Unit)
                }
                guid != "a"
            }
        }
        assertEquals("c", winner)
        assertEquals(listOf(true, false), events)
    }

    @Test
    fun `cancelling the search clears its status and cannot publish a stale winner`() = runBlocking {
        val events = mutableListOf<Boolean>()
        val policy = AutoTierPolicy { events.add(it) }
        val started = CompletableDeferred<Unit>()
        policy.evaluate("a", tiers, 0) { _, _ -> false }
        var published = false
        val search = launch {
            policy.evaluate("a", tiers, 5000) { guid, _ ->
                if (guid == "a") return@evaluate false
                started.complete(Unit)
                awaitCancellation()
            }
            published = true
        }
        withTimeout(3_000) { started.await() }
        search.cancelAndJoin()
        assertFalse(published)
        assertEquals(listOf(true, false), events)
    }

    @Test
    fun `configured intervals and speed threshold apply including after a missed batch`() = runBlocking {
        val settings = AutoTierSettings(
            intervalSeconds = 12, retrySeconds = 2, recoverySeconds = 15,
            downloadSeconds = 20, minKibPerSecond = 32
        )
        val policy = AutoTierPolicy(settings)
        assertTrue(AutoTierPolicy.downloadPassed(2000, settings.minKibPerSecond))
        assertFalse(AutoTierPolicy.downloadPassed(2001, settings.minKibPerSecond))
        repeat(2) { policy.evaluate("a", tiers, it * 2000L) { _, _ -> false } }
        assertEquals(2000L, policy.interval)
        val downloads = mutableListOf<Long>()
        for (now in listOf(4000L, 16000L, 24000L)) {
            policy.evaluate("a", tiers, now) { _, download ->
                if (download) downloads.add(now)
                true
            }
        }
        assertEquals(12000L, policy.interval)
        assertEquals(listOf(4000L, 24000L), downloads)
        val recovery = AutoTierPolicy(settings) { error("Healthy recovery must remain silent") }
        for (now in listOf(0L, 14999L, 15000L, 24999L, 25000L)) {
            val result = recovery.evaluate("b", tiers, now) { _, _ -> true }
            assertEquals(if (now == 25000L) "a" else null, result)
        }
        val shortRecovery = AutoTierPolicy(AutoTierSettings(recoverySeconds = 5))
        shortRecovery.armImmediateRecovery()
        assertNull(shortRecovery.evaluate("b", tiers, 0L) { _, _ -> true })
        assertEquals(5000L, shortRecovery.sleepInterval(0L))
        assertEquals("a", shortRecovery.evaluate("b", tiers, 5000L) { _, _ -> true })
    }

    @Test
    fun `third backup wins without waiting for two stuck peers in the same tier`() = runBlocking {
        val groups = listOf(tiers.first(), TierGroup("backup", listOf("x", "y", "z")))
        val started = mutableSetOf<String>()
        val waiting = CompletableDeferred<Unit>()
        policy.evaluate("a", groups, 0) { _, _ -> false }
        val winner = withTimeout(3_000) {
            policy.evaluate("a", groups, 5000) { guid, _ ->
                if (guid == "a") return@evaluate false
                if (guid == "z") {
                    waiting.await()
                    true
                } else {
                    started.add(guid)
                    if (started.size == 2) waiting.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        assertEquals("z", winner)
        assertEquals(setOf("x", "y"), started)
    }

    @Test
    fun `spare slot goes to backup subscription and the next batch continues rotation`() = runBlocking {
        val groups = listOf(
            TierGroup("home", listOf("a", "c", "d", "e", "f")),
            TierGroup("backup", listOf("x", "y", "z", "w"))
        )
        policy.evaluate("a", groups, 0) { _, _ -> false }
        for ((i, expected) in listOf(setOf("c", "x", "y"), setOf("d", "z", "w")).withIndex()) {
            val attempted = mutableListOf<String>()
            policy.evaluate("a", groups, 5000L * (i + 1)) { guid, _ ->
                if (guid != "a") attempted.add(guid)
                false
            }
            assertEquals(3, attempted.size)
            assertEquals(expected, attempted.toSet())
        }
    }

    @Test
    fun `blocked native calls retain slots but waiting does not consume a fresh probe timeout`() = runBlocking {
        val workers = CoroutineScope(coroutineContext + Dispatchers.IO)
        val barrier = CountDownLatch(1)
        val full = CompletableDeferred<Unit>()
        val running = AtomicInteger()
        val tasks = List(3) {
            async {
                AutoTierNativeProbes.measure(workers, 500) {
                    if (running.incrementAndGet() == 3) full.complete(Unit)
                    check(barrier.await(10, TimeUnit.SECONDS))
                    100L
                }
            }
        }
        val fresh = try {
            withTimeout(3_000) { full.await() }
            tasks.forEach { assertEquals(-1L, it.await()) }
            val cancelled = launch {
                AutoTierNativeProbes.measure(workers, 100) { error("Cancelled probe started") }
            }
            val next = async { AutoTierNativeProbes.measure(workers, 100) { 42L } }
            delay(250)
            assertFalse(next.isCompleted)
            cancelled.cancelAndJoin()
            next
        } finally {
            barrier.countDown()
        }
        assertEquals(42L, withTimeout(3_000) { fresh.await() })
    }

    @Test
    fun `eligibility checks exclude complex types, browser dialers, and chained groups`() {
        val regular = ProfileItem(configType = EConfigType.VLESS, server = "edge.example")
        assertTrue(AutoTierPolicy.isEligibleProfile(regular))
        assertFalse(AutoTierPolicy.isEligibleProfile(regular.copy(configType = EConfigType.CUSTOM)))
        assertFalse(AutoTierPolicy.isEligibleProfile(regular.copy(configType = EConfigType.POLICYGROUP)))
        assertFalse(AutoTierPolicy.isEligibleProfile(regular.copy(configType = EConfigType.PROXYCHAIN)))
        for (mode in BrowserDialerMode.entries) {
            assertFalse(AutoTierPolicy.isEligibleProfile(regular.copy(browserDialerMode = mode.value)))
        }

        assertTrue(AutoTierPolicy.isEligibleGroup(null, null))
        assertTrue(AutoTierPolicy.isEligibleGroup("", "   "))
        assertFalse(AutoTierPolicy.isEligibleGroup("proxy-in", null))
        assertFalse(AutoTierPolicy.isEligibleGroup(null, "proxy-out"))
    }
}
