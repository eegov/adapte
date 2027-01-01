package com.v2ray.ang.ui.mobile.main.component

import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.main.ActiveProfile
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.needsRestartFor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServerCardTest {
    private val profile = ProfileItem(
        configType = EConfigType.VLESS, server = "server.example", serverPort = "443", password = "secret-id",
        network = "xhttp", xhttpMode = "stream-one", security = "reality", sni = "cover.example",
        fingerPrint = "chrome", alpn = "h2", flow = "xtls-rprx-vision", publicKey = "secret-key", shortId = "secret-short",
        host = "secret-host", path = "secret-path"
    )

    /** After a failover the service runs another server than the chosen one. */
    private val switched = MainUiState(isRunning = true, selectedGuid = "chosen", activeProfile = ActiveProfile("running"))

    @Test
    fun showsSettingsWithoutAddressAndSecrets() {
        val facts = serverFacts(profile, secured = true)
        assertEquals(
            listOf("443", "cover.example", "chrome", "h2", "xtls-rprx-vision", "stream-one"), facts.map { it.value }
        )
    }

    @Test
    fun hidesWhatIsEmptyOrRepeatsTheAddress() {
        assertFalse(serverFacts(profile.copy(sni = "Server.Example"), true).any { it.label == R.string.server_lab_sni })
        val plain = ProfileItem(configType = EConfigType.SHADOWSOCKS, server = "server.example", serverPort = "8388", sni = " ")
        assertEquals(listOf("8388"), serverFacts(plain, false).map { it.value })
        assertTrue(serverFacts(ProfileItem(configType = EConfigType.POLICYGROUP, serverPort = "1"), false).isEmpty())
    }

    @Test
    fun portHoppingReplacesThePort() = assertEquals(
        listOf("20000-30000"),
        serverFacts(ProfileItem(configType = EConfigType.HYSTERIA2, serverPort = "443", portHopping = "20000-30000"), true)
            .map { it.value }
    )

    @Test
    fun mainScreenOpensTheRunningServer() {
        assertEquals("running", switched.playerServer(PlayerPhase.CONNECTED))
        assertEquals("chosen", switched.copy(isConnecting = true).playerServer(PlayerPhase.CONNECTING))
        assertEquals("chosen", MainUiState(selectedGuid = "chosen").playerServer(PlayerPhase.OFF))
        assertNull(MainUiState(isRunning = true, selectedGuid = "chosen").playerServer(PlayerPhase.CONNECTED))
        assertNull(
            switched.copy(activeProfile = ActiveProfile("running", missing = true)).playerServer(PlayerPhase.CONNECTED)
        )
        assertNull(MainUiState(selectedGuid = "gone").playerServer(PlayerPhase.NO_SERVERS))
        assertNull(MainUiState().playerServer(PlayerPhase.NOT_SELECTED))
    }

    @Test
    fun choosingTheRunningServerDoesNotRestartIt() {
        assertFalse(switched.needsRestartFor("running", storedGuid = "running"))
        assertTrue(switched.needsRestartFor("other", storedGuid = "running"))
        assertFalse(switched.needsRestartFor("chosen", storedGuid = "running"))
        assertTrue(switched.needsRestartFor("chosen", storedGuid = "chosen"))
        assertFalse(switched.copy(isConnecting = true).needsRestartFor("chosen", storedGuid = "chosen"))
        assertTrue(switched.copy(isConnecting = true).needsRestartFor("running", storedGuid = "running"))
    }

    @Test
    fun aFailoverThatIsNotShownYetStillRestarts() =
        assertTrue(switched.needsRestartFor("running", storedGuid = "next"))

    @Test
    fun choosingWhileStoppedKeepsTheOldPath() {
        assertTrue(MainUiState(selectedGuid = "chosen").needsRestartFor("other", storedGuid = "chosen"))
    }
}
