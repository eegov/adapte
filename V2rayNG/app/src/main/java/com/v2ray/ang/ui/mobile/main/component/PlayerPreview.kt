package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewParameter
import androidx.compose.ui.tooling.preview.PreviewParameterProvider
import com.v2ray.ang.ui.mobile.compose.AppTheme
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerPing
import com.v2ray.ang.ui.mobile.main.PlayerState

/** States that need a dead server, a lost network or a real failover, so they are hard to reach by hand. */
private class PlayerStates : PreviewParameterProvider<PlayerState> {
    override val values = sequenceOf(
        PlayerState(PlayerPhase.NO_SERVERS),
        PlayerState(PlayerPhase.CONNECTING, "Finland 1", mode = ModeButton.AUTO),
        PlayerState(PlayerPhase.CONNECTED, "Finland 1", ping = PlayerPing.Measured(84), mode = ModeButton.AUTO),
        PlayerState(PlayerPhase.CONNECTED, "Finland 1", ping = PlayerPing.Measured(320), mode = ModeButton.PINNED),
        PlayerState(PlayerPhase.SEARCHING, "Finland 1", mode = ModeButton.AUTO),
        PlayerState(PlayerPhase.SEARCHING, "Finland 1", ping = PlayerPing.Unknown, mode = ModeButton.AUTO),
        PlayerState(PlayerPhase.SEARCHING, "Finland 1", ping = PlayerPing.Testing, mode = ModeButton.AUTO),
        PlayerState(PlayerPhase.OFFLINE, "Finland 1", mode = ModeButton.AUTO),
        PlayerState(PlayerPhase.NO_REPLY, "Finland 1", mode = ModeButton.FIND_REPLACEMENT),
        PlayerState(
            PlayerPhase.CONNECTED, "A server with a very long name that never fits into a single line 1",
            ping = PlayerPing.Testing, mode = ModeButton.INACTIVE
        )
    )
}

@Preview(widthDp = 360, heightDp = 780)
@Composable
private fun PlayerPreview(@PreviewParameter(PlayerStates::class) state: PlayerState) = AppTheme(darkTheme = true) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        PlayerScreen(state, hint = null, isLoading = false, onAction = {}, onMenu = {}, onAdd = {}, onOpenList = {})
    }
}
