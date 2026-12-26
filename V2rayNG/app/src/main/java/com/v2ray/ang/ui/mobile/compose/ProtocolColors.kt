package com.v2ray.ang.ui.mobile.compose

import androidx.compose.ui.graphics.Color

/**
 * The only place that decides how a protocol is colored. Every color reads on a plain and on a selected row with any
 * flag. The name of the protocol is always written out, so nothing depends on the color alone.
 */
internal enum class ProtocolColor {
    VLESS, HYSTERIA2, VMESS, TROJAN, SHADOWSOCKS, OTHER;

    companion object {
        fun of(protocol: String): ProtocolColor = entries.firstOrNull { it.name == protocol } ?: OTHER
    }
}

internal fun ProtocolColor.color(dark: Boolean): Color =
    if (dark) when (this) {
        ProtocolColor.VLESS -> Color(0xFFB7BDFF)
        // More orange than the yellow of a fair latency.
        ProtocolColor.HYSTERIA2 -> Color(0xFFFFAC5C)
        ProtocolColor.VMESS -> Color(0xFF86CEF7)
        ProtocolColor.TROJAN -> Color(0xFFF2AFD3)
        ProtocolColor.SHADOWSOCKS -> Color(0xFF7FD6CF)
        ProtocolColor.OTHER -> Color(0xFFC8C6CA)
    } else when (this) {
        ProtocolColor.VLESS -> Color(0xFF4347A9)
        ProtocolColor.HYSTERIA2 -> Color(0xFF8A3F00)
        ProtocolColor.VMESS -> Color(0xFF00547D)
        ProtocolColor.TROJAN -> Color(0xFF8C2C64)
        ProtocolColor.SHADOWSOCKS -> Color(0xFF00574F)
        ProtocolColor.OTHER -> Color(0xFF4A484D)
    }

/** For a server whose certificate is not checked. */
internal fun insecureColor(dark: Boolean): Color = PingLevel.POOR.color(dark)
