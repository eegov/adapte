package com.v2ray.ang.service

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

internal class TierRanking {
    private var cursor = 0
    private var backupCursor = 0
    var pending: String? = null
        private set
    private var nextRound = 0L
    val needsConfirmation get() = pending != null

    suspend fun choose(
        active: String,
        profiles: List<String>,
        now: Long,
        activeDelay: Long?,
        backups: List<TierGroup> = emptyList(),
        probe: suspend (String, Boolean) -> Long
    ): String? {
        val others = profiles.filter { it != active }.distinct()
        if ((others.isEmpty() && backups.isEmpty()) || active !in profiles) return null
        val confirmation = pending
        if (confirmation == null && now < nextRound && (activeDelay ?: 0) in 0L..1499L) return null
        pending = null
        nextRound = now + 90_000
        val baseline = activeDelay ?: probe(active, false)
        if (baseline in 0L..99L) return null
        val slow = baseline < 0 || baseline >= 1500
        val reserve = if (slow) backups.flatMap { it.profiles }.filter { it != active && it !in others } else emptyList()
        val batch = if (confirmation != null) {
            listOf(confirmation).filter { it in others || it in reserve }
        } else {
            val limit = AutoTierPolicy.MAX_CANDIDATES
            val local = List(minOf(others.size, if (reserve.isEmpty()) limit else limit - 1)) {
                others[(cursor + it) % others.size]
            }
            if (others.isNotEmpty()) cursor = (cursor + local.size) % others.size
            val extra = List(minOf(reserve.size, limit - local.size)) {
                reserve[(backupCursor + it) % reserve.size]
            }
            if (reserve.isNotEmpty()) backupCursor = (backupCursor + extra.size) % reserve.size
            local + extra
        }
        val best = coroutineScope {
            batch.map { id -> async { id to probe(id, false) } }.awaitAll()
                .filter { (_, ms) ->
                    ms in 0L..1499L && (baseline < 0 || (ms <= baseline - 100 && ms <= baseline * 7 / 10))
                }
                .minWithOrNull(compareBy<Pair<String, Long>> { (id, _) ->
                    if (id in others) -1 else backups.indexOfFirst { id in it.profiles }
                }.thenBy { it.second })?.first
        } ?: return null
        if (best != confirmation) {
            pending = best
            return null
        }
        return best.takeIf { probe(it, true) >= 0 }
    }
}
