package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.fmt.OutboundSummary
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.ProtocolColor
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.flagAccent
import com.v2ray.ang.ui.mobile.compose.flagSchemes
import com.v2ray.ang.ui.mobile.compose.graySchemes
import com.v2ray.ang.ui.mobile.compose.insecureColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServerTechTest {
    private fun line(type: EConfigType, network: String? = null, security: String? = null, insecure: Boolean? = null) =
        ServerTech.of(ProfileItem(configType = type, network = network, security = security, insecure = insecure)).line

    @Test
    fun namesProtocolTransportAndSecurity() {
        assertEquals("VLESS / REALITY", line(EConfigType.VLESS, "tcp", "reality"))
        assertEquals("VLESS / XHTTP / REALITY", line(EConfigType.VLESS, "xhttp", "reality"))
        assertEquals("VLESS / WS / TLS", line(EConfigType.VLESS, "ws", "tls"))
        assertEquals("VMESS", line(EConfigType.VMESS, "tcp", "none"))
        assertEquals("TROJAN / TLS", line(EConfigType.TROJAN, "tcp", "tls"))
        assertEquals("SHADOWSOCKS", line(EConfigType.SHADOWSOCKS))
        assertEquals("WIREGUARD", line(EConfigType.WIREGUARD))
        assertEquals("TROJAN / GRPC / TLS", line(EConfigType.TROJAN, "grpc", "tls"))
    }

    @Test
    fun leavesOutTheTransportThatRepeatsTheProtocol() =
        assertEquals("HYSTERIA2 / TLS", line(EConfigType.HYSTERIA2, "hysteria", "tls"))

    @Test
    fun keepsTheWarningAboutTheCertificate() {
        assertEquals("HYSTERIA2 / TLS insecure", line(EConfigType.HYSTERIA2, "hysteria", "tls", true))
        val pinned = ProfileItem(configType = EConfigType.TROJAN, security = "tls", insecure = true, pinnedCA256 = "00")
        assertEquals("TROJAN / TLS", ServerTech.of(pinned).line)
        // REALITY checks the server by its key.
        assertEquals("VLESS / REALITY", line(EConfigType.VLESS, "tcp", "reality", true))
        assertEquals("VLESS", line(EConfigType.VLESS, "tcp", "", true))
    }

    @Test
    fun customConfigShowsItsServer() {
        val custom = ProfileItem(configType = EConfigType.CUSTOM)
        val tech = ServerTech.of(custom, OutboundSummary("vless", "splithttp", "reality"))
        assertEquals("VLESS / XHTTP / REALITY", tech.line)
        assertEquals(ProtocolColor.VLESS, tech.color)
        assertEquals("HYSTERIA2 / TLS", ServerTech.of(custom, OutboundSummary("hysteria", "hysteria", "tls")).line)
        assertEquals("VLESS", ServerTech.of(custom, OutboundSummary("vless", "raw")).line)
        assertEquals(R.string.server_kind_custom, ServerTech.of(custom).title)
    }

    @Test
    fun groupsAndChainsHaveNoProtocol() {
        assertEquals(R.string.server_kind_group, ServerTech.of(ProfileItem(configType = EConfigType.POLICYGROUP)).title)
        assertEquals(R.string.server_kind_chain, ServerTech.of(ProfileItem(configType = EConfigType.PROXYCHAIN)).title)
    }

    @Test
    fun everyColorIsLegibleOnAPlainAndOnASelectedRow() {
        val flags = listOf(0xFFFFCC00, 0xFFD80027, 0xFF002F6C, 0xFF009B3A).map { flagSchemes(flagAccent(listOf(it.toInt()))!!) }
        for (schemes in flags + graySchemes()) for (dark in listOf(false, true)) {
            val scheme = if (dark) schemes.dark else schemes.light
            val texts = ProtocolColor.entries.map { it.color(dark) } + insecureColor(dark) + scheme.onSurfaceVariant
            for (base in listOf(scheme.surface, scheme.surfaceContainerLow, scheme.surfaceContainerHighest)) {
                for (text in texts) assertTrue(contrast(text, base) >= 4.5, "$text on $base, dark $dark")
            }
        }
    }

    @Test
    fun hysteriaIsNotTheYellowOfALatency() {
        for (dark in listOf(false, true)) {
            assertNotEquals(PingLevel.FAIR.color(dark), ProtocolColor.HYSTERIA2.color(dark))
        }
    }

    private fun contrast(a: Color, b: Color): Double {
        val (x, y) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (x + 0.05) / (y + 0.05)
    }
}
