package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierDiscoveryCoverage
import com.v2ray.ang.dto.TierWaitReason
import com.v2ray.ang.dto.entities.ProfileItem

internal enum class ProbeMethod {
    CHECK,
    DOWNLOAD_NATIVE,
    DOWNLOAD_LOCAL_PROXY
}

internal data class ProbeCondition(
    val url: String,
    val timeoutSeconds: Int,
    val minKibPerSecond: Int = 0
)

internal data class CachedProbe(
    val network: Any,
    val profile: ProfileItem,
    val method: ProbeMethod,
    val condition: ProbeCondition,
    val elapsedMs: Long,
    val outcome: ProbeOutcome,
    val measuredAt: Long
)

internal class DiscoveryWindow(
    private val eligible: Int,
    private val measurements: Long,
    private val successes: List<LongRange>,
    private val failures: List<LongRange>
) {
    fun at(now: Long) = TierDiscoveryCoverage(
        eligible, successes.size + failures.size, measurements,
        successes.count { now in it }, failures.count { now in it }
    )
}

/**
 * Bounded daemon-side in-memory cache of probe measurements using monotonic timestamps.
 * Cache entries only guide candidate selection; every switch still requires fresh probes.
 */
internal class TierProbeCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val checkOkTtlMs: Long = CHECK_OK_TTL_MS,
    private val downloadOkTtlMs: Long = DOWNLOAD_OK_TTL_MS,
    private val failureTtlMs: Long = FAILURE_TTL_MS
) {
    companion object {
        const val MAX_ENTRIES = 512
        /** Successful short CHECK latency stays usable for 10 min before background refresh. */
        const val CHECK_OK_TTL_MS = 10 * 60_000L
        /** Successful 64 KiB download stays fresh for 5 min (matches default download interval). */
        const val DOWNLOAD_OK_TTL_MS = 5 * 60_000L
        /** Failed nodes are skipped briefly and retried after 3 min so recovered servers return. */
        const val FAILURE_TTL_MS = 3 * 60_000L
    }

    private class Slot(
        var check: CachedProbe? = null,
        var download: CachedProbe? = null,
        var failure: CachedProbe? = null,
        var discovery: CachedProbe? = null,
        var measurements: Long = 0
    )

    private val slots = LinkedHashMap<String, Slot>(64, 0.75f, true)

    val size: Int
        @Synchronized get() = slots.size

    @Synchronized
    fun clear() {
        slots.clear()
    }

    @Synchronized
    fun onNetworkChanged(network: Any) {
        val it = slots.entries.iterator()
        while (it.hasNext()) {
            val slot = it.next().value
            if (slot.check?.network != network) slot.check = null
            if (slot.download?.network != network) slot.download = null
            if (slot.failure?.network != network) slot.failure = null
            if (slot.discovery?.network != network) slot.discovery = null
            if (slot.check == null && slot.download == null && slot.failure == null) {
                it.remove()
            }
        }
    }

    @Synchronized
    fun record(
        guid: String,
        network: Any,
        profile: ProfileItem,
        method: ProbeMethod,
        condition: ProbeCondition,
        elapsedMs: Long,
        outcome: ProbeOutcome,
        now: Long,
        background: Boolean = false
    ) {
        val entry = CachedProbe(network, profile, method, condition, elapsedMs, outcome, now)
        val slot = slots.getOrPut(guid) { Slot() }
        val last = slot.discovery
        if (last != null && (last.network != network || last.profile != profile ||
                method == ProbeMethod.CHECK && last.condition != condition)
        ) {
            slot.discovery = null
        }
        if (background && method == ProbeMethod.CHECK) {
            slot.measurements = if (slot.discovery == null) 1L else slot.measurements + 1
            slot.discovery = entry
        }
        if (outcome == ProbeOutcome.OK && elapsedMs >= 0L) {
            when (method) {
                ProbeMethod.CHECK -> slot.check = entry
                ProbeMethod.DOWNLOAD_NATIVE, ProbeMethod.DOWNLOAD_LOCAL_PROXY -> slot.download = entry
            }
            slot.failure = null
        } else {
            // Immediately drop any previous success on error so broken nodes lose rank right away.
            slot.check = null
            slot.download = null
            slot.failure = entry
        }
        trimToBound()
    }

    @Synchronized
    fun discoveredProfiles(): Map<String, ProfileItem> = buildMap {
        for ((guid, slot) in slots) slot.discovery?.let { put(guid, it.profile) }
    }

    @Synchronized
    fun discoveryWindow(
        candidates: Map<String, ProfileItem?>,
        network: Any,
        condition: ProbeCondition
    ): DiscoveryWindow {
        val successes = mutableListOf<LongRange>()
        val failures = mutableListOf<LongRange>()
        var measurements = 0L
        for ((guid, slot) in slots) {
            val probe = slot.discovery ?: continue
            if (probe.network != network || probe.condition != condition || candidates[guid] != probe.profile) continue
            measurements += slot.measurements
            if (probe.outcome == ProbeOutcome.OK && probe.elapsedMs >= 0L) {
                successes.add(probe.measuredAt..(probe.measuredAt + checkOkTtlMs))
            } else {
                failures.add(probe.measuredAt..(probe.measuredAt + failureTtlMs))
            }
        }
        return DiscoveryWindow(candidates.size, measurements, successes, failures)
    }

    @Synchronized
    fun freshCheck(
        guid: String,
        network: Any,
        profile: ProfileItem,
        condition: ProbeCondition,
        now: Long
    ): CachedProbe? {
        val slot = slots[guid] ?: return null
        val failure = slot.failure
        if (failure != null && failure.network == network && failure.profile == profile) {
            if (isWithinTtl(failure.measuredAt, now, failureTtlMs)) return null
            slot.failure = null
        }
        val check = slot.check ?: return null
        if (check.network != network ||
            check.profile != profile ||
            check.method != ProbeMethod.CHECK ||
            check.condition != condition ||
            check.outcome != ProbeOutcome.OK ||
            check.elapsedMs < 0L ||
            !isWithinTtl(check.measuredAt, now, checkOkTtlMs)
        ) {
            return null
        }
        return check
    }

    @Synchronized
    fun freshDownload(
        guid: String,
        network: Any,
        profile: ProfileItem,
        method: ProbeMethod,
        condition: ProbeCondition,
        now: Long
    ): CachedProbe? {
        val slot = slots[guid] ?: return null
        val failure = slot.failure
        if (failure != null && failure.network == network && failure.profile == profile) {
            if (isWithinTtl(failure.measuredAt, now, failureTtlMs)) return null
            slot.failure = null
        }
        val dl = slot.download ?: return null
        if (dl.network != network ||
            dl.profile != profile ||
            dl.method != method ||
            dl.condition != condition ||
            dl.outcome != ProbeOutcome.OK ||
            dl.elapsedMs < 0L ||
            !isWithinTtl(dl.measuredAt, now, downloadOkTtlMs)
        ) {
            return null
        }
        return dl
    }

    @Synchronized
    fun isKnownFailed(guid: String, network: Any, profile: ProfileItem, now: Long): Boolean {
        val slot = slots[guid] ?: return false
        val failure = slot.failure ?: return false
        if (failure.network != network || failure.profile != profile) return false
        return isWithinTtl(failure.measuredAt, now, failureTtlMs)
    }

    @Synchronized
    fun isUnseenForCheck(
        guid: String,
        network: Any,
        profile: ProfileItem,
        condition: ProbeCondition
    ): Boolean {
        val slot = slots[guid] ?: return true
        val check = slot.check
        if (check != null && check.network == network && check.profile == profile && check.condition == condition) {
            return false
        }
        val failure = slot.failure
        if (failure != null && failure.network == network && failure.profile == profile) {
            return false
        }
        return true
    }

    @Synchronized
    fun needsCheck(
        guid: String,
        network: Any,
        profile: ProfileItem,
        condition: ProbeCondition,
        now: Long
    ): Boolean {
        if (freshCheck(guid, network, profile, condition, now) != null) return false
        if (isKnownFailed(guid, network, profile, now)) return false
        return true
    }

    @Synchronized
    fun nextExpiryAt(
        candidates: List<String>,
        network: Any,
        profileOf: (String) -> ProfileItem?,
        condition: ProbeCondition,
        now: Long
    ): Long? {
        var earliest: Long? = null
        for (guid in candidates) {
            val profile = profileOf(guid) ?: continue
            val slot = slots[guid]
            if (slot == null) return now
            val check = freshCheck(guid, network, profile, condition, now)
            if (check != null) {
                val expires = check.measuredAt + checkOkTtlMs + 1L
                if (earliest == null || expires < earliest) earliest = expires
                continue
            }
            val failure = slot.failure
            if (failure != null && failure.network == network && failure.profile == profile &&
                isWithinTtl(failure.measuredAt, now, failureTtlMs)
            ) {
                val expires = failure.measuredAt + failureTtlMs + 1L
                if (earliest == null || expires < earliest) earliest = expires
                continue
            }
            return now
        }
        return earliest
    }

    @Synchronized
    fun preferredCandidates(
        candidates: List<String>,
        network: Any,
        profileOf: (String) -> ProfileItem?,
        condition: ProbeCondition,
        now: Long,
        maxCheckMs: Long = Long.MAX_VALUE
    ): List<String> {
        val scored = ArrayList<Triple<String, Long, Int>>()
        for ((index, guid) in candidates.withIndex()) {
            val profile = profileOf(guid) ?: continue
            val hit = freshCheck(guid, network, profile, condition, now) ?: continue
            if (hit.elapsedMs <= maxCheckMs) {
                scored.add(Triple(guid, hit.elapsedMs, index))
            }
        }
        scored.sortWith(compareBy<Triple<String, Long, Int>> { it.second }.thenBy { it.third })
        return scored.map { it.first }
    }

    private fun isWithinTtl(measuredAt: Long, now: Long, ttlMs: Long): Boolean {
        val age = now - measuredAt
        return age in 0L..ttlMs
    }

    private fun trimToBound() {
        while (slots.size > maxEntries) {
            val eldest = slots.entries.iterator().next().key
            slots.remove(eldest)
        }
    }
}

