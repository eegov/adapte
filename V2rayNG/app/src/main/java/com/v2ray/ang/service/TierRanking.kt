package com.v2ray.ang.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal data class RankingDecision(
    val target: String,
    val activeCheckMs: Long?,
    val candidateCheckMs: Long,
    val candidateDownloadMs: Long
)

internal class TierRanking {
    companion object {
        const val HEALTHY_FLOOR_MS = 99L
        const val FAST_CANDIDATE_MAX_MS = 1_499L
        /** Hysteresis above [AutoTierPolicy.RECOVERY_MAX_CHECK_MS] prevents bounce between backup and primary. */
        const val BACKUP_DEMOTE_MIN_MS = 2_500L
        const val MIN_GAIN_MS = 100L
        const val ROUND_INTERVAL_MS = 90_000L
        const val CONFIRM_DELAY_MS = 10_000L
    }

    private var cursor = 0
    private var backupCursor = 0
    var pending: String? = null
        private set
    private var nextRound = Long.MIN_VALUE
    val needsConfirmation get() = pending != null

    suspend fun choose(
        active: String,
        profiles: List<String>,
        now: Long,
        activeDelay: Long?,
        backups: List<TierGroup> = emptyList(),
        probe: suspend (String, Boolean) -> Long
    ): String? = chooseDecision(active, profiles, now, activeDelay, backups, probe = probe)?.target

    suspend fun chooseDecision(
        active: String,
        profiles: List<String>,
        now: Long,
        activeDelay: Long?,
        backups: List<TierGroup> = emptyList(),
        preferredLocal: (List<String>) -> List<String> = { emptyList() },
        preferredBackup: (List<String>) -> List<String> = { emptyList() },
        probe: suspend (String, Boolean) -> Long
    ): RankingDecision? {
        val others = profiles.filter { it != active }.distinct()
        if ((others.isEmpty() && backups.isEmpty()) || active !in profiles) return null
        val confirmation = pending
        val urgentDegraded = activeDelay != null && (activeDelay < 0L || activeDelay >= BACKUP_DEMOTE_MIN_MS)
        if (confirmation == null && nextRound != Long.MIN_VALUE && now < nextRound && !urgentDegraded) return null
        pending = null
        nextRound = now + ROUND_INTERVAL_MS
        val baseline = activeDelay ?: probe(active, false)
        if (baseline in 0L..HEALTHY_FLOOR_MS) return null
        val severelyDegraded = baseline < 0L || baseline >= BACKUP_DEMOTE_MIN_MS
        val reserve = if (severelyDegraded) {
            backups.flatMap { it.profiles }.filter { it != active && it !in others }.distinct()
        } else {
            emptyList()
        }
        val batch = if (confirmation != null) {
            listOf(confirmation).filter { it in others || it in reserve }
        } else {
            val limit = AutoTierPolicy.MAX_CANDIDATES
            val localLimit = minOf(others.size, if (reserve.isEmpty()) limit else limit - 1)
            val local = selectBatch(others, localLimit, preferredLocal(others), cursor) { cursor = it }
            val extraLimit = minOf(reserve.size, limit - local.size)
            val extra = selectBatch(reserve, extraLimit, preferredBackup(reserve), backupCursor) { backupCursor = it }
            local + extra
        }
        if (batch.isEmpty()) return null
        val best = coroutineScope {
            batch.map { id -> async { id to probe(id, false) } }.awaitAll()
                .filter { (_, ms) ->
                    ms in 0L..FAST_CANDIDATE_MAX_MS &&
                        (baseline < 0L || (ms <= baseline - MIN_GAIN_MS && ms <= baseline * 7 / 10))
                }
                .minWithOrNull(compareBy<Pair<String, Long>> { (id, _) ->
                    if (id in others) -1 else backups.indexOfFirst { id in it.profiles }
                }.thenBy { it.second })
        } ?: return null
        if (best.first != confirmation) {
            pending = best.first
            return null
        }
        val dlMs = probe(best.first, true)
        if (dlMs < 0L) return null
        return RankingDecision(
            target = best.first,
            activeCheckMs = baseline.takeIf { it >= 0L },
            candidateCheckMs = best.second,
            candidateDownloadMs = dlMs
        )
    }

    private fun selectBatch(
        pool: List<String>,
        limit: Int,
        preferred: List<String>,
        currentCursor: Int,
        updateCursor: (Int) -> Unit
    ): List<String> {
        if (limit <= 0 || pool.isEmpty()) return emptyList()
        val chosen = ArrayList<String>(limit)
        for (id in preferred) {
            if (chosen.size >= limit) break
            if (id in pool && id !in chosen) chosen.add(id)
        }
        if (chosen.size < limit) {
            val start = currentCursor % pool.size
            var advanced = 0
            for (step in pool.indices) {
                if (chosen.size >= limit) break
                val id = pool[(start + step) % pool.size]
                if (id !in chosen) {
                    chosen.add(id)
                    advanced = step + 1
                }
            }
            if (advanced > 0) updateCursor((start + advanced) % pool.size)
        }
        return chosen
    }
}
