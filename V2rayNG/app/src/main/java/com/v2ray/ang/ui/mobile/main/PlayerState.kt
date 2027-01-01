package com.v2ray.ang.ui.mobile.main

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierStatus
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.ui.mobile.main.component.ServerTech

/** What the main screen says about the connection. Every phase has its own text, so none depends on color. */
enum class PlayerPhase {
    /** Storage has not answered yet. */
    LOADING,
    NO_SERVERS,
    NOT_SELECTED,
    OFF,
    CONNECTING,
    CONNECTED,
    OFFLINE,
    BLOCKED,

    /** Auto failover is looking for another server right now or will retry by itself. */
    SEARCHING,

    /** The running server does not answer and nothing will replace it. */
    NO_REPLY;

    /** The VPN is on, whether or not traffic passes. */
    val isOn: Boolean get() = this == CONNECTED || this == OFFLINE || this == SEARCHING || this == NO_REPLY || this == BLOCKED
    val isFailure: Boolean get() = this == OFFLINE || this == SEARCHING || this == NO_REPLY || this == BLOCKED
}

/** The button next to the server name. */
enum class ModeButton { ENABLE, INACTIVE, AUTO, PINNED, FIND_REPLACEMENT }

/** Latency of the running server as the main screen shows it. */
sealed interface PlayerPing {
    data object Unknown : PlayerPing
    data object Testing : PlayerPing
    data class Measured(val millis: Long) : PlayerPing
}

/** Stored facts about the selected server that the UI state does not carry. */
data class PlayerProfile(
    val name: String?,
    val hasServers: Boolean,
    val exitCountry: String? = null,
    val guid: String? = null,
    val groupName: String? = null,
    val tech: ServerTech? = null,
)

data class PlayerState(
    val phase: PlayerPhase,
    /** Empty while the name of the running server is being read. */
    val name: String = "",
    /** The running server is no longer in the storage. */
    val missing: Boolean = false,
    val startedAt: Long = 0,
    val ping: PlayerPing? = null,
    val mode: ModeButton? = null,
    val flagCode: String? = null,
    val groupName: String? = null,
    val tech: ServerTech? = null,
)

/**
 * @param profile null until the storage was read for the first time.
 * @param tier the latest daemon reply of this visit; an older one must not be passed.
 * @param canReplacePinned auto failover would act for the running server if it were not pinned.
 */
