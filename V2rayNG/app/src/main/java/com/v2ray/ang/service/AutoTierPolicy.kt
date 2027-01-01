package com.v2ray.ang.service

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.handler.AutoTierSettings
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal data class TierGroup(val id: String, val profiles: List<String>)

internal enum class ProbePurpose {
    ACTIVE,
    FAILOVER,
    RECOVERY_SEARCH,
    RECOVERY_CONFIRM
}

internal data class PolicyOutcome(
    val target: String,
    val recovery: Boolean
)

/** Only the current physical handover can supply a result from two overlapping active probes. */
internal data class HandoverResult(val healthy: Boolean, val target: String? = null)

internal class AutoTierPolicy(
    private val settings: AutoTierSettings = AutoTierSettings(),
    private val onSearching: (Boolean) -> Unit = {}
) {
    companion object {
        const val SAMPLE_BYTES = 64 * 1024
        const val MAX_CANDIDATES = 3
        const val RECOVERY_CONFIRM_DELAY_MS = 10_000L
        const val HANDOVER_CONFIRM_MS = 3_000L
        const val RECOVERY_MAX_CHECK_MS = 2_000L
        const val RECOVERY_CONFIRM_MAX_AGE_MS = 60_000L

        fun fullSample(input: java.io.InputStream, onData: () -> Unit = {}): Boolean {
            val buffer = ByteArray(8192)
            var remaining = SAMPLE_BYTES
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count <= 0) return false
                onData()
                remaining -= count
            }
            return true
        }

        fun downloadPassed(elapsedMs: Long, minKibPerSecond: Int = AutoTierSettings().minKibPerSecond) =
            elapsedMs in 0L..(SAMPLE_BYTES * 1000L / 1024 / minKibPerSecond)

        fun isEligibleProfile(item: ProfileItem): Boolean =
            !item.configType.isComplexType() && BrowserDialerMode.from(item.browserDialerMode) == null

        fun isEligibleGroup(prevProfile: String?, nextProfile: String?): Boolean =
            prevProfile.isNullOrBlank() && nextProfile.isNullOrBlank()

        fun recoveryLatencyAcceptable(candidateCheckMs: Long, activeCheckMs: Long?): Boolean {
            if (candidateCheckMs < 0L) return false
            if (activeCheckMs != null && (activeCheckMs < 0L || activeCheckMs >= 1_500L)) return true
            return candidateCheckMs < RECOVERY_MAX_CHECK_MS
        }
    }

    private var failures = 0
    private var nextDownload = Long.MIN_VALUE
    private var nextRecoveryAt = Long.MIN_VALUE
    val nextRecovery: Long get() = if (nextRecoveryAt == Long.MIN_VALUE) 0L else nextRecoveryAt.coerceAtLeast(0L)
    val inFailure: Boolean get() = failures > 0
    val searchingReserve: Boolean get() = failures >= 2
    val confirming: Boolean get() = recovering != null
    val recoveringGuid: String? get() = recovering
    private var recovering: String? = null
    private var recoveringAt: Long = Long.MIN_VALUE
    var immediateRecoveryArmed: Boolean = false
        private set
    internal class Cursor {
        val lastTried = mutableMapOf<String, String>()
        var lastGroup: String? = null
    }

    var cursor = Cursor()

    val interval: Long get() = (if (failures > 0) settings.retrySeconds else settings.intervalSeconds) * 1000L
    val errorDelay: Long get() = settings.retrySeconds * 1000L

    fun sleepInterval(now: Long): Long {
        val base = interval
        if (failures > 0 || !confirming || nextRecoveryAt == Long.MIN_VALUE) return base
        val wait = (nextRecoveryAt - now).coerceAtLeast(1L)
        return minOf(base, wait)
    }

    fun confirmDelayMs(): Long = minOf(settings.recoverySeconds * 1000L, RECOVERY_CONFIRM_DELAY_MS)

    fun armImmediateRecovery() {
        immediateRecoveryArmed = true
        recovering = null
        recoveringAt = Long.MIN_VALUE
        nextRecoveryAt = Long.MIN_VALUE
    }

    fun invalidateRecovering(keepTimer: Boolean = true) {
        recovering = null
        recoveringAt = Long.MIN_VALUE
        if (!keepTimer) {
            nextRecoveryAt = Long.MIN_VALUE
        }
    }

    fun preserveRecoveryFrom(other: AutoTierPolicy) {
        nextRecoveryAt = other.nextRecoveryAt
        immediateRecoveryArmed = other.immediateRecoveryArmed
        cursor.lastTried.clear()
        cursor.lastTried.putAll(other.cursor.lastTried)
    }

    suspend fun evaluate(
        active: String,
        groups: List<TierGroup>,
        now: Long,
        probe: suspend (guid: String, download: Boolean) -> Boolean
    ): String? = evaluateDecision(active, groups, now) { guid, download, _ ->
        probe(guid, download)
    }?.target

    suspend fun evaluateDecision(
        active: String,
        groups: List<TierGroup>,
        now: Long,
        clock: () -> Long = { now },
        preferredFirst: (groupId: String, candidates: List<String>, purpose: ProbePurpose) -> List<String> = { _, _, _ -> emptyList() },
        handover: HandoverResult? = null,
        fastRecoveryAt: Long? = null,
        attempted: Set<String> = emptySet(),
        failoverCursor: Cursor = cursor,
        displaced: Boolean = false,
        rescue: suspend () -> Boolean = { false },
        probe: suspend (guid: String, download: Boolean, purpose: ProbePurpose) -> Boolean
    ): PolicyOutcome? {
        val rank = groups.indexOfFirst { active in it.profiles }
        if ((rank < 0 && !displaced) || groups.none { group -> group.profiles.any { it != active } }) {
            recovering = null
            recoveringAt = Long.MIN_VALUE
            nextRecoveryAt = Long.MIN_VALUE
            immediateRecoveryArmed = false
            return null
        }
        val download = failures > 0 || nextDownload == Long.MIN_VALUE || now >= nextDownload
        val confirm = recovering?.takeIf {
            now >= nextRecoveryAt && now - recoveringAt <= RECOVERY_CONFIRM_MAX_AGE_MS &&
                groups.take(rank).any { group -> it in group.profiles }
        }
        // A removed row cannot be probed. Search with the normal budget, order and download threshold.
        if (displaced) failures = 2
        var healthy = if (displaced) false else if (rank > 0 && fastRecoveryAt != null && (immediateRecoveryArmed || confirm != null)) {
            // Reserve one slot for the live tunnel. A successful preferred round need
            // not wait for a stalled backup, but a miss still needs its health verdict.
            val (currentOk, found) = coroutineScope {
                val current = async { probe(active, download, ProbePurpose.ACTIVE) }
                val candidate = if (confirm != null) {
                    confirm.takeIf { probe(it, true, ProbePurpose.RECOVERY_CONFIRM) }
                } else {
                    findWorking(
                        groups.take(rank), active, ProbePurpose.RECOVERY_SEARCH, null, preferredFirst, probe,
                        limit = MAX_CANDIDATES - 1
                    )
                }
                val status = if (candidate != null && !current.isCompleted) {
                    current.cancel()
                    null
                } else current.await()
                status to candidate
            }
            immediateRecoveryArmed = false
            val finished = clock()
            if (found != null && confirm == null) {
                failures = if (currentOk == false) 1 else 0
                if (currentOk == true) nextDownload = now + settings.downloadSeconds * 1000L
                recovering = found
                recoveringAt = finished
                nextRecoveryAt = maxOf(fastRecoveryAt + HANDOVER_CONFIRM_MS, finished + 1_000L)
                return null
            }
            invalidateRecovering()
            nextRecoveryAt = finished + settings.recoverySeconds * 1000L
            if (found != null) {
                failures = 0
                return PolicyOutcome(found, recovery = true)
            }
            checkNotNull(currentOk)
        } else {
            handover?.healthy ?: probe(active, download, ProbePurpose.ACTIVE)
        }
        if (!healthy && handover == null && failures == 0 && confirm == null) {
            failures = 1
            if (!rescue()) return null
            healthy = true
        }
        if (!healthy) {
            failures = if (handover != null) 2 else (failures + 1).coerceAtMost(2)
            if (failures < 2) {
                val confirmation = recovering
                val preferred = if (rank > 0) groups.take(rank) else emptyList()
                if (confirmation != null &&
                    nextRecoveryAt != Long.MIN_VALUE &&
                    now >= nextRecoveryAt &&
                    recoveringAt != Long.MIN_VALUE &&
                    now - recoveringAt <= RECOVERY_CONFIRM_MAX_AGE_MS &&
                    preferred.any { confirmation in it.profiles }
                ) {
                    val passed = probe(confirmation, true, ProbePurpose.RECOVERY_CONFIRM)
                    recovering = null
                    recoveringAt = Long.MIN_VALUE
                    nextRecoveryAt = now + settings.recoverySeconds * 1000L
                    if (passed) {
                        failures = 0
                        immediateRecoveryArmed = false
                        return PolicyOutcome(confirmation, recovery = true)
                    }
                }
                return null
            }
            val priorityCandidate = recovering?.takeIf { cand -> groups.take(rank).any { cand in it.profiles } }
            recovering = null
            recoveringAt = Long.MIN_VALUE
            immediateRecoveryArmed = false
            return try {
                onSearching(true)
                val target = handover?.target
                    ?: findWorking(groups, active, ProbePurpose.FAILOVER, priorityCandidate, preferredFirst, probe,
                        attempted = attempted, position = failoverCursor)
                target?.let { PolicyOutcome(it, recovery = false) }
            } finally {
                onSearching(false)
            }
        }

        failures = 0
        if (download) nextDownload = now + settings.downloadSeconds * 1000L
        if (rank == 0) {
            recovering = null
            recoveringAt = Long.MIN_VALUE
            nextRecoveryAt = Long.MIN_VALUE
            immediateRecoveryArmed = false
            return null
        }

        val preferred = groups.take(rank)
        if (recovering != null && (
                recoveringAt == Long.MIN_VALUE ||
                now - recoveringAt > RECOVERY_CONFIRM_MAX_AGE_MS ||
                preferred.none { recovering in it.profiles }
            )
        ) {
            recovering = null
            recoveringAt = Long.MIN_VALUE
        }

        val immediate = immediateRecoveryArmed
        if (immediate) {
            immediateRecoveryArmed = false
            nextRecoveryAt = now
        } else if (nextRecoveryAt == Long.MIN_VALUE) {
            nextRecoveryAt = now + settings.recoverySeconds * 1000L
        }
        if (now < nextRecoveryAt) return null

        val confirmation = recovering
        if (confirmation != null && preferred.any { confirmation in it.profiles }) {
            val passed = probe(confirmation, true, ProbePurpose.RECOVERY_CONFIRM)
            recovering = null
            recoveringAt = Long.MIN_VALUE
            nextRecoveryAt = now + settings.recoverySeconds * 1000L
            return if (passed) {
                PolicyOutcome(confirmation, recovery = true)
            } else {
                null
            }
        }

        val found = findWorking(preferred, active, ProbePurpose.RECOVERY_SEARCH, null, preferredFirst, probe)
        val finishedAt = clock()
        if (found != null) {
            recovering = found
            recoveringAt = finishedAt
            nextRecoveryAt = finishedAt + confirmDelayMs()
        } else {
            nextRecoveryAt = finishedAt + settings.recoverySeconds * 1000L
        }
        return null
    }

    private suspend fun findWorking(
        groups: List<TierGroup>,
        active: String,
        purpose: ProbePurpose,
        priorityCandidate: String?,
        preferredFirst: (groupId: String, candidates: List<String>, purpose: ProbePurpose) -> List<String>,
        probe: suspend (String, Boolean, ProbePurpose) -> Boolean,
        limit: Int = MAX_CANDIDATES,
        attempted: Set<String> = emptySet(),
        position: Cursor = cursor
    ): String? {
        val lastTried = position.lastTried
        val start = (groups.indexOfFirst { it.id == position.lastGroup } + 1) % groups.size
        val batch = mutableMapOf<Int, MutableList<String>>()
        val cachedQueues = mutableMapOf<Int, ArrayDeque<String>>()
        var remaining = limit
        position.lastGroup = null

        fun addSpecific(rank: Int, guid: String): Boolean {
            val selected = batch.getOrPut(rank) { mutableListOf() }
            if (guid in selected) return false
            selected.add(guid)
            remaining--
            return true
        }

        if (priorityCandidate != null && priorityCandidate != active) {
            val pRank = groups.indexOfFirst { priorityCandidate in it.profiles }
            if (pRank >= 0 && remaining > 0) {
                addSpecific(pRank, priorityCandidate)
            }
        }

        fun addCandidate(rank: Int): Boolean {
            if (remaining <= 0) return false
            val group = groups[rank]
            val candidates = group.profiles.filterNot { it == active }.distinct()
            if (candidates.isEmpty()) return false
            // Apply the same rotation to cached scores and ordinary picks. A small group can
            // retry its peers while a larger group still has untested candidates.
            val profiles = candidates.filterNot { it in attempted }.ifEmpty { candidates }
            val selected = batch.getOrPut(rank) { mutableListOf() }
            val cached = cachedQueues.getOrPut(rank) {
                ArrayDeque(preferredFirst(group.id, profiles, purpose).filter { it in profiles && it !in selected })
            }
            while (cached.isNotEmpty()) {
                val cand = cached.removeFirst()
                if (cand !in selected) {
                    selected.add(cand)
                    remaining--
                    return true
                }
            }
            val previous = lastTried[group.id]
            val startIndex = (profiles.indexOf(previous) + 1) % profiles.size
            for (step in profiles.indices) {
                val guid = profiles[(startIndex + step) % profiles.size]
                if (guid !in selected) {
                    selected.add(guid)
                    lastTried[group.id] = guid
                    remaining--
                    return true
                }
            }
            return false
        }

        for (offset in groups.indices) {
            if (remaining == 0) break
            val rank = (start + offset) % groups.size
            if (batch[rank]?.isNotEmpty() == true) continue
            if (addCandidate(rank) && remaining == 0) {
                position.lastGroup = groups[rank].id
                break
            }
        }
        val fillOrder = (batch.keys + groups.indices).distinct().sortedBy { active in groups[it].profiles }
        while (remaining > 0) {
            if (fillOrder.none { addCandidate(it) }) break
        }
        val winner = coroutineScope {
            val checks = batch.toSortedMap().values.filter { it.isNotEmpty() }.map { profiles ->
                async { firstWorking(profiles, purpose, probe) }
            }
            try {
                checks.firstNotNullOfOrNull { it.await() }
            } finally {
                checks.forEach { it.cancel() }
            }
        }
        if (winner != null) position.lastGroup = null
        return winner
    }

    private suspend fun firstWorking(
        profiles: List<String>,
        purpose: ProbePurpose,
        probe: suspend (String, Boolean, ProbePurpose) -> Boolean
    ): String? = coroutineScope {
        val results = Channel<String?>(profiles.size)
        val jobs = profiles.map { guid ->
            launch { results.send(guid.takeIf { probe(it, true, purpose) }) }
        }
        try {
            profiles.firstNotNullOfOrNull { results.receive() }
        } finally {
            jobs.forEach { it.cancel() }
        }
    }
}
