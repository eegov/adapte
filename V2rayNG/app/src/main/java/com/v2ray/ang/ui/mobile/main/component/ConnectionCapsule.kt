package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState

/** The main screen folded into one line under the server list. A long press finds the server in the list. */
@Composable
internal fun ConnectionCapsule(
    state: PlayerState,
    onAction: (MainAction) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(38.dp)
    Surface(modifier.fillMaxWidth(), shape = shape, color = colors.primary, shadowElevation = 3.dp) {
        Row(
            Modifier.heightIn(min = 76.dp).padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(shape)
                    .combinedClickable(
                        onClickLabel = stringResource(R.string.player_collapse_list),
                        onLongClickLabel = stringResource(R.string.title_locate_selected_config),
                        onLongClick = { onAction(MainAction.LocateSelectedServer) },
                        onClick = onOpen
                    )
                    .heightIn(min = 76.dp)
                    .padding(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundFlag(state.name, 48.dp, Modifier.border(3.dp, colors.onPrimary, CircleShape))
                Column {
                    Text(
                        playerTitle(state),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        if (state.startedAt > 0) uptimeText(state.startedAt) else phaseText(state.phase),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val stops = state.phase.isOn || state.phase == PlayerPhase.CONNECTING
            if (stops || state.phase == PlayerPhase.OFF) {
                FilledIconButton(
                    onClick = {
                        onAction(
                            if (state.phase == PlayerPhase.CONNECTING) MainAction.CancelConnecting
                            else MainAction.ToggleService
                        )
                    },
                    modifier = Modifier.size(52.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = colors.onPrimary, contentColor = colors.primary
                    )
                ) {
                    Icon(
                        painterResource(R.drawable.ic_power_24dp),
                        stringResource(if (stops) R.string.player_disconnect else R.string.player_connect)
                    )
                }
            }
        }
    }
}
