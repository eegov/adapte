package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.StringRes
import com.v2ray.ang.R
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCheckKind
import com.v2ray.ang.dto.TierDiscoveryCoverage
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistory
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierWaitReason
import com.v2ray.ang.service.TierRanking
import com.v2ray.ang.ui.mobile.main.MainTestRequests
import com.v2ray.ang.vm.ServerReport
import com.v2ray.ang.vm.TierHistoryState

internal enum class DiagnosticsTab {
    SERVER_TESTS,
    AUTO_TIERS
}

internal enum class AutoTierState {
    ACTIVE,
    INACTIVE,
    PAUSED,
    UNKNOWN
}

internal data class DiagnosticsTabState(
    val selected: DiagnosticsTab = DiagnosticsTab.SERVER_TESTS,
    val userChosen: Boolean = false,
    val initialResolved: Boolean = false
) {
    fun applyInitialAutoTier(state: AutoTierState): DiagnosticsTabState = when {
        userChosen || initialResolved -> this
        state == AutoTierState.ACTIVE -> copy(selected = DiagnosticsTab.AUTO_TIERS, initialResolved = true)
        state == AutoTierState.INACTIVE || state == AutoTierState.PAUSED -> copy(initialResolved = true)
        else -> this
    }

    fun select(tab: DiagnosticsTab): DiagnosticsTabState =
        copy(selected = tab, userChosen = true, initialResolved = true)

    fun finishInitialWait(): DiagnosticsTabState =
        if (initialResolved) this else copy(initialResolved = true)
}

internal data class TierSummary(
    @param:StringRes val title: Int,
    val hasReply: Boolean = false,
    val showDetails: Boolean = false,
    @param:StringRes val logTitle: Int = R.string.diag_event_log,
    val tier: Int? = null,
    val discovery: TierDiscoveryCoverage? = null,
    val probeAgeSeconds: Long? = null,
    val plan: TierCheckPlan? = null,
    val recoveryDelaySeconds: Long? = null,
    val confirming: Boolean = false
)

internal data class TierCheckPlan(
    @param:StringRes val kind: Int,
    @param:StringRes val reason: Int,
    val delaySeconds: Long
)

internal fun presentTierSummary(
    running: Boolean,
    state: TierHistoryState,
    visitStartedAt: Long?,
    autoTierState: AutoTierState,
    cursorFirstSeenAt: Long? = null
): TierSummary {
    if (!running) return TierSummary(R.string.connection_not_connected)
    if (state.noResponse) return TierSummary(R.string.diag_no_reply)
    val status = state.status
    if (status == null || visitStartedAt == null || status.respondedAtElapsedMs < visitStartedAt) {
        return TierSummary(R.string.diag_awaiting_reply)
    }

    val now = status.respondedAtElapsedMs
    val inactive = autoTierState == AutoTierState.INACTIVE
    val paused = autoTierState == AutoTierState.PAUSED
    val title = if (paused) R.string.diag_tiers_paused else when (status.phase) {
        TierPhase.UNKNOWN -> if (inactive) R.string.diag_tiers_inactive else R.string.diag_phase_unknown
        TierPhase.OFFLINE -> R.string.diag_offline
        TierPhase.EVALUATING -> R.string.diag_phase_evaluating
        TierPhase.SEARCHING -> R.string.diag_phase_searching
        TierPhase.SWITCHING -> R.string.diag_phase_switching
        TierPhase.DISCOVERING -> R.string.diag_phase_discovering
        TierPhase.WAITING -> R.string.diag_phase_waiting
    }
    val logTitle = if (cursorFirstSeenAt != null && now > cursorFirstSeenAt) {
        R.string.diag_log_unchanged
    } else {
        R.string.diag_event_log
    }
    if (inactive || paused) return TierSummary(title, hasReply = true, logTitle = logTitle)

    fun remainingSeconds(at: Long): Long = if (at <= now) 0 else (at - now - 1) / 1000 + 1

    return TierSummary(
        title = title,
        hasReply = true,
        showDetails = true,
        logTitle = logTitle,
        tier = status.currentTier,
        discovery = status.discovery,
        probeAgeSeconds = status.lastProbe?.let { (now - it.completedAtElapsedMs).coerceAtLeast(0) / 1000 },
        plan = status.nextCheck?.let { check ->
            val kind = when (check.kind) {
                TierCheckKind.ACTIVE_CYCLE -> R.string.diag_main_cycle
                TierCheckKind.DISCOVERY -> R.string.diag_all_tiers
            }
            TierCheckPlan(kind, check.reason.label(), remainingSeconds(check.atElapsedMs))
        },
        recoveryDelaySeconds = status.nextRecovery.takeIf { it > 0 }?.let(::remainingSeconds),
        confirming = status.confirming
    )
}

