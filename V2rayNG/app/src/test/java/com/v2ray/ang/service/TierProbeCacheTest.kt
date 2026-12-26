package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierDiscoveryCoverage
import com.v2ray.ang.dto.TierWaitReason
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TierProbeCacheTest {
    private val checkCond = ProbeCondition("https://www.gstatic.com/generate_204", timeoutSeconds = 5)
    private val dlCond = ProbeCondition("https://speed.cloudflare.com/__down?bytes=65536", timeoutSeconds = 5, minKibPerSecond = 16)
    private fun profile(id: String, host: String = "$id.example") =
        ProfileItem(configType = EConfigType.VLESS, subscriptionId = "g1", server = host)

    @Test
    fun `ttl excludes expired check and download entries and rechecks failed nodes after failure ttl`() {
        val cache = TierProbeCache()
        val p1 = profile("p1")
        val p2 = profile("p2")

        cache.record("p1", "wifi1", p1, ProbeMethod.CHECK, checkCond, 120L, ProbeOutcome.OK, now = 1_000L)
        cache.record("p1", "wifi1", p1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, 400L, ProbeOutcome.OK, now = 1_000L)
        cache.record("p2", "wifi1", p2, ProbeMethod.CHECK, checkCond, -1L, ProbeOutcome.TIMEOUT, now = 1_000L)

        // Fresh before TTL
        assertNotNull(cache.freshCheck("p1", "wifi1", p1, checkCond, now = 1_000L + TierProbeCache.CHECK_OK_TTL_MS))
        assertNotNull(cache.freshDownload("p1", "wifi1", p1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, now = 1_000L + TierProbeCache.DOWNLOAD_OK_TTL_MS))
        assertTrue(cache.isKnownFailed("p2", "wifi1", p2, now = 1_000L + TierProbeCache.FAILURE_TTL_MS))
        assertFalse(cache.needsCheck("p2", "wifi1", p2, checkCond, now = 1_000L + TierProbeCache.FAILURE_TTL_MS))

        // Expired after TTL
        assertNull(cache.freshDownload("p1", "wifi1", p1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, now = 1_000L + TierProbeCache.DOWNLOAD_OK_TTL_MS + 1L))
        assertNull(cache.freshCheck("p1", "wifi1", p1, checkCond, now = 1_000L + TierProbeCache.CHECK_OK_TTL_MS + 1L))
        assertTrue(cache.needsCheck("p1", "wifi1", p1, checkCond, now = 1_000L + TierProbeCache.CHECK_OK_TTL_MS + 1L))

        // Failed node becomes eligible for periodic recheck after FAILURE_TTL_MS
        assertFalse(cache.isKnownFailed("p2", "wifi1", p2, now = 1_000L + TierProbeCache.FAILURE_TTL_MS + 1L))
        assertTrue(cache.needsCheck("p2", "wifi1", p2, checkCond, now = 1_000L + TierProbeCache.FAILURE_TTL_MS + 1L))
    }

    @Test
    fun `error immediately clears prior ok check and download entries`() {
        val cache = TierProbeCache()
        val p1 = profile("p1")
        cache.record("p1", "wifi1", p1, ProbeMethod.CHECK, checkCond, 90L, ProbeOutcome.OK, now = 1_000L)
        cache.record("p1", "wifi1", p1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, 250L, ProbeOutcome.OK, now = 1_100L)
        assertEquals(listOf("p1"), cache.preferredCandidates(listOf("p1"), "wifi1", { p1 }, checkCond, now = 2_000L))

        // Single failure immediately removes prior success
        cache.record("p1", "wifi1", p1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, -1L, ProbeOutcome.SLOW, now = 3_000L)
        assertNull(cache.freshCheck("p1", "wifi1", p1, checkCond, now = 3_000L))
        assertNull(cache.freshDownload("p1", "wifi1", p1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, now = 3_000L))
        assertTrue(cache.preferredCandidates(listOf("p1"), "wifi1", { p1 }, checkCond, now = 3_000L).isEmpty())
    }

    @Test
    fun `cache respects network, profile version, method, and measurement condition`() {
        val cache = TierProbeCache()
        val p1v1 = profile("p1", "v1.example")
        val p1v2 = profile("p1", "v2.example")

        cache.record("p1", "wifi1", p1v1, ProbeMethod.CHECK, checkCond, 100L, ProbeOutcome.OK, now = 1_000L)
        cache.record("p1", "wifi1", p1v1, ProbeMethod.DOWNLOAD_LOCAL_PROXY, dlCond, 300L, ProbeOutcome.OK, now = 1_000L)

        // Different network
        assertNull(cache.freshCheck("p1", "mobile", p1v1, checkCond, now = 2_000L))
        // Different profile version (same GUID)
        assertNull(cache.freshCheck("p1", "wifi1", p1v2, checkCond, now = 2_000L))
        // Different condition (URL or timeout or min speed)
        assertNull(cache.freshCheck("p1", "wifi1", p1v1, checkCond.copy(url = "https://other.example/204"), now = 2_000L))
        assertNull(cache.freshCheck("p1", "wifi1", p1v1, checkCond.copy(timeoutSeconds = 10), now = 2_000L))
        assertNull(cache.freshDownload("p1", "wifi1", p1v1, ProbeMethod.DOWNLOAD_LOCAL_PROXY, dlCond.copy(minKibPerSecond = 32), now = 2_000L))
        // Different method
        assertNull(cache.freshDownload("p1", "wifi1", p1v1, ProbeMethod.DOWNLOAD_NATIVE, dlCond, now = 2_000L))
        // Exact match still valid
        assertNotNull(cache.freshDownload("p1", "wifi1", p1v1, ProbeMethod.DOWNLOAD_LOCAL_PROXY, dlCond, now = 2_000L))

        // onNetworkChanged evicts stale network entries
        cache.onNetworkChanged("wifi2")
        assertEquals(0, cache.size)
    }

    @Test
    fun `cache is strictly bounded and preferredCandidates does not mutate input order`() {
        val cache = TierProbeCache(maxEntries = 16)
        val profiles = (0 until 30).associate { "p$it" to profile("p$it") }
        for (i in 0 until 30) {
            cache.record("p$i", "wifi1", profiles["p$i"]!!, ProbeMethod.CHECK, checkCond, (300 - i).toLong(), ProbeOutcome.OK, now = i * 10L)
        }
        assertEquals(16, cache.size)

        val original = listOf("p20", "p25", "p29", "p22")
        val copy = original.toList()
        val ranked = cache.preferredCandidates(original, "wifi1", { profiles[it] }, checkCond, now = 500L)
        assertEquals(copy, original, "Input list order must never be mutated")
        assertEquals(listOf("p29", "p25", "p22", "p20"), ranked)
    }

    @Test
    fun `discovery counts only retained background probes and leaves LRU order untouched`() {
        val cache = TierProbeCache(maxEntries = 2)
        val profiles = listOf("a", "b", "c").associateWith { profile(it) }
        fun record(id: String, background: Boolean, outcome: ProbeOutcome = ProbeOutcome.OK) {
            cache.record(id, "wifi", profiles.getValue(id), ProbeMethod.CHECK, checkCond, 20, outcome, 50, background)
        }
        record("a", true)
        record("a", true, ProbeOutcome.TIMEOUT)
        record("b", false)
        fun summary() = cache.discoveryWindow(profiles, "wifi", checkCond).at(100)
        assertEquals(TierDiscoveryCoverage(3, 1, 2, 0, 1), summary())
        assertEquals(0, cache.discoveryWindow(profiles, "other", checkCond).at(100).checked)
        assertEquals(0, cache.discoveryWindow(profiles, "wifi", checkCond.copy(timeoutSeconds = 2)).at(100).checked)
        assertEquals(0, cache.discoveryWindow(mapOf("a" to profile("a", "changed.example")), "wifi", checkCond).at(100).checked)
        record("c", true)
        assertEquals(TierDiscoveryCoverage(3, 1, 1, 1, 0), summary())
        assertNotNull(cache.freshCheck("b", "wifi", profiles.getValue("b"), checkCond, 100))
        cache.onNetworkChanged("mobile")
        assertEquals(TierDiscoveryCoverage(3, 0, 0, 0, 0), summary())
    }

    @Test
    fun `scheduler reports the constraint that determines its wake time`() {
        val cache = TierProbeCache()
        val scheduler = TierDiscoveryScheduler(cache, initialPassMaxProbes = 0, steadyMaxProbesPerHour = 2)
        val item = profile("p")
        fun wake() = scheduler.nextWake(listOf("p"), "wifi", { item }, checkCond, 10)
        assertEquals(DiscoveryWake(10, TierWaitReason.DUE), wake())
        val batch = DiscoveryBatch(listOf("p"), initialPass = false)
        scheduler.recordBatchCompleted(batch, 5)
        assertEquals(DiscoveryWake(90_005, TierWaitReason.BATCH_INTERVAL), wake())
        cache.record("p", "wifi", item, ProbeMethod.CHECK, checkCond, 5, ProbeOutcome.ERROR, 6)
        assertEquals(DiscoveryWake(180_007, TierWaitReason.CACHE_EXPIRY), wake())
        scheduler.recordBatchCompleted(batch, 9)
        assertEquals(DiscoveryWake(3_600_006, TierWaitReason.HOURLY_LIMIT), wake())
    }

    @Test
    fun `discovery scheduler covers 100 profiles without tail starvation and enforces hourly cap`() {
        val cache = TierProbeCache()
        val scheduler = TierDiscoveryScheduler(cache)
        val ids = (0 until 100).map { "p$it" }
        val profiles = ids.associateWith { profile(it) }

        var now = 0L
        var initialCount = 0
        val seen = mutableSetOf<String>()
        while (true) {
            val batch = scheduler.nextBatch(ids, "wifi1", { profiles[it] }, checkCond, now, availableSlots = 3)
            if (batch == null) {
                val next = scheduler.nextWake(ids, "wifi1", { profiles[it] }, checkCond, now)?.at ?: break
                if (next > now + 10_000L) break
                now = next
                continue
            }
            assertTrue(batch.initialPass)
            assertTrue(batch.guids.size <= 3)
            for (id in batch.guids) {
                cache.record(id, "wifi1", profiles[id]!!, ProbeMethod.CHECK, checkCond, 150L, ProbeOutcome.OK, now)
                seen.add(id)
                initialCount++
            }
            now += 200L
            scheduler.recordBatchCompleted(batch, now)
        }

        assertEquals(100, initialCount)
        assertEquals(100, seen.size)
        assertTrue("p99" in seen, "Tail profile must be covered on initial pass")

        // Advance past CHECK TTL and simulate 1 full hour of steady-state refresh
        now += TierProbeCache.CHECK_OK_TTL_MS + 10_000L
        val steadyStart = now
        val steadyEnd = steadyStart + TierDiscoveryScheduler.HOUR_MS
        var steadyProbes = 0
        val refreshed = mutableSetOf<String>()
        while (now < steadyEnd) {
            val batch = scheduler.nextBatch(ids, "wifi1", { profiles[it] }, checkCond, now, availableSlots = 3)
            if (batch != null) {
                assertFalse(batch.initialPass)
                assertTrue(batch.guids.size <= 3)
                for (id in batch.guids) {
                    cache.record(id, "wifi1", profiles[id]!!, ProbeMethod.CHECK, checkCond, 150L, ProbeOutcome.OK, now)
                    refreshed.add(id)
                    steadyProbes++
                }
                now += 200L
                scheduler.recordBatchCompleted(batch, now)
            } else {
                val wake = scheduler.nextWake(ids, "wifi1", { profiles[it] }, checkCond, now)?.at ?: break
                now = maxOf(now + 1_000L, minOf(wake, steadyEnd))
            }
        }
        assertTrue(steadyProbes in 1..TierDiscoveryScheduler.STEADY_MAX_PROBES_PER_HOUR, "Steady probes=$steadyProbes")
        assertTrue("p99" in refreshed, "Tail profile must not starve in steady-state refresh")
    }
}
