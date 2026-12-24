package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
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
    fun `one backup slot alternates while two local slots keep rotating independently`() = runBlocking {
        val ranks = TierRanking()
        val backup = TierGroup("backup", (1..196).map { "r$it" })
        val local = mutableSetOf<String>()
        val reserves = mutableSetOf<String>()
        val rounds = 2 * (backup.profiles.size - 1)
        repeat(rounds) { round ->
            val batch = mutableListOf<String>()
            ranks.chooseDecision(
                "a", group, round * TierRanking.ROUND_INTERVAL_MS, 2_500L, listOf(backup),
                preferredLocal = { listOf("removed", "b", "b", "c", "d") },
                preferredBackup = {
                    // A change of leaders must not skip the next untested GUID on a rotation turn.
                    if (round == 1) listOf("r2", "r1") else listOf("removed", "r1", "r2", "r3")
                }
            ) { id, download ->
                assertFalse(download)
                batch.add(id)
                if (id == "r196") 80L else 1_600L
            }
            assertEquals(3, batch.distinct().size)
            assertEquals(3, batch.size)
            assertEquals("b", batch.first())
            assertEquals(if (round % 2 == 0) "r1" else "r${round / 2 + 2}", batch.last())
            local.addAll(batch.take(2))
            reserves.add(batch.last())
        }
        assertEquals(group.drop(1).toSet(), local)
        assertEquals(backup.profiles.toSet(), reserves)
        assertEquals("r196", ranks.pending)
        val confirmation = mutableListOf<Pair<String, Boolean>>()
        val confirmAt = (rounds - 1) * TierRanking.ROUND_INTERVAL_MS + TierRanking.CONFIRM_DELAY_MS
        val target = ranks.choose("a", group, confirmAt, 2_500L, listOf(backup)) { id, download ->
            confirmation.add(id to download)
            if (download) 300L else 80L
        }
        assertEquals("r196", target)
        assertEquals(listOf("r196" to false, "r196" to true), confirmation)
    }

    @Test
    fun `rotating peer can fail then recover despite fresh leaders and stale cache keys`() = runBlocking {
        val ranks = TierRanking()
        val cache = TierProbeCache()
        val profiles = group.associateWith { ProfileItem(configType = EConfigType.VLESS, server = "$it.example") }
        val condition = ProbeCondition("https://check.example", 5)
        fun record(id: String, ms: Long, now: Long) {
            val outcome = if (ms < 0L) ProbeOutcome.ERROR else ProbeOutcome.OK
            cache.record(id, "wifi", profiles.getValue(id), ProbeMethod.CHECK, condition, ms, outcome, now)
        }
        fun preferred(now: Long) = cache.preferredCandidates(group.drop(1), "wifi", profiles::get, condition, now)
        suspend fun round(now: Long, failed: String? = null): List<String> {
            val batch = mutableListOf<String>()
            ranks.chooseDecision("a", group, now, 200L, preferredLocal = { preferred(now) }) { id, download ->
                assertFalse(download)
                batch.add(id)
                val ms = if (id == failed) -1L else if (id == "e") 120L else 160L
                record(id, ms, now)
                ms
            }
            return batch
        }
        assertEquals(listOf("b", "c", "d"), round(0L))
        assertEquals(listOf("b", "c", "e"), round(90_000L, failed = "e"))
        assertTrue(cache.isKnownFailed("e", "wifi", profiles.getValue("e"), 90_000L))
        assertEquals(listOf("b", "c", "d"), round(180_000L))
        assertEquals(listOf("b", "c", "e"), round(270_001L))
        assertEquals("e", preferred(270_001L).first())

        val changed = profiles.getValue("e").copy(server = "replacement.example")
        assertTrue(cache.preferredCandidates(listOf("e"), "wifi", { changed }, condition, 270_001L).isEmpty())
        val expiredAt = 270_002L + TierProbeCache.CHECK_OK_TTL_MS
        assertTrue(preferred(expiredAt).isEmpty())
        record("e", 120L, expiredAt)
        assertEquals(listOf("e"), preferred(expiredAt))
        cache.onNetworkChanged("cellular")
        assertTrue(preferred(expiredAt).isEmpty())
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
