package com.v2ray.ang.service

import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistory

internal class TierJournal {
    companion object {
        const val MAX_EVENTS = 100
        private const val MAX_PROTECTED_DECISIONS = 40
    }

    private val events = ArrayDeque<TierEvent>()
    private var nextRecovery = 0L
    private var confirming = false
    private var version = System.nanoTime()

    private fun isProbe(kind: TierEventKind): Boolean =
        kind == TierEventKind.CHECK || kind == TierEventKind.DOWNLOAD

    @Synchronized
    fun add(event: TierEvent) {
        if (events.size >= MAX_EVENTS) {
            val probeIndex = if (isProbe(event.kind)) {
                events.indexOfFirst { isProbe(it.kind) }
            } else {
                val decisions = events.count { !isProbe(it.kind) }
                if (decisions < MAX_PROTECTED_DECISIONS) events.indexOfFirst { isProbe(it.kind) } else 0
            }
            if (probeIndex > 0) {
                events.removeAt(probeIndex)
            } else {
                events.removeFirst()
            }
        }
        events.addLast(event)
        version++
    }

    @Synchronized
    fun recovery(at: Long = 0, pending: Boolean = false) {
        if (nextRecovery == at && confirming == pending) return
        nextRecovery = at
        confirming = pending
        version++
    }

    @Synchronized
    fun since(known: Long): TierHistory? = if (known == version) null
        else TierHistory(events.reversed().sortedByDescending { it.time }, nextRecovery, confirming, version)
}