internal fun resolvePlayerState(
    state: MainUiState,
    profile: PlayerProfile?,
    mode: AutoTierMode?,
    tier: TierStatus?,
    canReplacePinned: Boolean
): PlayerState {
    if (state.vpnBlocked) return PlayerState(PlayerPhase.BLOCKED)
    val status = state.status
    val lastTest = state.lastTest
    val failed = lastTest != null && lastTest.delayMillis < 0
    val active = state.activeProfile
    val phase = when {
        state.isConnecting -> PlayerPhase.CONNECTING
        !state.isRunning -> when {
            profile == null -> PlayerPhase.LOADING
            !profile.hasServers -> PlayerPhase.NO_SERVERS
            profile.name == null -> PlayerPhase.NOT_SELECTED
            else -> PlayerPhase.OFF
        }
        tier?.phase == TierPhase.OFFLINE -> PlayerPhase.OFFLINE
        mode == AutoTierMode.AUTO && (tier?.phase == TierPhase.SEARCHING || failed && tier.probeFailed()) ->
            PlayerPhase.SEARCHING
        failed -> PlayerPhase.NO_REPLY
        else -> PlayerPhase.CONNECTED
    }
    val button = when (mode) {
        null -> null
        AutoTierMode.OFF -> ModeButton.ENABLE
        AutoTierMode.INACTIVE_FOR_SERVER, AutoTierMode.INACTIVE_IN_MODE -> ModeButton.INACTIVE
        AutoTierMode.AUTO -> ModeButton.AUTO
        AutoTierMode.PINNED ->
            if (phase == PlayerPhase.NO_REPLY && canReplacePinned) ModeButton.FIND_REPLACEMENT else ModeButton.PINNED
    }.takeUnless { phase == PlayerPhase.LOADING || phase == PlayerPhase.NO_SERVERS || phase == PlayerPhase.NOT_SELECTED }
    val profileMatchesSelected = profile?.guid == null || profile.guid == state.selectedGuid
    val sameSelected = profileMatchesSelected &&
        (active == null || (!active.missing && active.guid == state.selectedGuid))
    val connectingTarget = state.isConnecting &&
        !state.selectedGuid.isNullOrEmpty() &&
        profile?.name != null &&
        profileMatchesSelected
    val resolvedName = if (connectingTarget) {
        profile.name.orEmpty()
    } else {
        active?.name?.ifEmpty { null }
            ?: profile?.name?.takeIf { sameSelected }.orEmpty()
    }
    val resolvedExitCountry = if (connectingTarget) {
        profile.exitCountry
    } else {
        active?.exitCountry
            ?: profile?.exitCountry?.takeIf { sameSelected }
    }
    val resolvedGroupName = if (connectingTarget) {
        profile.groupName
    } else {
        active?.groupName?.ifEmpty { null }
            ?: profile?.groupName?.takeIf { sameSelected }
    }
    val resolvedTech = if (connectingTarget) {
        profile.tech
    } else {
        active?.tech ?: profile?.tech?.takeIf { sameSelected }
    }
    val hideMeta = phase == PlayerPhase.LOADING || phase == PlayerPhase.NO_SERVERS ||
        phase == PlayerPhase.NOT_SELECTED || (!connectingTarget && active?.missing == true)
    val resolvedFlagCode = if (hideMeta) {
        null
    } else {
        ExitCountryStore.resolveFlagCode(resolvedName, resolvedExitCountry)
    }
    return PlayerState(
        phase = phase,
        // Never the selected name instead of another running server: traffic does not go through the selected one.
        name = resolvedName,
        missing = active?.missing == true,
        startedAt = if (phase == PlayerPhase.CONNECTED) state.startedAt else 0,
        ping = when {
            !phase.isOn -> null
            status == MainStatus.Testing -> PlayerPing.Testing
            phase == PlayerPhase.CONNECTED && lastTest != null -> PlayerPing.Measured(lastTest.delayMillis)
            else -> PlayerPing.Unknown
        },
        mode = button,
        flagCode = resolvedFlagCode,
        groupName = if (hideMeta) null else resolvedGroupName?.takeIf { it.isNotBlank() },
        tech = if (hideMeta) null else resolvedTech,
    )
}

private fun TierStatus?.probeFailed() = this?.lastProbe?.let { it.outcome != ProbeOutcome.OK } == true

/** Hours are not padded and never wrap: 2:14:37, 49:00:05. */
internal fun formatUptime(startedAt: Long, now: Long): String {
    val seconds = ((now - startedAt) / 1000).coerceAtLeast(0)
    fun pad(value: Long) = value.toString().padStart(2, '0')
    return "${seconds / 3600}:${pad(seconds / 60 % 60)}:${pad(seconds % 60)}"
}

private val flagEmoji = Regex("[\\x{1F1E6}-\\x{1F1FF}]{2}")

/** The flag is drawn next to the name, so the emoji would repeat it. A name that is only a flag stays. */
internal fun nameWithoutFlag(name: String): String =
    flagEmoji.replaceFirst(name, " ").replace(Regex("\\s+"), " ").trim().ifEmpty { name }

/** Two colors repeat the first one, like a flag with a band in the middle. */
internal fun <T> threeBands(colors: List<T>): List<T>? = when (colors.size) {
    0 -> null
    1 -> listOf(colors[0], colors[0], colors[0])
    2 -> listOf(colors[0], colors[1], colors[0])
    else -> colors.take(3)
}
