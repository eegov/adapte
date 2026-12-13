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
    val recovery: Boolean = false
) : Serializable

data class TierEvent(
    val kind: TierEventKind,
    val time: Long = System.currentTimeMillis(),
    val guid: String = "",
    val groupId: String = "",
    val rank: Int = 0,
    val elapsed: Long = -1,
    val outcome: ProbeOutcome = ProbeOutcome.OK,
    val decision: TierDecision? = null
) : Serializable

data class TierHistory(
    val events: List<TierEvent> = emptyList(),
    val nextRecovery: Long = 0,
    val confirming: Boolean = false,
    val version: Long = 0
) : Serializable
