package com.v2ray.ang.dto

import java.io.Serializable

data class DelayRequest(val id: String, val guid: String, val automatic: Boolean) : Serializable

/** Locale-neutral result sent from the daemon for presentation by the UI process. */
data class ConnectionTestResult(
    val delayMillis: Long,
    val errorMessage: String = "",
    val country: String? = null,
    val ipAddress: String? = null,
) : Serializable
