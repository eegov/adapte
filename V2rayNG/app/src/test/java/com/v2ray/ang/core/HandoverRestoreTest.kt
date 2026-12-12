package com.v2ray.ang.core

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.BrowserDialerMode
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HandoverRestoreTest {
    private val profile = ProfileItem(configType = EConfigType.VLESS, server = "edge.example")
    private val previous = CoreServiceManager.RunningVpn("a", profile, "{}")

    @Test
    fun `restore requires the same selection and unmodified profile`() {
        assertTrue(previous.canRestore("a", profile.copy()))
        assertFalse(previous.canRestore("b", profile))
        assertFalse(previous.canRestore("a", null))
        assertFalse(previous.canRestore("a", profile.copy(server = "other.example")))
    }

    @Test
    fun `a saved config cannot restart a separate browser dialer`() {
        for (mode in BrowserDialerMode.entries) {
            val browser = profile.copy(browserDialerMode = mode.value)
            assertFalse(CoreServiceManager.RunningVpn("a", browser, "{}").canRestore("a", browser))
        }
    }
}
