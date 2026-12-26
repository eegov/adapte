package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistoryReply
import com.v2ray.ang.dto.TierNextCheck
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierProbeResult
import com.v2ray.ang.dto.TierStatus
import kotlin.random.Random

internal class TierJournal {
    companion object {
        const val MAX_EVENTS = 100
        private const val MAX_PROTECTED_DECISIONS = 40
    }

    private val events = ArrayDeque<TierEvent>()
    private var nextRecovery = 0L
    private var confirming = false
    private val sessionId = Random.nextLong()
    private var version = 0L
    private var phase = TierPhase.UNKNOWN
    private var lastProbe: TierProbeResult? = null
    private var currentTier: Int? = null
    private var discovery: DiscoveryWindow? = null
    private var nextCheck: TierNextCheck? = null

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
        nextRecovery = at
        confirming = pending
    }

    @Synchronized
    fun phase(value: TierPhase, tier: Int? = null) {
        phase = value
        nextCheck = null
        if (tier != null || value == TierPhase.UNKNOWN || value == TierPhase.OFFLINE || value == TierPhase.SWITCHING) {
            currentTier = tier
            discovery = null
        }
    }

    @Synchronized
    fun coverage(window: DiscoveryWindow) {
        if (currentTier != null) discovery = window
    }

    @Synchronized
    fun waiting(plan: TierNextCheck) {
        if (currentTier == null) return
        phase = TierPhase.WAITING
        nextCheck = plan
    }

    @Synchronized
    fun probeCompleted(at: Long, outcome: ProbeOutcome) {
        if (at >= (lastProbe?.completedAtElapsedMs ?: 0L)) lastProbe = TierProbeResult(at, outcome)
    }

    @Synchronized
    fun reply(known: TierCursor, clock: () -> Long): TierHistoryReply {
        val cursor = TierCursor(sessionId, version)
        val list = if (known == cursor) null else events.reversed().sortedByDescending { it.time }
        val now = clock()
        val status = TierStatus(
            cursor, now, phase, lastProbe, nextRecovery, confirming,
            currentTier, discovery?.at(now), nextCheck
        )
        return TierHistoryReply(status, list)
    }
}
