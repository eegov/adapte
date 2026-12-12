package com.v2ray.ang.service

import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierHistory

internal class TierJournal {
    private val events = ArrayDeque<TierEvent>()
    private var nextRecovery = 0L
    private var confirming = false
    private var version = System.nanoTime()

    @Synchronized
    fun add(event: TierEvent) {
        if (events.size == 100) events.removeFirst()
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
