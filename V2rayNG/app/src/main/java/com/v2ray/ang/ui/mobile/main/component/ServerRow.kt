package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.live
import com.v2ray.ang.ui.mobile.compose.pressFeedback

/** What a row needs while the user changes the order. TalkBack cannot drag, so it gets the two moves as actions. */
internal class RowReorder(val handle: Modifier, val dragging: Boolean, val moveUp: (() -> Unit)?, val moveDown: (() -> Unit)?)

internal val ROW_MIN_HEIGHT = 60.dp
private val ROW_SHAPE = RoundedCornerShape(20.dp)

/** One server: flag, name, protocol, latency. A tap selects it, a long press opens its card. */
@Composable
internal fun ServerRow(
    row: ServerRowUiModel,
    isSelected: Boolean,
    narrow: Boolean,
    flash: Any?,
    reorder: RowReorder?,
    onSelect: () -> Unit,
    onCard: () -> Unit
) {
    val colors = LocalLiveColors.current
    val highlight = remember(row.guid) { Animatable(0f) }
    LaunchedEffect(flash) {
        if (flash != null) {
            highlight.snapTo(0.24f)
            highlight.animateTo(0f, tween(900))
        } else highlight.snapTo(0f)
    }
    val up = stringResource(R.string.server_move_up)
    val down = stringResource(R.string.server_move_down)
    val dragging = reorder?.dragging == true
    Box(
        Modifier
            .fillMaxWidth()
            .pressFeedback(enabled = reorder == null)
            .then(if (dragging) Modifier.shadow(4.dp, ROW_SHAPE) else Modifier)
            .clip(ROW_SHAPE)
            .drawBehind {
                if (isSelected) drawRect(colors[{ surfaceContainerHighest }])
                else if (dragging) drawRect(colors[{ surface }])
                if (highlight.value > 0f) drawRect(colors[{ primary }], alpha = highlight.value)
            }
    ) {
        Row(
            Modifier
                .then(
                    // While the order changes, a miss next to the handle must not start the VPN.
                    if (reorder != null) Modifier.semantics(mergeDescendants = true) {} else Modifier.combinedClickable(
                        onLongClickLabel = stringResource(R.string.server_details),
                        onLongClick = onCard,
                        onClick = onSelect
                    )
                )
                .semantics {
                    selected = isSelected
                    if (reorder != null) customActions = listOfNotNull(
                        reorder.moveUp?.let { CustomAccessibilityAction(up) { it(); true } },
                        reorder.moveDown?.let { CustomAccessibilityAction(down) { it(); true } }
                    )
                }
                .heightIn(min = ROW_MIN_HEIGHT)
                .padding(horizontal = if (narrow) 10.dp else 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (narrow) {
                // Half of the screen is too narrow for the protocol next to the flag, so it goes under both.
                Column(Modifier.weight(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        RoundFlag(row.remarks, 32.dp, flagCode = row.flagCode)
                        Column(Modifier.weight(1f)) {
                            RowName(row.remarks, isSelected, 15.sp, 19.sp)
                            RowPing(row.testDelayMillis, MaterialTheme.typography.bodySmall)
                        }
                    }
                    row.tech?.let { ServerTechLine(it, narrow = true, Modifier.padding(top = 2.dp)) }
                }
            } else {
                RoundFlag(row.remarks, 32.dp, flagCode = row.flagCode)
                Column(Modifier.weight(1f)) {
                    RowName(row.remarks, isSelected, 17.sp, 22.sp)
                    row.tech?.let { ServerTechLine(it, narrow = false) }
                }
            }
            if (reorder != null) {
                Icon(
                    painterResource(R.drawable.ic_drag_handle_24dp),
                    tint = live { onSurfaceVariant },
                    contentDescription = null,
                    modifier = reorder.handle.size(48.dp).padding(12.dp)
                )
            } else if (!narrow) RowPing(row.testDelayMillis, MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun RowName(remarks: String, selected: Boolean, size: TextUnit, line: TextUnit) = Text(
    remember(remarks) { nameWithoutFlagIfDrawn(remarks) },
    color = live { onSurface },
    fontSize = size,
    lineHeight = line,
    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
    maxLines = 2,
    overflow = TextOverflow.Ellipsis
)

/** Zero means that the server was never checked. */
@Composable
private fun RowPing(millis: Long, style: TextStyle) {
    if (millis == 0L) return
    Text(
        if (millis < 0) stringResource(R.string.player_ping_none)
        else stringResource(R.string.server_test_delay_value, millis),
        style = style.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Medium,
        color = PingLevel.of(millis).color,
        maxLines = 1
    )
}
