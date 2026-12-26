package com.v2ray.ang.dto.entities

import com.v2ray.ang.fmt.OutboundSummary

data class ServersCache(
    val guid: String,
    val profile: ProfileItem,
    val testDelayMillis: Long = 0L,
    val exitCountry: String? = null,
    /** Read once with the profile, only for a custom config. */
    val outbound: OutboundSummary? = null,
)
