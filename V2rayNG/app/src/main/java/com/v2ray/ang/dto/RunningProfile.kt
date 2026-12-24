package com.v2ray.ang.dto

import java.io.Serializable

/** @property vpnFingerprint Identifies the running configuration, or null when the core runs without the VPN service. */
data class RunningProfile(
    val guid: String,
    val autoSwitch: Boolean = false,
    val vpnFingerprint: String? = null
) : Serializable
