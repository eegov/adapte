package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color

/** What a row needs while the user changes the order. TalkBack cannot drag, so it gets the two moves as actions. */
internal class RowReorder(val handle: Modifier, val dragging: Boolean, val moveUp: (() -> Unit)?, val moveDown: (() -> Unit)?)

/** One server: flag, name, latency. A tap selects it, a long press opens its actions. */
@Composable
internal fun ServerRow(
    row: ServerRowUiModel,
    isSelected: Boolean,
    narrow: Boolean,
    flash: Any?,
    reorder: RowReorder?,
    onSelect: () -> Unit,
    onMore: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val highlight = remember(row.guid) { Animatable(0f) }
    LaunchedEffect(flash) {
        if (flash != null) {
            highlight.snapTo(0.24f)
            highlight.animateTo(0f, tween(900))
        } else highlight.snapTo(0f)
    }
    val up = stringResource(R.string.server_move_up)
    val down = stringResource(R.string.server_move_down)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = if (isSelected) scheme.surfaceContainerHighest else scheme.surface,
        shadowElevation = if (reorder?.dragging == true) 4.dp else 0.dp
    ) {
        Row(
            Modifier
                .background(scheme.primary.copy(alpha = highlight.value))
                .then(
                    // While the order changes, a miss next to the handle must not start the VPN.
                    if (reorder != null) Modifier.semantics(mergeDescendants = true) {} else Modifier.combinedClickable(
                        onLongClickLabel = stringResource(R.string.server_actions),
                        onLongClick = onMore,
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
                .heightIn(min = 60.dp)
                .padding(start = if (narrow) 10.dp else 16.dp, end = if (narrow) 10.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RoundFlag(row.remarks, 32.dp)
            Column(Modifier.weight(1f)) {
                Text(
                    remember(row.remarks) { nameWithoutFlagIfDrawn(row.remarks) },
                    fontSize = if (narrow) 15.sp else 17.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (narrow) RowPing(row.testDelayMillis)
            }
            if (reorder != null) {
                Icon(
                    painterResource(R.drawable.ic_drag_handle_24dp),
                    contentDescription = null,
                    modifier = reorder.handle.size(48.dp).padding(12.dp)
                )
            } else if (!narrow) RowPing(row.testDelayMillis)
        }
    }
}

/** Zero means that the server was never checked. */
@Composable
private fun RowPing(millis: Long) {
    if (millis == 0L) return
    Text(
        if (millis < 0) stringResource(R.string.player_ping_none)
        else stringResource(R.string.server_test_delay_value, millis),
        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Medium,
        color = PingLevel.of(millis).color,
        maxLines = 1
    )
}
