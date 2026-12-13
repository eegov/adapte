package com.v2ray.ang.ui.mobile.main.component

import com.v2ray.ang.R
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind

internal data class HistoryLine(val label: Int, val millis: Long, val from: Long? = null)

internal data class HistoryEntry(val title: Int, val lines: List<HistoryLine>, val previous: String?)

// Only pass measurements attached to this decision. Journal proximity is not evidence.
internal fun presentTierEvent(
    event: TierEvent,
    previousGuid: String? = null,
    previousCheckMs: Long? = null,
    candidateCheckMs: Long? = null,
    candidateDownloadMs: Long? = null,
    recovery: Boolean = false,
): HistoryEntry {
    val switch = event.kind in setOf(TierEventKind.SWITCH, TierEventKind.FASTER, TierEventKind.SWITCH_FAILED)
    val title = when (event.kind) {
        TierEventKind.NETWORK -> R.string.diag_network
        TierEventKind.OFFLINE -> R.string.diag_offline
        TierEventKind.SEARCH -> R.string.auto_tier_searching
        TierEventKind.CHECK -> R.string.diag_http
        TierEventKind.DOWNLOAD -> R.string.diag_probe
        TierEventKind.FASTER -> R.string.tier_faster
        TierEventKind.SWITCH -> if (recovery) R.string.diag_returned else R.string.diag_switch
        TierEventKind.SWITCH_FAILED -> R.string.diag_failed
        TierEventKind.ROLLBACK -> R.string.diag_restored
        TierEventKind.RECOVERY -> R.string.diag_recovery
    }
    val lines = buildList {
        if (switch) {
            val before = previousCheckMs?.takeIf { it >= 0 }
            val after = candidateCheckMs?.takeIf { it >= 0 }
            if (after != null) add(HistoryLine(R.string.diag_http, after, before))
            else if (before != null) add(HistoryLine(R.string.diag_previous_http, before))
            candidateDownloadMs?.takeIf { it >= 0 }?.let { add(HistoryLine(R.string.diag_probe, it)) }
            if (event.elapsed >= 0) add(HistoryLine(R.string.diag_switch_time, event.elapsed))
        } else if (event.elapsed >= 0 && (event.kind == TierEventKind.CHECK || event.kind == TierEventKind.DOWNLOAD)) {
            add(HistoryLine(title, event.elapsed))
        }
    }
    return HistoryEntry(title, lines, previousGuid?.takeIf { switch })
}