internal data class DiscoveryBatch(
    val guids: List<String>,
    val initialPass: Boolean
)

internal data class DiscoveryWake(val at: Long, val reason: TierWaitReason)

/**
 * Schedules lightweight CHECK-only background probes with bounded bursts, steady-state rate limits,
 * and round-robin cursors so tail profiles in large subscriptions are never starved.
 */
internal class TierDiscoveryScheduler(
    private val cache: TierProbeCache,
    private val batchSize: Int = AutoTierPolicy.MAX_CANDIDATES,
    private val initialBatchPauseMs: Long = INITIAL_BATCH_PAUSE_MS,
    private val initialPassMaxProbes: Int = INITIAL_PASS_MAX_PROBES,
    private val steadyBatchIntervalMs: Long = STEADY_BATCH_INTERVAL_MS,
    private val steadyMaxProbesPerHour: Int = STEADY_MAX_PROBES_PER_HOUR
) {
    companion object {
        const val INITIAL_BATCH_PAUSE_MS = 1_000L
        const val INITIAL_PASS_MAX_PROBES = 120
        const val STEADY_BATCH_INTERVAL_MS = 90_000L
        const val STEADY_MAX_PROBES_PER_HOUR = 120
        const val HOUR_MS = 3_600_000L
    }

    private var networkKey: Any? = null
    private var initialCursor = 0
    private var steadyCursor = 0
    private var initialProbesDispatched = 0
    private var nextInitialBatchAt = Long.MIN_VALUE
    private var nextSteadyBatchAt = Long.MIN_VALUE
    private val steadyWindow = ArrayDeque<Long>()

    fun onNetworkChanged(network: Any) {
        if (networkKey == network) return
        networkKey = network
        initialCursor = 0
        steadyCursor = 0
        initialProbesDispatched = 0
        nextInitialBatchAt = Long.MIN_VALUE
        nextSteadyBatchAt = Long.MIN_VALUE
        steadyWindow.clear()
    }

    fun nextBatch(
        candidates: List<String>,
        network: Any,
        profileOf: (String) -> ProfileItem?,
        condition: ProbeCondition,
        now: Long,
        availableSlots: Int
    ): DiscoveryBatch? {
        if (networkKey != network) onNetworkChanged(network)
        val cap = minOf(batchSize, availableSlots)
        if (cap <= 0 || candidates.isEmpty()) return null

        // Phase 1: Fast initial pass over unseen profiles with short pauses and hard burst cap.
        val initialRemaining = initialPassMaxProbes - initialProbesDispatched
        if (initialRemaining > 0) {
            val unseen = pickFromRing(candidates, minOf(cap, initialRemaining), initialCursor) { guid ->
                val profile = profileOf(guid) ?: return@pickFromRing false
                cache.isUnseenForCheck(guid, network, profile, condition)
            }
            if (unseen.first.isNotEmpty()) {
                if (nextInitialBatchAt != Long.MIN_VALUE && now < nextInitialBatchAt) return null
                initialCursor = unseen.second
                return DiscoveryBatch(unseen.first, initialPass = true)
            }
        }

        // Phase 2: Steady-state refresh for expired OK entries and periodic retry of failed nodes.
        pruneSteadyWindow(now)
        val hourlyRemaining = steadyMaxProbesPerHour - steadyWindow.size
        if (hourlyRemaining <= 0) return null
        if (nextSteadyBatchAt != Long.MIN_VALUE && now < nextSteadyBatchAt) return null

        val due = pickFromRing(candidates, minOf(cap, hourlyRemaining), steadyCursor) { guid ->
            val profile = profileOf(guid) ?: return@pickFromRing false
            cache.needsCheck(guid, network, profile, condition, now)
        }
        if (due.first.isEmpty()) return null
        steadyCursor = due.second
        return DiscoveryBatch(due.first, initialPass = false)
    }

    fun recordBatchCompleted(batch: DiscoveryBatch, now: Long) {
        if (batch.guids.isEmpty()) return
        if (batch.initialPass) {
            initialProbesDispatched += batch.guids.size
            nextInitialBatchAt = now + initialBatchPauseMs
        } else {
            repeat(batch.guids.size) { steadyWindow.addLast(now) }
            nextSteadyBatchAt = now + steadyBatchIntervalMs
        }
    }

    fun nextWake(
        candidates: List<String>,
        network: Any,
        profileOf: (String) -> ProfileItem?,
        condition: ProbeCondition,
        now: Long
    ): DiscoveryWake? {
        if (candidates.isEmpty()) return null
        if (networkKey != network) onNetworkChanged(network)

        val initialRemaining = initialPassMaxProbes - initialProbesDispatched
        if (initialRemaining > 0) {
            val hasUnseen = candidates.any { guid ->
                val profile = profileOf(guid) ?: return@any false
                cache.isUnseenForCheck(guid, network, profile, condition)
            }
            if (hasUnseen) {
                return if (nextInitialBatchAt > now) DiscoveryWake(nextInitialBatchAt, TierWaitReason.INITIAL_PAUSE)
                else DiscoveryWake(now, TierWaitReason.DUE)
            }
        }

        pruneSteadyWindow(now)
        val earliestExpiry = cache.nextExpiryAt(candidates, network, profileOf, condition, now) ?: return null
        var wake = maxOf(now, earliestExpiry)
        var reason = if (earliestExpiry > now) TierWaitReason.CACHE_EXPIRY else TierWaitReason.DUE
        if (nextSteadyBatchAt != Long.MIN_VALUE && nextSteadyBatchAt > wake) {
            wake = nextSteadyBatchAt
            reason = TierWaitReason.BATCH_INTERVAL
        }
        if (steadyWindow.size >= steadyMaxProbesPerHour && steadyWindow.isNotEmpty()) {
            val slotFreesAt = steadyWindow.first() + HOUR_MS + 1L
            if (slotFreesAt > wake) {
                wake = slotFreesAt
                reason = TierWaitReason.HOURLY_LIMIT
            }
        }
        return DiscoveryWake(wake, reason)
    }

    private fun pruneSteadyWindow(now: Long) {
        while (steadyWindow.isNotEmpty() && now - steadyWindow.first() >= HOUR_MS) {
            steadyWindow.removeFirst()
        }
    }

    private fun pickFromRing(
        candidates: List<String>,
        limit: Int,
        startCursor: Int,
        predicate: (String) -> Boolean
    ): Pair<List<String>, Int> {
        val n = candidates.size
        if (n == 0 || limit <= 0) return emptyList<String>() to 0
        val start = ((startCursor % n) + n) % n
        val selected = ArrayList<String>(limit)
        var nextCursor = start
        for (step in 0 until n) {
            val idx = (start + step) % n
            val guid = candidates[idx]
            if (predicate(guid)) {
                selected.add(guid)
                nextCursor = (idx + 1) % n
                if (selected.size >= limit) break
            }
        }
        return selected to nextCursor
    }
}