@StringRes
private fun TierWaitReason.label(): Int = when (this) {
    TierWaitReason.RETRY -> R.string.diag_wait_retry
    TierWaitReason.RECOVERY_CONFIRMATION -> R.string.diag_wait_recovery
    TierWaitReason.RANKING_CONFIRMATION -> R.string.diag_wait_ranking
    TierWaitReason.RECOVERY_PENDING -> R.string.diag_wait_pending
    TierWaitReason.SWITCHED -> R.string.diag_wait_switched
    TierWaitReason.NO_CANDIDATES -> R.string.diag_wait_no_candidates
    TierWaitReason.SLOTS_BUSY -> R.string.diag_wait_busy
    TierWaitReason.CYCLE_MARGIN -> R.string.diag_wait_margin
    TierWaitReason.INITIAL_PAUSE -> R.string.diag_wait_initial
    TierWaitReason.CACHE_EXPIRY -> R.string.diag_wait_cache
    TierWaitReason.BATCH_INTERVAL -> R.string.diag_wait_batch
    TierWaitReason.HOURLY_LIMIT -> R.string.diag_wait_limit
    TierWaitReason.DUE -> R.string.diag_wait_due
}

internal enum class ReportSourceKind {
    SAVED,
    TEMPORARY,
    PARTIAL_SAVED,
    PARTIAL_TEMPORARY
}

internal data class ReportSummary(
    val source: ReportSourceKind,
    val testedCount: Int,
    val totalCount: Int,
    val methods: List<String>,
    val hasUnknownMethod: Boolean,
    val earliestTestedAt: Long?,
    val latestTestedAt: Long?,
    val hasUnknownDate: Boolean
)

internal enum class TierChangeKind(@param:StringRes val reasonRes: Int) {
    FAILOVER(R.string.diag_reason_failover),
    RECOVERY(R.string.diag_reason_recovery),
    FASTER(R.string.diag_reason_faster),
    SWITCH_FAILED(R.string.diag_reason_failed),
    ROLLBACK(R.string.diag_reason_rollback),
    SWITCH_LEGACY(R.string.diag_reason_unknown)
}

internal sealed interface ProfileLabel {
    data class Named(val name: String) : ProfileLabel
    data object Missing : ProfileLabel
}

internal data class EventRoute(
    val source: ProfileLabel?,
    val target: ProfileLabel?
)

internal data class HistoryLine(val label: Int, val millis: Long, val from: Long? = null)

internal data class HistoryEntry(
    val title: Int,
    val lines: List<HistoryLine>,
    val previous: String?,
    val changeKind: TierChangeKind? = null
)

internal data class PresentedTierEvent(
    val event: TierEvent,
    val entry: HistoryEntry,
    val networkToSwitchMs: Long? = null
)

internal fun TierEventKind.isAutoTierActivity(): Boolean =
    this != TierEventKind.NETWORK && this != TierEventKind.OFFLINE

internal fun TierEventKind.isTierChange(): Boolean =
    this == TierEventKind.SWITCH ||
        this == TierEventKind.FASTER ||
        this == TierEventKind.SWITCH_FAILED ||
        this == TierEventKind.ROLLBACK

internal fun hasAutoTierActivity(history: TierHistory): Boolean =
    history.nextRecovery > 0L ||
        history.confirming ||
        history.events.any { it.kind.isAutoTierActivity() }

