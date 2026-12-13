package com.v2ray.ang.service

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class TierRankingTest {
    private val group = listOf("a", "b", "c", "d", "e")

    @Test
    fun slowOrTimedOutSingleNodeCanUseBackupOnlyAfterConfirmation() = runBlocking {
        for (latency in listOf(3000L, -1L)) {
            val ranks = TierRanking()
            suspend fun tick(now: Long, ms: Long) =
                ranks.choose("a", listOf("a"), now, ms, listOf(TierGroup("backup", listOf("b")))) { _, _ -> 100 }
            assertNull(tick(0, latency))
            assertEquals("b", tick(10000, latency))
            assertNull(tick(100000, 700))
            assertFalse(ranks.needsConfirmation)
        }
    }

    @Test
    fun fastestMustWinTwiceAndPassDownload() = runBlocking {
        val ranks = TierRanking()
        val sampled = mutableListOf<String>()
        suspend fun measure(id: String, download: Boolean): Long {
            sampled.add(id)
            if (download) return 300
            return if (id == "c") 100 else 400
        }
        assertNull(ranks.choose("a", group, 0, 3000, probe = ::measure))
        assertTrue(ranks.needsConfirmation)
        assertEquals("c", ranks.choose("a", group, 10000, 2000, probe = ::measure))
        assertEquals(listOf("b", "c", "d", "c", "c"), sampled)
    }

    @Test
    fun noSwitchOnNoiseOrFailedDownload() = runBlocking {
        val ranks = TierRanking()
        assertNull(ranks.choose("a", group, 0, 150) { _, _ -> 100 })
        assertNull(ranks.choose("a", group, 90000, 900) { _, _ -> 750 })
        assertFalse(ranks.needsConfirmation)
        assertNull(ranks.choose("a", group, 180000, 900) { _, _ -> 100 })
        assertNull(ranks.choose("a", group, 190000, 900) { _, download -> if (download) -1 else 100 })
        assertFalse(ranks.needsConfirmation)
    }

    @Test
    fun oneSubscriptionCanFailOverWithoutASecondTier() = runBlocking {
        val policy = AutoTierPolicy()
        val single = listOf(TierGroup("home", listOf("a", "b")))
        assertNull(policy.evaluate("a", single, 0) { _, _ -> false })
        assertEquals("b", policy.evaluate("a", single, 5000) { id, _ -> id == "b" })
    }

    @Test
    fun rotatesAndDoesNotContinuouslyProbeHealthyConnections() = runBlocking {
        val ranks = TierRanking()
        val ids = mutableListOf<String>()
        suspend fun tick(now: Long) = ranks.choose("a", group, now, 300) { id, _ -> ids.add(id); 400 }
        tick(0)
        tick(30000)
        assertEquals(3, ids.size)
        tick(90000)
        assertEquals("e", ids[3])
    }
}
