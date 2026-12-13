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

internal class AutoTierPolicy(
    private val settings: AutoTierSettings = AutoTierSettings(),
    private val onSearching: (Boolean) -> Unit = {}
) {
    companion object {
        const val SAMPLE_BYTES = 64 * 1024
        const val MAX_CANDIDATES = 3

        fun fullSample(input: java.io.InputStream): Boolean {
            val buffer = ByteArray(8192)
            var remaining = SAMPLE_BYTES
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(buffer.size, remaining))
                if (count <= 0) return false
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
    }

    private var failures = 0
    private var nextDownload = 0L
    var nextRecovery = 0L
        private set
    val confirming get() = recovering != null
    private var recovering: String? = null
    private val lastTried = mutableMapOf<String, String>()
    private var lastGroup: String? = null

    val interval get() = (if (failures > 0) settings.retrySeconds else settings.intervalSeconds) * 1000L

    suspend fun evaluate(
        active: String,
        groups: List<TierGroup>,
        now: Long,
        probe: suspend (guid: String, download: Boolean) -> Boolean
    ): String? {
        val rank = groups.indexOfFirst { active in it.profiles }
        if (rank < 0 || groups.none { group -> group.profiles.any { it != active } }) return null
        val download = failures > 0 || now >= nextDownload
        if (!probe(active, download)) {
            recovering = null
            failures = (failures + 1).coerceAtMost(2)
            if (failures < 2) return null
            return try {
                onSearching(true)
                findWorking(groups, active, probe)
            } finally {
                onSearching(false)
            }
        }

        failures = 0
        if (download) nextDownload = now + settings.downloadSeconds * 1000L
        if (rank == 0) return null
        if (nextRecovery == 0L) nextRecovery = now + settings.recoverySeconds * 1000L
        if (now < nextRecovery) return null
        nextRecovery = now + settings.recoverySeconds * 1000L
        val preferred = groups.take(rank)
        val confirmation = recovering
        recovering = null
        if (confirmation != null && preferred.any { confirmation in it.profiles }) {
            return confirmation.takeIf { probe(it, true) }
        }
        recovering = findWorking(preferred, active, probe)
        return null
    }

    private suspend fun findWorking(
        groups: List<TierGroup>,
        active: String,
        probe: suspend (String, Boolean) -> Boolean
    ): String? {
        val start = (groups.indexOfFirst { it.id == lastGroup } + 1) % groups.size
        val batch = mutableMapOf<Int, MutableList<String>>()
        var remaining = MAX_CANDIDATES
        lastGroup = null

        fun addCandidate(rank: Int): Boolean {
            val group = groups[rank]
            val profiles = group.profiles.filterNot { it == active }
            if (profiles.isEmpty()) return false
            val previous = lastTried[group.id]
            val guid = profiles[(profiles.indexOf(previous) + 1) % profiles.size]
            val selected = batch.getOrPut(rank) { mutableListOf() }
            if (guid in selected) return false
            selected.add(guid)
            lastTried[group.id] = guid
            remaining--
            return true
        }

        for (offset in groups.indices) {
            val rank = (start + offset) % groups.size
            if (addCandidate(rank) && remaining == 0) {
                lastGroup = groups[rank].id
                break
            }
        }
        val fillOrder = batch.keys.sortedBy { active in groups[it].profiles }
        while (remaining > 0) {
            if (fillOrder.none { addCandidate(it) }) break
        }
        val winner = coroutineScope {
            val checks = batch.toSortedMap().values.map { profiles ->
                async { firstWorking(profiles, probe) }
            }
            try {
                checks.firstNotNullOfOrNull { it.await() }
            } finally {
                checks.forEach { it.cancel() }
            }
        }
        if (winner != null) lastGroup = null
        return winner
    }

    private suspend fun firstWorking(
        profiles: List<String>,
        probe: suspend (String, Boolean) -> Boolean
    ): String? = coroutineScope {
        val results = Channel<String?>(profiles.size)
        val jobs = profiles.map { guid ->
            launch { results.send(guid.takeIf { probe(it, true) }) }
        }
        try {
            profiles.firstNotNullOfOrNull { results.receive() }
        } finally {
            jobs.forEach { it.cancel() }
        }
    }
}