internal fun resolveAutoTierState(
    isRunning: Boolean,
    activeGroupId: String?,
    configuredGroupIds: List<String>?,
    history: TierHistory,
    paused: Boolean = false
): AutoTierState = when {
    !isRunning -> AutoTierState.INACTIVE
    configuredGroupIds == null -> AutoTierState.UNKNOWN
    configuredGroupIds.isEmpty() -> AutoTierState.INACTIVE
    !activeGroupId.isNullOrBlank() && activeGroupId !in configuredGroupIds -> AutoTierState.INACTIVE
    paused -> AutoTierState.PAUSED
    !activeGroupId.isNullOrBlank() && hasAutoTierActivity(history) -> AutoTierState.ACTIVE
    else -> AutoTierState.UNKNOWN
}

internal fun summarizeServerReport(
    report: ServerReport,
    request: MainTestRequests.Bulk?
): ReportSummary {
    val source = when {
        request?.reportOnly == true && request.filtered -> ReportSourceKind.PARTIAL_TEMPORARY
        request?.reportOnly == true -> ReportSourceKind.TEMPORARY
        request?.filtered == true -> ReportSourceKind.PARTIAL_SAVED
        else -> ReportSourceKind.SAVED
    }
    val testedRows = report.rows.filter { it.result != null }
    val latestByMethod = linkedMapOf<String, Long>()
    for (row in testedRows) {
        val method = row.test.method?.trim()?.takeIf { it.isNotEmpty() } ?: continue
        val current = latestByMethod[method]
        if (current == null || row.test.testedAt > current) {
            latestByMethod[method] = row.test.testedAt
        }
    }
    val methods = latestByMethod.entries
        .sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })
        .map { it.key }
    val timestamps = testedRows.mapNotNull { it.test.testedAt.takeIf { ts -> ts > 0L } }
    return ReportSummary(
        source = source,
        testedCount = testedRows.size,
        totalCount = report.rows.size,
        methods = methods,
        hasUnknownMethod = testedRows.any { it.test.method.isNullOrBlank() },
        earliestTestedAt = timestamps.minOrNull(),
        latestTestedAt = timestamps.maxOrNull(),
        hasUnknownDate = testedRows.any { it.test.testedAt <= 0L }
    )
}

internal fun findLatestTierChange(events: List<TierEvent>): PresentedTierEvent? {
    val latest = events.asSequence()
        .filter { it.kind.isTierChange() }
        .maxByOrNull { it.time }
        ?: return null
    val event = if (latest.outcome != ProbeOutcome.OK) latest.copy(kind = TierEventKind.SWITCH_FAILED) else latest
    val entry = presentTierEvent(event, latestChange = true)
    val explanation = when (entry.changeKind) {
        TierChangeKind.FAILOVER -> R.string.diag_latest_failover
        TierChangeKind.RECOVERY -> R.string.diag_latest_recovery
        TierChangeKind.FASTER -> {
            val before = event.decision?.previousCheckMs
            val after = event.decision?.candidateCheckMs
            when {
                before == null || after == null || after !in 0L until before -> R.string.diag_latest_ranking
                // Ranking can only move to a lower priority group, and only for a degraded baseline.
                event.rank == 1 || before < TierRanking.BACKUP_DEMOTE_MIN_MS -> R.string.diag_latest_local
                else -> R.string.diag_reason_faster
            }
        }
        TierChangeKind.ROLLBACK -> R.string.diag_reason_rollback
        TierChangeKind.SWITCH_FAILED -> R.string.diag_failed
        else -> R.string.diag_reason_unknown
    }
    return PresentedTierEvent(event, entry.copy(title = explanation), networkToSwitchMs(events, event))
}

