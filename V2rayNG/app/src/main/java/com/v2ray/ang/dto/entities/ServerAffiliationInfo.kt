package com.v2ray.ang.dto.entities

data class ServerAffiliationInfo(
    var testDelayMillis: Long = 0L,
    val testedAt: Long = 0L,
    val method: String? = null,
    val outcome: String? = null,
    val runId: String? = null
)
