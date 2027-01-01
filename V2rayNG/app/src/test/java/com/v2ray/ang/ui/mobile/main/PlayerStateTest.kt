package com.v2ray.ang.ui.mobile.main

import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierProbeResult
import com.v2ray.ang.dto.TierStatus
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.ProtocolColor
import com.v2ray.ang.ui.mobile.main.component.ServerTech
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PlayerStateTest {
    @Test
    fun `blocked tunnel offers Stop and selection retry even after reopening with the saved row`() {
        val state = MainUiState(isRunning = true, vpnBlocked = true, selectedGuid = "saved")
        val player = resolve(state)
        assertEquals(PlayerState(PlayerPhase.BLOCKED), player)
        assertEquals(true, player.phase.isOn && player.phase.isFailure)
        assertEquals(true, state.needsRestartFor("saved", "saved"))
        assertEquals(true, state.needsRestartFor("new", "saved"))
    }

    private val saved = PlayerProfile("Server 1", hasServers = true)
    private val running = MainUiState(
        isRunning = true, activeProfile = ActiveProfile("srv-2", "Server 2", "grp-a"),
        startedAt = 5_000, status = MainStatus.Connected
    )
    private val failed = running.tested(-1)

    private fun MainUiState.tested(millis: Long) = ConnectionTestResult(delayMillis = millis).let {
        copy(status = MainStatus.ConnectionTest(it), lastTest = it)
    }

    private fun tier(phase: TierPhase, outcome: ProbeOutcome? = null) =
        TierStatus(TierCursor(1, 1), 0, phase, outcome?.let { TierProbeResult(0, it) }, 0, false)

    private fun resolve(
        state: MainUiState, profile: PlayerProfile? = saved, mode: AutoTierMode? = AutoTierMode.AUTO,
        tier: TierStatus? = null, canReplace: Boolean = false
    ) = resolvePlayerState(state, profile, mode, tier, canReplace)

    @Test
    fun stoppedVpnTellsWhatIsMissing() {
        val off = MainUiState()
        assertEquals(PlayerPhase.LOADING, resolve(off, profile = null).phase)
        assertEquals(PlayerPhase.NO_SERVERS, resolve(off, PlayerProfile(null, false)).phase)
        assertEquals(PlayerPhase.NOT_SELECTED, resolve(off, PlayerProfile(null, true)).phase)
        assertNull(resolve(off, PlayerProfile(null, false)).mode)
        val ready = resolve(off)
        assertEquals(PlayerPhase.OFF, ready.phase)
        assertEquals("Server 1", ready.name)
        assertEquals(ModeButton.AUTO, ready.mode)
        assertNull(ready.ping)
    }

    @Test
    fun runningServerWinsOverTheSelectedOne() {
        val state = resolve(running)
        assertEquals("Server 2", state.name)
        assertEquals(5_000, state.startedAt)
        assertEquals(PlayerPing.Unknown, state.ping)
        assertEquals(PlayerPing.Measured(84), resolve(running.tested(84)).ping)
        assertEquals(PlayerPing.Testing, resolve(running.copy(status = MainStatus.Testing)).ping)
    }

    @Test
    fun groupTestDoesNotReviveADeadServer() {
        listOf(MainStatus.TestProgress("1/40"), MainStatus.Connected, MainStatus.Testing).forEach { status ->
            val state = resolve(failed.copy(status = status), mode = AutoTierMode.PINNED, canReplace = true)
            assertEquals(PlayerPhase.NO_REPLY, state.phase)
            assertEquals(ModeButton.FIND_REPLACEMENT, state.mode)
        }
        // The connection can still be checked by hand.
        assertEquals(PlayerPing.Unknown, resolve(failed).ping)
    }

    @Test
    fun selectedNameIsNotGivenToAnotherRunningServer() {
        val other = running.copy(selectedGuid = "srv-1", activeProfile = ActiveProfile("srv-2"))
        assertEquals("", resolve(other).name)
        val removed = resolve(running.copy(selectedGuid = "srv-2", activeProfile = ActiveProfile("srv-2", missing = true)))
        assertEquals("", removed.name)
        assertEquals(true, removed.missing)
        assertEquals("Server 1", resolve(running.copy(selectedGuid = "srv-2", activeProfile = ActiveProfile("srv-2"))).name)
    }

    @Test
    fun connectingCoversTheStopInsideARestart() {
        assertEquals(PlayerPhase.CONNECTING, resolve(MainUiState(isConnecting = true)).phase)
        assertEquals(PlayerPhase.CONNECTING, resolve(running.copy(isConnecting = true)).phase)
    }

    @Test
    fun connectingToAnotherServerShowsTargetNameAndFlagWhenGuidMatches() {
        val target = PlayerProfile("Helsinki 02", hasServers = true, exitCountry = "FI", guid = "srv-3")
        val switching = running.copy(selectedGuid = "srv-3", isConnecting = true)
        val resolved = resolve(switching, profile = target)
        assertEquals(PlayerPhase.CONNECTING, resolved.phase)
        assertEquals("Helsinki 02", resolved.name)
        assertEquals("FI", resolved.flagCode)

        // A stale profile from a previous selection must not override the active name before IO finishes.
        val stale = PlayerProfile("Old Server", hasServers = true, exitCountry = "DE", guid = "srv-old")
        val withStale = resolve(switching, profile = stale)
        assertEquals("Server 2", withStale.name)
    }

    @Test
    fun searchIsShownOnlyWhileFailoverActs() {
        assertEquals(PlayerPhase.SEARCHING, resolve(running, tier = tier(TierPhase.SEARCHING)).phase)
        // Between two search rounds the engine waits, but the server is still dead.
        assertEquals(PlayerPhase.SEARCHING, resolve(failed, tier = tier(TierPhase.WAITING, ProbeOutcome.TIMEOUT)).phase)
        // One failed check of ours is not a search.
        assertEquals(PlayerPhase.NO_REPLY, resolve(failed, tier = tier(TierPhase.WAITING, ProbeOutcome.OK)).phase)
        assertEquals(PlayerPhase.NO_REPLY, resolve(failed).phase)
        assertEquals(
            PlayerPhase.NO_REPLY,
            resolve(failed, mode = AutoTierMode.PINNED, tier = tier(TierPhase.WAITING, ProbeOutcome.TIMEOUT)).phase
        )
        assertEquals(PlayerPhase.OFFLINE, resolve(failed, tier = tier(TierPhase.OFFLINE)).phase)
        assertEquals(0, resolve(failed).startedAt)
    }

    @Test
    fun replacementIsOfferedOnlyWhenItWouldWork() {
        fun button(state: MainUiState, canReplace: Boolean) =
            resolve(state, mode = AutoTierMode.PINNED, canReplace = canReplace).mode
        assertEquals(ModeButton.FIND_REPLACEMENT, button(failed, canReplace = true))
        assertEquals(ModeButton.PINNED, button(failed, canReplace = false))
        assertEquals(ModeButton.PINNED, button(running, canReplace = true))
    }

    @Test
    fun inactiveFailoverIsShownOnTheButton() {
        val state = resolve(running, mode = AutoTierMode.INACTIVE_IN_MODE)
        assertEquals(ModeButton.INACTIVE, state.mode)
        assertEquals(ModeButton.INACTIVE, resolve(running, mode = AutoTierMode.INACTIVE_FOR_SERVER).mode)
        assertEquals(ModeButton.ENABLE, resolve(running, mode = AutoTierMode.OFF).mode)
    }

    @Test
    fun pingLimitsBelongToTheBetterLevel() {
        assertEquals(PingLevel.GOOD, PingLevel.of(0))
        assertEquals(PingLevel.GOOD, PingLevel.of(150))
        assertEquals(PingLevel.FAIR, PingLevel.of(151))
        assertEquals(PingLevel.FAIR, PingLevel.of(400))
        assertEquals(PingLevel.POOR, PingLevel.of(401))
        assertEquals(PingLevel.POOR, PingLevel.of(-1))
    }

    @Test
    fun uptimeDoesNotWrapAfterADay() {
        assertEquals("0:00:00", formatUptime(5_000, 5_999))
        assertEquals("0:00:00", formatUptime(5_000, 1_000))
        assertEquals("2:14:37", formatUptime(0, 8_077_000))
        assertEquals("49:00:05", formatUptime(0, 176_405_000))
    }

    @Test
    fun flagEmojiIsDroppedButANameStays() {
        assertEquals("Finland 1", nameWithoutFlag("\uD83C\uDDEB\uD83C\uDDEE Finland 1"))
        assertEquals("Finland 1", nameWithoutFlag("Finland \uD83C\uDDEB\uD83C\uDDEE 1"))
        assertEquals("\uD83C\uDDEB\uD83C\uDDEE", nameWithoutFlag("\uD83C\uDDEB\uD83C\uDDEE"))
        assertEquals("Fast", nameWithoutFlag("Fast"))
    }

    @Test
    fun coverAlwaysHasThreeBands() {
        assertNull(threeBands(emptyList<Int>()))
        assertEquals(listOf(1, 1, 1), threeBands(listOf(1)))
        assertEquals(listOf(1, 2, 1), threeBands(listOf(1, 2)))
        assertEquals(listOf(1, 2, 3), threeBands(listOf(1, 2, 3, 4)))
    }

    @Test
    fun flagCodeUsesNameFirstThenExitCountryWithoutLeakingAcrossServers() {
        val de = "\uD83C\uDDE9\uD83C\uDDEA"
        val offWithExit = resolve(MainUiState(), profile = PlayerProfile("No flag", true, exitCountry = "NL"))
        assertEquals("NL", offWithExit.flagCode)

        val offNamed = resolve(MainUiState(), profile = PlayerProfile("$de Berlin", true, exitCountry = "NL"))
        assertEquals("DE", offNamed.flagCode)

        val activeDetected = resolve(
            running.copy(activeProfile = ActiveProfile("srv-2", "No flag", "grp-a", exitCountry = "FI")),
            profile = PlayerProfile("Selected", true, exitCountry = "NL"),
        )
        assertEquals("FI", activeDetected.flagCode)

        // Selected server's exit country must never leak to a different running server.
        val otherRunning = resolve(
            running.copy(selectedGuid = "srv-1", activeProfile = ActiveProfile("srv-2", "No flag", "grp-a")),
            profile = PlayerProfile("Selected", true, exitCountry = "NL"),
        )
        assertNull(otherRunning.flagCode)

        val removed = resolve(
            running.copy(selectedGuid = "srv-2", activeProfile = ActiveProfile("srv-2", missing = true)),
            profile = PlayerProfile("Selected", true, exitCountry = "NL"),
        )
        assertNull(removed.flagCode)
    }

    @Test
    fun groupNameAndTechFollowActiveOrConnectingTargetWithoutLeaking() {
        val vless = ServerTech("VLESS", security = "REALITY", color = ProtocolColor.VLESS)
        val trojan = ServerTech("TROJAN", security = "TLS", color = ProtocolColor.TROJAN)

        val off = resolve(
            MainUiState(),
            profile = PlayerProfile("Helsinki 1", hasServers = true, groupName = "Primary", tech = vless),
        )
        assertEquals("Primary", off.groupName)
        assertEquals(vless, off.tech)

        val connected = resolve(
            running.copy(
                activeProfile = ActiveProfile("srv-2", "Frankfurt 2", "grp-a", groupName = "Reserve", tech = trojan),
            ),
            profile = PlayerProfile("Helsinki 1", hasServers = true, groupName = "Primary", tech = vless),
        )
        assertEquals("Reserve", connected.groupName)
        assertEquals(trojan, connected.tech)

        val connecting = resolve(
            running.copy(selectedGuid = "srv-3", isConnecting = true),
            profile = PlayerProfile("Helsinki 3", hasServers = true, guid = "srv-3", groupName = "Primary", tech = vless),
        )
        assertEquals("Primary", connecting.groupName)
        assertEquals(vless, connecting.tech)

        // Selected server's groupName and tech must never leak onto a different running server.
        val otherRunning = resolve(
            running.copy(selectedGuid = "srv-1", activeProfile = ActiveProfile("srv-2", "Frankfurt 2", "grp-a")),
            profile = PlayerProfile("Helsinki 1", hasServers = true, groupName = "Primary", tech = vless),
        )
        assertNull(otherRunning.groupName)
        assertNull(otherRunning.tech)

        val missingActive = resolve(
            running.copy(
                selectedGuid = "srv-2",
                activeProfile = ActiveProfile("srv-2", missing = true, groupName = "Stale", tech = trojan),
            ),
            profile = PlayerProfile("Helsinki 1", hasServers = true, groupName = "Primary", tech = vless),
        )
        assertNull(missingActive.groupName)
        assertNull(missingActive.tech)

        // Stale profile from previous selection must not leak metadata even after selectedGuid updates to active.
        val staleProfileSameSelected = resolve(
            running.copy(
                selectedGuid = "srv-2",
                activeProfile = ActiveProfile("srv-2", "No flag", "grp-a"),
            ),
            profile = PlayerProfile("Old Server", hasServers = true, exitCountry = "DE", guid = "srv-1", groupName = "Primary", tech = vless),
        )
        assertNull(staleProfileSameSelected.flagCode)
        assertNull(staleProfileSameSelected.groupName)
        assertNull(staleProfileSameSelected.tech)
    }
}
