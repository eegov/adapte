package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.live
import com.v2ray.ang.ui.mobile.compose.liveBackground
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState

private val CAPSULE_RADIUS = 38.dp
private val CAPSULE_START = 14.dp
private val CAPSULE_FLAG = 48.dp

/** The large flag shrinks to this side and fits inside the ring, because its shape leaves a small margin. */
internal val CAPSULE_FLAG_FACE = 44.dp

/** From the start edge of the capsule to the middle of its flag. */
internal val CAPSULE_FLAG_INSET = CAPSULE_START + CAPSULE_FLAG / 2

/**
 * The main screen folded into one line under the server list. A long press finds the server in the list.
 * Its body grows out of the main button, which has the same color, and carries everything written on it.
 */
@Composable
internal fun ConnectionCapsule(
    state: PlayerState,
    sheet: ListSheetState,
    onAction: (MainAction) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalLiveColors.current
    // The second tap of a double tap on "Servers" lands here and must not switch the VPN.
    val whenOpen: (() -> Unit) -> Unit = { if (sheet.value > 0.9f) it() }
    Row(
        modifier
            .fillMaxWidth()
            .track(sheet) { capsule = it }
            .pressFeedback(pressedScale = 0.98f)
            .drawBehind {
                val body = if (sheet.capsule.isEmpty) Rect(Offset.Zero, size)
                else sheet.body.translate(-sheet.capsule.topLeft)
                val corner = lerp(mainButtonRadius(state.phase.isOn), CAPSULE_RADIUS, sheet.fold.coerceIn(0f, 1f))
                val radius = minOf(corner.toPx(), body.height / 2)
                drawRoundRect(colors[{ primary }], body.topLeft, body.size, CornerRadius(radius), alpha = sheet.bodyAlpha)
            }
            .graphicsLayer {
                compositingStrategy = CompositingStrategy.ModulateAlpha
                alpha = sheet.capsuleAlpha
                val shift = sheet.body.center - sheet.capsule.center
                translationX = shift.x
                translationY = shift.y
                scaleX = sheet.bodyZoom
                scaleY = sheet.bodyZoom
            }
            .heightIn(min = 76.dp)
            .padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier
                .weight(1f)
                .clip(RoundedCornerShape(CAPSULE_RADIUS))
                .combinedClickable(
                    onClickLabel = stringResource(R.string.player_collapse_list),
                    onLongClickLabel = stringResource(R.string.title_locate_selected_config),
                    onLongClick = { whenOpen { onAction(MainAction.LocateSelectedServer) } },
                    onClick = { whenOpen(onOpen) }
                )
                .heightIn(min = 76.dp)
                .padding(start = CAPSULE_START, end = 14.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    // The ring is the place the large flag flies to, so it is there before the flag.
                    .drawWithContent {
                        drawContent()
                        val line = 3.dp.toPx()
                        drawCircle(colors[{ onPrimary }], (size.minDimension - line) / 2, style = Stroke(line))
                    }
            ) {
                RoundFlag(
                    state.name, CAPSULE_FLAG, Modifier.graphicsLayer { alpha = sheet.capsuleFlagAlpha }, state.flagCode
                )
            }
            Column {
                Text(
                    playerTitle(state),
                    color = live { onPrimary },
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (state.startedAt > 0) uptimeText(state.startedAt) else phaseText(state.phase),
                    color = live { onPrimary },
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        val stops = state.phase.isOn || state.phase == PlayerPhase.CONNECTING
        if (stops || state.phase == PlayerPhase.OFF) {
            IconButton(
                onClick = {
                    whenOpen {
                        onAction(
                            if (state.phase == PlayerPhase.CONNECTING) MainAction.CancelConnecting
                            else MainAction.ToggleService
                        )
                    }
                },
                modifier = Modifier
                    .pressFeedback(pressedScale = 0.9f)
                    .size(52.dp)
                    .clip(CircleShape)
                    .liveBackground(colors) { onPrimary }
            ) {
                Icon(
                    painterResource(R.drawable.ic_power_24dp),
                    live { primary },
                    stringResource(if (stops) R.string.player_disconnect else R.string.player_connect)
                )
            }
        }
    }
}
