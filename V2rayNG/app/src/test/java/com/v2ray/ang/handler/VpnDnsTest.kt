package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class VpnDnsTest {
    private val ipv6 = "2001:db8::53"
    private val ipv4 = "192.0.2.53"

    private fun checkServers(value: String, enabled: Boolean, expected: List<String>) {
        val settings = mutableMapOf(AppConfig.PREF_VPN_DNS to value)
        MmkvTestStorage.resetAndBind(settingsValues = settings)
        assertEquals(expected, SettingsManager.getVpnDnsServers(enabled))
        assertEquals(value, settings[AppConfig.PREF_VPN_DNS])
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun mixedListPreservesOrderAndTrimsSpaces(enabled: Boolean) {
        checkServers(" $ipv6,  $ipv4, bad ", enabled, if (enabled) listOf(ipv6, ipv4) else listOf(ipv4))
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun ipv6Only(enabled: Boolean) {
        checkServers(ipv6, enabled, listOf(if (enabled) ipv6 else AppConfig.DNS_VPN))
    }

    @Test
    fun blank() = checkServers("", false, listOf(AppConfig.DNS_VPN))

    @Test
    fun invalid() = checkServers("invalid, dns.example,  ", true, listOf(AppConfig.DNS_VPN))
}
