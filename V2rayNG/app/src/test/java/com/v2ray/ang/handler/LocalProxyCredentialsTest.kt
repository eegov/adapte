package com.v2ray.ang.handler

import com.v2ray.ang.AppConfig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever

class LocalProxyCredentialsTest {
    @Test
    fun `a fresh install creates one pair shared by subsequent processes`() {
        val settings = mutableMapOf<String, String>()
        MmkvTestStorage.resetAndBind(settingsValues = settings)
        LocalProxyCredentials.initialize()
        val first = requireNotNull(LocalProxyCredentials.current())
        assertTrue(first.username.matches(Regex("[a-f0-9]{8}")))
        assertTrue(first.password.matches(Regex("[a-f0-9]{32}")))
        assertFalse(first.toString().contains(first.password))
        val initial = settings.toMap()
        LocalProxyCredentials.initialize()
        assertEquals(initial, settings)
        val next = LocalProxyCredentials.generate()
        assertTrue(LocalProxyCredentials.update(next))
        assertNotEquals(first.username, next.username)
        assertNotEquals(first.password, next.password)
        assertEquals(next.username, SettingsManager.getSocksUsername())
        assertEquals(next.password, SettingsManager.getSocksPassword())
    }

    @Test
    fun `upgrades keep anonymous proxies and explicit or incomplete settings`() {
        for (old in listOf(
            mapOf(AppConfig.PREF_SOCKS_PORT to "10808"),
            mapOf(AppConfig.PREF_MODE to "VPN"),
            mapOf(AppConfig.PREF_SOCKS_USERNAME to ""),
            mapOf(AppConfig.PREF_SOCKS_PASSWORD to "preserved"),
            mapOf(AppConfig.PREF_SOCKS_USERNAME to "user", AppConfig.PREF_SOCKS_PASSWORD to "saved"),
        )) {
            val settings = old.toMutableMap()
            MmkvTestStorage.resetAndBind(settingsValues = settings)
            LocalProxyCredentials.initialize()
            assertEquals(old, settings)
        }
    }

    @Test
    fun `failed second write preserves the previous pair`() {
        val settings = mutableMapOf(AppConfig.PREF_SOCKS_USERNAME to "user", AppConfig.PREF_SOCKS_PASSWORD to "saved")
        val before = settings.toMap()
        MmkvTestStorage.resetAndBind(settingsValues = settings)
        failPassword()
        assertFalse(LocalProxyCredentials.update(LocalProxyCredentials.generate()))
        assertEquals(before, settings)
    }

    @Test
    fun `incomplete edits are rejected and clearing both fields is explicit`() {
        MmkvTestStorage.resetAndBind()
        LocalProxyCredentials.initialize()
        assertThrows(IllegalArgumentException::class.java) {
            LocalProxyCredentials.update(LocalProxyCredentials("user", ""))
        }
        assertNotNull(LocalProxyCredentials.current())
        assertTrue(LocalProxyCredentials.update(LocalProxyCredentials("", "")))
        LocalProxyCredentials.initialize()
        assertNull(LocalProxyCredentials.current())
    }

    @Test
    fun `failed first setup cannot open an anonymous listener and is retried`() {
        val settings = mutableMapOf<String, String>()
        MmkvTestStorage.resetAndBind(settingsValues = settings)
        failPassword()
        assertThrows(IllegalStateException::class.java) { LocalProxyCredentials.initialize() }
        assertFalse(AppConfig.PREF_SOCKS_USERNAME in settings)
        MmkvTestStorage.resetAndBind(settingsValues = settings)
        LocalProxyCredentials.initialize()
        assertNotNull(LocalProxyCredentials.current())
    }

    private fun failPassword() {
        doReturn(false).whenever(MmkvTestStorage.settings).encode(eq(AppConfig.PREF_SOCKS_PASSWORD), any<String>())
    }
}
