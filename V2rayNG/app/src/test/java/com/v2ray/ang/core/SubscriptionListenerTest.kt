package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SubscriptionListenerTest {
    private val listener = """{"protocol":"socks","tag":"socks","port":19876}"""
    private fun port(vararg inbounds: String) =
        SubscriptionListener.port("""{"inbounds":[${inbounds.joinToString()}]}""")

    @Test
    fun `a stopped native loop alone never authorizes a direct connection`() {
        fun stopped(
            registered: Boolean = false, vpn: Boolean = false, content: String? = null, port: Int? = null,
        ) = SubscriptionListener.Session(false, false, registered, vpn, content, port).route()

        assertEquals(0, stopped())
        assertNull(stopped(registered = true))
        assertNull(stopped(vpn = true))
        assertNull(stopped(content = listener))
        assertNull(stopped(port = 19876))
        assertNull(SubscriptionListener.Session(false, true, false, false, null, null).route())
        assertNull(SubscriptionListener.Session(true, false, false, false, null, null).route())
    }

    @Test
    fun `VPN and proxy only use their published listeners or block the update`() {
        val config = """{"inbounds":[$listener]}"""
        fun active(vpn: Boolean, content: String?, port: Int?) =
            SubscriptionListener.Session(true, true, true, vpn, content, port).route()

        assertEquals(19876, active(true, config, null))
        assertEquals(10808, active(false, null, 10808))
        assertNull(active(true, null, 10808))
        assertNull(active(true, """{"inbounds":[]}""", null))
        assertNull(active(false, config, null))
        assertNull(active(false, null, 0))
        assertNull(active(false, null, null))
    }

    @Test
    fun `only the configured local listener may receive an update`() {
        assertEquals(19876, port(listener))
        assertEquals(19876, port(listener.dropLast(1) + ""","listen":"127.0.0.1"}"""))
        assertNull(port(listener.dropLast(1) + ""","listen":"192.0.2.1"}"""))
        assertNull(port())
        assertNull(port(listener, listener))
        assertNull(port(listener.replace("19876", "0")))
        assertNull(port(listener.replace("19876", "99999")))
        assertNull(port(listener.replace("socks", "tun")))
        assertNull(port("""{"protocol":"http","tag":"auto-tier-probe","port":19000}"""))
    }
}
