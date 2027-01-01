package com.v2ray.ang.service

import com.v2ray.ang.core.CoreServiceManager.RunningVpn
import com.v2ray.ang.core.ManualSwitch
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.SettingsManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class VpnTunnelTest {
    private val socks = VpnTunnel.Socks(32451, "test" to "sample")
    private val hev = VpnTunnel.Hev.parse("300,60", "warn")
    private val original = VpnTunnel(
        1500, "192.0.2.1", "2001:db8::1", false, listOf("192.0.2.2", "2001:db8::2"),
        true, setOf("test.client", "test.app"), 32451, socks, hev, null
    )

    private val saved = RunningVpn("old", ProfileItem(configType = EConfigType.VLESS), "saved")

    @Test
    fun `blocked retries retain the original TUN and reject an incompatible or superseded start`() {
        val held = original.copy(hev = null, socks = null, httpPort = null)
        val profile = RunningVpn("retry", saved.config, """{"inbounds":[{"protocol":"tun"}]}""")
        val switches = ManualSwitch()
        val ticket = switches.request()
        var attempts = 0
        fun attempt(tunnel: VpnTunnel, candidate: RunningVpn = profile, live: Boolean = true) =
            switches.retryBlocked(ticket, held, tunnel, candidate, { live }) {
                assertSame(profile, it)
                ++attempts == 2
            }
        assertEquals(false, attempt(original))
        assertEquals(false, attempt(held, saved))
        assertEquals(false, attempt(held, live = false))
        assertEquals(false, attempt(held))
        assertNull(switches.lastSuccess)
        assertEquals(true, attempt(held.copy()))
        assertSame(ticket, switches.lastSuccess)
        switches.request()
        assertEquals(false, attempt(held))
        switches.cancel()
        assertEquals(false, attempt(held))
        assertEquals(2, attempts)
    }

    @Test
    fun `handover rebuilds the selected profile after subscription renumbering`() {
        val content = """{"inbounds":[{"protocol":"socks","port":12345},
            {"protocol":"socks","port":32451,"settings":{"auth":"password",
            "accounts":[{"user":"test","pass":"sample"}]}}]}"""
        val renewed = RunningVpn("new", saved.config.copy(), content)
        val next = original.forHandover(saved, "new", { guid ->
            assertEquals("new", guid)
            original.copy()
        }) { guid ->
            assertEquals("new", guid)
            renewed
        }
        assertSame(renewed, next)
        val incompatible = RunningVpn("new", saved.config.copy(), content.replace("sample", "changed"))
        assertSame(saved, original.forHandover(saved, "new", { original }) { incompatible })
    }

    @Test
    fun `handover falls back to saved content for pending settings or missing selection`() {
        val pending = original.copy(mtu = 1300)
        assertSame(saved, original.forHandover(saved, "new", { pending }) { error("incompatible") })
        assertSame(saved, original.forHandover(saved, null, { error("no selection") }) { error("missing") })
        assertSame(saved, original.forHandover(saved, "removed", { original }) { null })
        assertSame(saved, original.forHandover(saved, "new", { null }) { error("proxy mode") })
    }

    @Test
    fun `manual recovery restarts the service if any part of the session is missing`() {
        assertNull(ManualSwitch.reusableSession(false, saved, original))
        assertNull(ManualSwitch.reusableSession(true, null, original))
        assertNull(ManualSwitch.reusableSession(true, saved, null))
        assertNull(ManualSwitch.reusableSession(false, null, original))
        assertEquals(saved to original, ManualSwitch.reusableSession(true, saved, original))
    }

    @Test
    fun `auto switch checks only descriptor ownership and live SOCKS clients`() {
        val pending = original.copy(
            mtu = 1300, dns = emptyList(), apps = emptySet(), bypassLan = true,
            hev = hev.copy(tcpSeconds = 120, logLevel = "error")
        )
        val listener = """
            {"protocol":"socks","port":32451,"settings":{
                "auth":"password","accounts":[{"user":"test","pass":"sample"}]
            }}
        """.trimIndent()
        val tun = """{"protocol":"tun"}"""
        fun config(vararg inputs: String) = """{"inbounds":[${inputs.joinToString()}]}"""
        assertNotNull(original.coreMismatch(""))
        assertNull(pending.coreMismatch(config(listener)))
        assertEquals("TUN ownership changed", original.coreMismatch(config(tun, listener)))
        assertEquals("SOCKS port changed", original.coreMismatch(config(listener.replace("32451", "32452"))))
        assertEquals("SOCKS credentials changed", original.coreMismatch(config(listener.replace("sample", "new"))))
        assertEquals("SOCKS credentials changed", original.coreMismatch(config(listener.replace("test", "other"))))
        val noAuth = config(listener.replace("password", "noauth"))
        assertEquals("SOCKS credentials changed", original.coreMismatch(noAuth))
        assertNull(original.copy(socks = socks.copy(credentials = null)).coreMismatch(noAuth))
        val shared = original.copy(hev = null)
        assertEquals("SOCKS listener disabled", shared.coreMismatch(config(tun)))
        assertNull(shared.coreMismatch(config(tun, listener)))
        val native = shared.copy(socks = null, httpPort = null)
        assertNull(native.coreMismatch(config(tun)))
        assertNull(native.coreMismatch(config(tun, listener)))
        assertEquals("TUN ownership changed", native.coreMismatch(config(listener)))
    }

    @Test
    fun `Android cannot advertise an authenticated listener even when requested`() {
        for (flags in 0..7) {
            assertEquals(flags == 3, VpnTunnel.allowHttpProxy(flags and 1 != 0, flags and 2 != 0, flags and 4 != 0))
        }
        val httpOnly = original.copy(hev = null, socks = null)
        val config = """{"inbounds":[{"protocol":"tun"},{"protocol":"socks","port":32451,
            "settings":{"auth":"password"}}]}"""
        assertEquals("HTTP proxy requires authentication", httpOnly.coreMismatch(config))
    }

    @Test
    fun `HTTP proxy requires a configured or forced local listener`() {
        for (flags in 0..15) {
            val listener = SettingsManager.needsLocalProxy(
                hev = flags and 1 != 0,
                root = flags and 2 != 0,
                sharing = flags and 4 != 0,
                enabled = flags and 8 != 0,
            )
            assertEquals(flags != 0, listener)
        }
    }

    @Test
    fun `Android HTTP proxy still needs the Xray listener without Hev or sharing`() {
        val proxy = original.copy(hev = null, socks = null)
        val tun = """{"protocol":"tun"}"""
        fun config(port: Int) = """{"inbounds":[$tun,{"protocol":"socks","port":$port}]}"""
        assertNull(proxy.coreMismatch(config(32451)))
        assertEquals("SOCKS port changed", proxy.coreMismatch(config(32452)))
        assertEquals("SOCKS listener disabled", proxy.coreMismatch("""{"inbounds":[$tun]}"""))
    }

    @Test
    fun `each effective builder and client parameter requires a new tunnel`() {
        listOf(
            original.copy(mtu = 1400),
            original.copy(ipv4 = "192.0.2.3"),
            original.copy(ipv6 = null),
            original.copy(ipv6 = "2001:db8::3"),
            original.copy(bypassLan = true),
            original.copy(dns = original.dns.reversed()),
            original.copy(dns = original.dns.take(1)),
            original.copy(bypassApps = false),
            original.copy(apps = setOf("test.app")),
            original.copy(httpPort = null),
            original.copy(httpPort = 12345),
            original.copy(socks = socks.copy(port = 32452)),
            original.copy(socks = socks.copy(credentials = null)),
            original.copy(socks = socks.copy(credentials = "other" to "sample")),
            original.copy(socks = socks.copy(credentials = "test" to "different")),
            original.copy(hev = null),
            original.copy(hev = hev.copy(tcpSeconds = 301)),
            original.copy(hev = hev.copy(udpSeconds = 61)),
            original.copy(hev = hev.copy(logLevel = "error")),
            original.copy(sharingDns = "192.0.2.4"),
        ).forEach { assertNotEquals(original, it) }
        val shared = original.copy(hev = null, sharingDns = "192.0.2.4")
        assertNotEquals(shared, shared.copy(sharingDns = "192.0.2.5"))
        assertNotEquals(shared, shared.copy(socks = socks.copy(port = 32452)))
    }

    @Test
    fun `equivalent settings keep the random listener and the active descriptor owner`() {
        val same = original.copy(
            apps = setOf("test.app", "test.client"),
            hev = VpnTunnel.Hev.parse(" 300, ,invalid ", "warn"),
            socks = socks.copy()
        )
        assertEquals(original, same)
        assertEquals(32451, same.socks?.port)
        assertEquals(0, original.coreFd(42))
        assertEquals(42, original.copy(hev = null).coreFd(42))
    }
}
