package com.v2ray.ang.dto

import java.io.Serializable

/**
 * @property vpnFingerprint Identifies the running configuration, or null when the core runs without the VPN service.
 * @property startedAt `SystemClock.elapsedRealtime()` of the daemon process when the service was switched on.
 * A server switch keeps it. Zero means unknown.
 */
data class RunningProfile(
    val guid: String,
    val autoSwitch: Boolean = false,
    val vpnFingerprint: String? = null,
    val startedAt: Long = 0,
    val switchErrorRes: Int? = null,
    val displayName: String? = null,
    val subscriptionId: String? = null,
) : Serializable
