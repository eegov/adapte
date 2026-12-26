package com.v2ray.ang.fmt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OutboundSummaryTest {
    @Test
    fun picksTheFirstServerAndSkipsServiceOutbounds() {
        val json = """{"log":{"x":[1,{"outbounds":[]}]},"outbounds":[{"protocol":"freedom"},
            {"settings":{"protocol":"trojan"},"protocol":"vless","streamSettings":{"network":"xhttp","security":"reality",
            "realitySettings":{"security":"x"}}},{"protocol":"trojan"}],"routing":{}}"""
        assertEquals(OutboundSummary("vless", "xhttp", "reality"), OutboundSummary.parse(json))
    }

    @Test
    fun readsTheCertificateWarningAndComments() {
        val json = """{ // a comment
            "outbounds":[{"protocol":"trojan","streamSettings":{"security":"tls","tlsSettings":{"allowInsecure":true}}}]}"""
        assertEquals(OutboundSummary("trojan", null, "tls", insecure = true), OutboundSummary.parse(json))
    }

    @Test
    fun pinnedCertificateIsChecked() = assertEquals(OutboundSummary("trojan", null, "tls"), OutboundSummary.parse(
        """{"outbounds":[{"protocol":"trojan","streamSettings":{"security":"tls",
            "tlsSettings":{"allowInsecure":true,"pinnedPeerCertSha256":"00"}}}]}"""))

    @Test
    fun readsOneOutbound() =
        assertEquals(OutboundSummary("vmess", "ws"), OutboundSummary.parse(
            """{"protocol":"vmess","streamSettings":{"network":"ws","security":null}}""", single = true))

    @Test
    fun brokenConfigHasNoSummary() {
        for (json in listOf("", "[]", "{", "text", """{"outbounds":5}""", """{"outbounds":[{"protocol":"dns"}]}""",
            """{"outbounds":[{"protocol":"vless"""")) assertNull(OutboundSummary.parse(json), json)
    }
}
