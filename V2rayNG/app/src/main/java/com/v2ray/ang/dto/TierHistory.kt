package com.v2ray.ang.dto

import java.io.Serializable

enum class TierEventKind {
    NETWORK, OFFLINE, CHECK, DOWNLOAD, SEARCH, FASTER, SWITCH, SWITCH_FAILED, ROLLBACK, RECOVERY
}

enum class ProbeOutcome { OK, ERROR, TIMEOUT, TLS, SLOW }

data class TierDecision(
    val previousGuid: String,
    val previousCheckMs: Long? = null,
    val candidateCheckMs: Long? = null,
    val candidateDownloadMs: Long? = null,
    val recovery: Boolean = false,
    val afterRefresh: Boolean = false,
) : Serializable

data class TierEvent(
    val kind: TierEventKind,
    val time: Long = System.currentTimeMillis(),
    val guid: String = "",
    val groupId: String = "",
    val rank: Int = 0,
    val elapsed: Long = -1,
    val outcome: ProbeOutcome = ProbeOutcome.OK,
    val decision: TierDecision? = null,
    val method: String? = null
) : Serializable

data class TierHistory(
    val events: List<TierEvent> = emptyList(),
    val nextRecovery: Long = 0,
    val confirming: Boolean = false,
    val version: Long = 0
) : Serializable

internal enum class TierPhase { UNKNOWN, OFFLINE, EVALUATING, SEARCHING, SWITCHING, DISCOVERING, WAITING }

internal data class TierCursor(val sessionId: Long? = null, val version: Long = 0) : Serializable

internal data class TierProbeResult(val completedAtElapsedMs: Long, val outcome: ProbeOutcome) : Serializable

internal data class TierDiscoveryCoverage(
    val eligible: Int,
    val checked: Int,
    val measurements: Long,
    val freshOk: Int,
    val freshFailed: Int
) : Serializable {
    val fresh: Int get() = freshOk + freshFailed
    val includesActive: Boolean get() = false
}

internal enum class TierCheckKind { ACTIVE_CYCLE, DISCOVERY }

internal enum class TierWaitReason {
    RETRY, RECOVERY_CONFIRMATION, RANKING_CONFIRMATION, RECOVERY_PENDING, SWITCHED,
    NO_CANDIDATES, SLOTS_BUSY, CYCLE_MARGIN, INITIAL_PAUSE, CACHE_EXPIRY, BATCH_INTERVAL, HOURLY_LIMIT, DUE
}

internal data class TierNextCheck(
    val kind: TierCheckKind,
    val atElapsedMs: Long,
    val reason: TierWaitReason
) : Serializable

internal data class TierStatus(
    val cursor: TierCursor,
    val respondedAtElapsedMs: Long,
    val phase: TierPhase,
    val lastProbe: TierProbeResult?,
    val nextRecovery: Long,
    val confirming: Boolean,
    val currentTier: Int? = null,
    val discovery: TierDiscoveryCoverage? = null,
    val nextCheck: TierNextCheck? = null
) : Serializable

// A null list reuses the requested cursor. An empty list replaces the previous session's events.
internal data class TierHistoryReply(val status: TierStatus, val events: List<TierEvent>?) : Serializable
