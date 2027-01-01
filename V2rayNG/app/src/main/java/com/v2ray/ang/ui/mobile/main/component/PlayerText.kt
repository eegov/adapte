package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.formatUptime
import com.v2ray.ang.ui.mobile.main.nameWithoutFlag
import com.v2ray.ang.util.CountryFlag
import kotlinx.coroutines.delay

@Composable
internal fun LoadingLine(visible: Boolean) {
    AnimatedVisibility(visible) { Themed { LinearProgressIndicator(Modifier.fillMaxWidth()) } }
}

@Composable
internal fun playerTitle(state: PlayerState): String = when (state.phase) {
    PlayerPhase.LOADING -> ""
    PlayerPhase.NO_SERVERS -> stringResource(R.string.player_no_servers)
    PlayerPhase.BLOCKED -> stringResource(R.string.player_vpn_blocked)
    PlayerPhase.NOT_SELECTED -> stringResource(R.string.player_not_selected)
    else -> state.name.ifEmpty { null }?.let { remember(it) { nameWithoutFlagIfDrawn(it) } }
        ?: if (state.missing) stringResource(R.string.toast_server_not_found_in_group) else ""
}

internal fun nameWithoutFlagIfDrawn(name: String): String =
    if (CountryFlag.countryCode(name) != null) nameWithoutFlag(name) else name

@Composable
internal fun phaseText(phase: PlayerPhase): String = when (phase) {
    PlayerPhase.LOADING -> ""
    PlayerPhase.NO_SERVERS -> stringResource(R.string.player_no_servers_hint)
    PlayerPhase.NOT_SELECTED, PlayerPhase.OFF -> stringResource(R.string.player_off)
    PlayerPhase.CONNECTING -> stringResource(R.string.player_connecting)
    PlayerPhase.CONNECTED -> stringResource(R.string.player_connected)
    PlayerPhase.OFFLINE -> stringResource(R.string.diag_offline)
    PlayerPhase.SEARCHING -> stringResource(R.string.player_searching)
    PlayerPhase.BLOCKED -> stringResource(R.string.player_choose_server)
    PlayerPhase.NO_REPLY -> stringResource(R.string.player_no_reply)
}

/** Ticks only here, so the rest of the screen is not recomposed every second. */
@Composable
internal fun uptimeText(startedAt: Long): String {
    var now by remember(startedAt) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(startedAt) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1000 - (now - startedAt).mod(1000L))
        }
    }
    return formatUptime(startedAt, now)
}