// TierJournal sends newest first. Only the nearest boundary can start the observed interval.
private fun networkToSwitchMs(events: List<TierEvent>, change: TierEvent): Long? {
    if (change.kind != TierEventKind.SWITCH || change.decision == null || change.time <= 0L) return null
    if ((1..events.lastIndex).any { events[it].time > events[it - 1].time }) return null
    val boundaries = events.filter {
        it.kind.isTierChange() || it.kind == TierEventKind.NETWORK || it.kind == TierEventKind.OFFLINE
    }
    val index = boundaries.indexOf(change)
    if (index < 0 || boundaries.getOrNull(index - 1)?.time == change.time) return null
    val network = boundaries.getOrNull(index + 1) ?: return null
    if (network.kind != TierEventKind.NETWORK || network.outcome != ProbeOutcome.OK) return null
    if (network.time !in 1L until change.time || boundaries.getOrNull(index + 2)?.time == network.time) return null
    return (change.time - network.time).takeIf { it >= change.elapsed }
}

internal fun resolveEventRoute(
    event: TierEvent,
    entry: HistoryEntry,
    names: Map<String, String>
): EventRoute {
    fun label(guid: String?): ProfileLabel? {
        val clean = guid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (clean !in names) return null
        val name = names[clean]?.trim()?.takeIf { it.isNotEmpty() }
        return if (name != null) ProfileLabel.Named(name) else ProfileLabel.Missing
    }
    return EventRoute(
        source = label(entry.previous),
        target = label(event.guid)
    )
}

// Only pass measurements attached to this decision. Journal proximity is not evidence.
internal fun presentTierEvent(event: TierEvent, latestChange: Boolean = false): HistoryEntry {
    val decision = event.decision
    val switch = event.kind in setOf(TierEventKind.SWITCH, TierEventKind.FASTER, TierEventKind.SWITCH_FAILED)
    val changeKind = when (event.kind) {
        TierEventKind.FASTER -> TierChangeKind.FASTER
        TierEventKind.SWITCH -> when {
            decision == null -> TierChangeKind.SWITCH_LEGACY
            decision.recovery -> TierChangeKind.RECOVERY
            else -> TierChangeKind.FAILOVER
        }
        TierEventKind.SWITCH_FAILED -> TierChangeKind.SWITCH_FAILED
        TierEventKind.ROLLBACK -> TierChangeKind.ROLLBACK
        else -> null
    }
    val title = when (event.kind) {
        TierEventKind.NETWORK -> R.string.diag_network
        TierEventKind.OFFLINE -> R.string.diag_offline
        TierEventKind.SEARCH -> R.string.auto_tier_searching
        TierEventKind.CHECK -> R.string.diag_http
        TierEventKind.DOWNLOAD -> R.string.diag_probe
        TierEventKind.FASTER -> R.string.tier_faster
        TierEventKind.SWITCH -> when (changeKind) {
            TierChangeKind.RECOVERY -> R.string.diag_returned
            TierChangeKind.FAILOVER -> R.string.diag_failover_switch
            else -> R.string.diag_switch
        }
        TierEventKind.SWITCH_FAILED -> R.string.diag_failed
        TierEventKind.ROLLBACK -> R.string.diag_restored
        TierEventKind.RECOVERY -> R.string.diag_recovery
    }
    val lines = buildList {
        if (switch) {
            val before = decision?.previousCheckMs?.takeIf { it >= 0 }
            val after = decision?.candidateCheckMs?.takeIf { it >= 0 }
            if (latestChange) {
                if (before != null) add(HistoryLine(R.string.diag_previous_http, before))
                if (after != null) add(HistoryLine(R.string.diag_candidate_http, after))
            } else if (after != null) {
                add(HistoryLine(R.string.diag_http, after, before))
            } else if (before != null) {
                add(HistoryLine(R.string.diag_previous_http, before))
            }
            decision?.candidateDownloadMs?.takeIf { it >= 0 }?.let { add(HistoryLine(R.string.diag_probe, it)) }
            val applyLabel = if (latestChange) R.string.diag_profile_apply else R.string.diag_switch_time
            if (event.elapsed >= 0) add(HistoryLine(applyLabel, event.elapsed))
        } else if (event.elapsed >= 0 && (event.kind == TierEventKind.CHECK || event.kind == TierEventKind.DOWNLOAD)) {
            add(HistoryLine(title, event.elapsed))
        }
    }
    val previous = decision?.previousGuid?.takeIf { switch && it.isNotBlank() }
    return HistoryEntry(title, lines, previous, changeKind)
}
