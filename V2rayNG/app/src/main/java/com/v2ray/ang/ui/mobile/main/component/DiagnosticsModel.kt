package com.v2ray.ang.ui.mobile.main.component

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.service.TierJournal

/** One server change of the current VPN session, with everything its row and its page show. */
internal data class TierChange(
    val key: String,
    val presented: PresentedTierEvent,
    /** The first failed check of the old server to the change. Null when the journal does not prove it. */
    val outageMs: Long?,
    /** The change left the group of the old server. False when the journal does not name that group. */
    val changedGroup: Boolean,
    /** Journal entries between the previous change and this one, newest first. */
    val before: List<KeyedTierEvent>
)

internal data class KeyedTierEvent(val key: String, val presented: PresentedTierEvent)

/** Keys count equal events from the oldest one, so new entries at the top do not change them. */
internal fun keyTierEvents(events: List<TierEvent>): List<KeyedTierEvent> {
    val seen = HashMap<String, Int>()
    return events.asReversed().map { event ->
        val id = "${event.time}-${event.kind.name}-${event.guid}"
        val occurrence = seen.getOrDefault(id, 0)
        seen[id] = occurrence + 1
        KeyedTierEvent("$id-$occurrence", PresentedTierEvent(event, presentTierEvent(event)))
    }.asReversed()
}

/** [events] is the journal as the service sends it, newest first. */
internal fun presentTierChanges(events: List<TierEvent>): List<TierChange> {
    val keyed = keyTierEvents(events)
    return events.indices.filter { events[it].kind.isTierChange() }.map { index ->
        val event = events[index]
        val older = events.subList(index + 1, events.size)
        val presented = presentTierChange(events, event)
        val previousGroup = event.decision?.previousGuid?.takeIf { it.isNotBlank() }?.let { guid ->
            older.firstOrNull { it.guid == guid && it.groupId.isNotEmpty() }?.groupId
        }
        TierChange(
            key = keyed[index].key,
            presented = presented,
            outageMs = outageMs(presented, older, events.size),
            changedGroup = previousGroup != null && event.groupId.isNotEmpty() && previousGroup != event.groupId,
            before = keyed.subList(index + 1, events.size).takeWhile { !it.presented.event.kind.isTierChange() }
        )
    }
}

private fun outageMs(change: PresentedTierEvent, older: List<TierEvent>, journalSize: Int): Long? {
    if (change.entry.changeKind != TierChangeKind.FAILOVER) return null
    val previous = change.event.decision?.previousGuid ?: return null
    fun isOldServerProbe(event: TierEvent) = event.guid == previous &&
        (event.kind == TierEventKind.CHECK || event.kind == TierEventKind.DOWNLOAD)

    var firstFailure: Long? = null
    for ((index, event) in older.withIndex()) {
        val probe = isOldServerProbe(event)
        val started = when {
            probe -> event.outcome == ProbeOutcome.OK
            event.kind == TierEventKind.NETWORK || event.kind == TierEventKind.OFFLINE -> true
            // A failed attempt and its rollback leave the old server in use, so the outage goes on.
            else -> event.kind.isTierChange() && event.kind != TierEventKind.ROLLBACK &&
                event.kind != TierEventKind.SWITCH_FAILED && event.outcome == ProbeOutcome.OK
        }
        if (started) {
            // A full journal drops the oldest probes first but keeps other entries. An older probe of the
            // same server proves that none of its later failures were dropped.
            val complete = probe || journalSize < TierJournal.MAX_EVENTS ||
                older.subList(index + 1, older.size).any(::isOldServerProbe)
            return firstFailure?.takeIf { complete }?.let { change.event.time - it }?.takeIf { it >= 0 }
        }
        if (probe && event.time > 0) firstFailure = event.time
    }
    // Nothing shows when the server last worked, so the start of the outage is unknown.
    return null
}
