package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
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
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.pressFeedback

/** What a row needs while the user changes the order. TalkBack cannot drag, so it gets the two moves as actions. */
internal class RowReorder(
    val handle: Modifier,
    val rowHandle: Modifier = Modifier,
    val dragging: Boolean,
    val moveUp: (() -> Unit)?,
    val moveDown: (() -> Unit)?,
)

internal enum class ServerRowState {
    NORMAL,
    SELECTED_OFF,
    CONNECTING,
    CONNECTED,
}

internal fun resolveServerRowState(
    guid: String,
    selectedGuid: String?,
    activeGuid: String?,
    isRunning: Boolean,
    isConnecting: Boolean,
    reordering: Boolean,
): ServerRowState {
    if (reordering) return ServerRowState.NORMAL
    if (isConnecting) {
        val target = selectedGuid?.ifEmpty { null } ?: activeGuid
        return if (guid == target) ServerRowState.CONNECTING else ServerRowState.NORMAL
    }
    if (isRunning) {
        val live = activeGuid?.ifEmpty { null } ?: selectedGuid
        return if (guid == live) ServerRowState.CONNECTED else ServerRowState.NORMAL
    }
    return if (guid == selectedGuid) ServerRowState.SELECTED_OFF else ServerRowState.NORMAL
}

internal val ROW_MIN_HEIGHT = 60.dp
private val GROUP_OUTER_RADIUS = 18.dp
private val GROUP_INNER_RADIUS = 6.dp
private val PILL_RADIUS = 32.dp
private val GRID_NORMAL_RADIUS = 18.dp
private val GRID_ACTIVE_RADIUS = 26.dp

/**
 * One segmented server card (Metrolist GroupedListItem pattern) supporting 1-col stack and 2-col grid.
 * Preserves identical height and spacing across off-selected, connecting, and connected pill states.
 */
@Composable
internal fun ServerRow(
    row: ServerRowUiModel,
    rowState: ServerRowState,
    index: Int,
    totalCount: Int,
    narrow: Boolean,
    isTesting: Boolean,
    autoMode: Boolean,
    cookieSpin: Boolean,
    cookieFast: Boolean,
    flash: Any?,
    reorder: RowReorder?,
    onSelect: () -> Unit,
    onCard: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val highlight = remember(row.guid) { Animatable(0f) }
    LaunchedEffect(flash) {
        if (flash != null) {
            highlight.snapTo(0.24f)
            highlight.animateTo(0f, tween(900))
        } else highlight.snapTo(0f)
    }

    val isSolid = rowState == ServerRowState.CONNECTED || rowState == ServerRowState.CONNECTING
    val isSelectedOff = rowState == ServerRowState.SELECTED_OFF
    val isSelectedSemantic = rowState != ServerRowState.NORMAL
    val dragging = reorder?.dragging == true

    val targetTopRadius = when {
        dragging -> 16.dp
        narrow -> if (isSolid) GRID_ACTIVE_RADIUS else GRID_NORMAL_RADIUS
        isSolid -> PILL_RADIUS
        index == 0 -> GROUP_OUTER_RADIUS
        else -> GROUP_INNER_RADIUS
    }
    val targetBottomRadius = when {
        dragging -> 16.dp
        narrow -> if (isSolid) GRID_ACTIVE_RADIUS else GRID_NORMAL_RADIUS
        isSolid -> PILL_RADIUS
        index == totalCount - 1 -> GROUP_OUTER_RADIUS
        else -> GROUP_INNER_RADIUS
    }
    val topRadius by animateDpAsState(targetTopRadius, AppMotion.fastSpatialSpec(), label = "RowTopR")
    val bottomRadius by animateDpAsState(targetBottomRadius, AppMotion.fastSpatialSpec(), label = "RowBotR")
    val shape = RoundedCornerShape(
        topStart = topRadius.coerceAtLeast(0.dp),
        topEnd = topRadius.coerceAtLeast(0.dp),
        bottomStart = bottomRadius.coerceAtLeast(0.dp),
        bottomEnd = bottomRadius.coerceAtLeast(0.dp),
    )

    val containerColor by animateColorAsState(
        targetValue = when {
            dragging -> scheme.surfaceContainerHigh
            rowState == ServerRowState.CONNECTED -> scheme.primary
            rowState == ServerRowState.CONNECTING -> scheme.secondaryContainer
            isSelectedOff -> scheme.surfaceContainerHigh
            else -> scheme.surfaceContainer
        },
        label = "RowBg",
    )
    val contentColor by animateColorAsState(
        targetValue = when (rowState) {
            ServerRowState.CONNECTED -> scheme.onPrimary
            ServerRowState.CONNECTING -> scheme.onSecondaryContainer
            else -> scheme.onSurface
        },
        label = "RowFg",
    )
    val border = if (isSelectedOff && !dragging) BorderStroke(1.5.dp, scheme.outlineVariant) else null

    val up = stringResource(R.string.server_move_up)
    val down = stringResource(R.string.server_move_down)
    val solidTextColor = if (isSolid) contentColor else null

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .pressFeedback(enabled = reorder == null, pressedScale = 0.985f)
            .then(if (dragging) Modifier.shadow(8.dp, shape) else Modifier),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = border,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    if (highlight.value > 0f) {
                        drawRect(scheme.primary, alpha = highlight.value)
                    }
                },
        ) {
            if (narrow) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .combinedClickable(
                            onLongClickLabel = stringResource(R.string.server_details),
                            onLongClick = onCard,
                            onClick = onSelect,
                        )
                        .semantics { selected = isSelectedSemantic }
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RowFlag(
                            row = row,
                            size = 28.dp,
                            rowState = rowState,
                            autoMode = autoMode,
                            cookieSpin = cookieSpin,
                            cookieFast = cookieFast,
                            ringColor = contentColor,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        if (rowState == ServerRowState.CONNECTING) {
                            Text(
                                text = stringResource(R.string.player_connecting),
                                color = contentColor.copy(alpha = 0.9f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            RowPing(
                                millis = row.testDelayMillis,
                                isTesting = isTesting,
                                style = MaterialTheme.typography.bodySmall,
                                solidColor = solidTextColor,
                            )
                        }
                    }
                    RowName(
                        remarks = row.remarks,
                        emphasized = isSolid || isSelectedOff,
                        color = contentColor,
                        size = 14.sp,
                        line = 18.sp,
                        maxLines = 1,
                    )
                    row.tech?.let {
                        ServerTechLine(it, narrow = true, onSolidColor = solidTextColor)
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = ROW_MIN_HEIGHT)
                        .semantics {
                            selected = isSelectedSemantic
                            if (reorder != null) {
                                customActions = listOfNotNull(
                                    reorder.moveUp?.let { CustomAccessibilityAction(up) { it(); true } },
                                    reorder.moveDown?.let { CustomAccessibilityAction(down) { it(); true } },
                                )
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (reorder != null) {
                        Box(
                            modifier = reorder.handle
                                .size(width = 44.dp, height = 56.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_drag_dots_24dp),
                                contentDescription = null,
                                tint = if (dragging) scheme.primary else scheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .then(
                                if (reorder != null) {
                                    reorder.rowHandle.semantics(mergeDescendants = true) {}
                                } else {
                                    Modifier.combinedClickable(
                                        onLongClickLabel = stringResource(R.string.server_details),
                                        onLongClick = onCard,
                                        onClick = onSelect,
                                    )
                                }
                            )
                            .heightIn(min = ROW_MIN_HEIGHT)
                            .padding(
                                start = if (reorder != null) 4.dp else 14.dp,
                                end = 4.dp,
                                top = 10.dp,
                                bottom = 10.dp,
                            ),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RowFlag(
                            row = row,
                            size = 38.dp,
                            rowState = rowState,
                            autoMode = autoMode,
                            cookieSpin = cookieSpin,
                            cookieFast = cookieFast,
                            ringColor = contentColor,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            RowName(
                                remarks = row.remarks,
                                emphasized = isSolid || isSelectedOff,
                                color = contentColor,
                                size = 15.sp,
                                line = 20.sp,
                                maxLines = 1,
                            )
                            row.tech?.let {
                                Spacer(modifier = Modifier.height(1.dp))
                                ServerTechLine(it, narrow = false, onSolidColor = solidTextColor)
                            }
                        }
                        if (reorder == null) {
                            if (rowState == ServerRowState.CONNECTING) {
                                Text(
                                    text = stringResource(R.string.player_connecting),
                                    color = contentColor.copy(alpha = 0.9f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                )
                            } else {
                                RowPing(
                                    millis = row.testDelayMillis,
                                    isTesting = isTesting,
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                    solidColor = solidTextColor,
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onCard,
                        enabled = reorder == null,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_more_vert_24dp),
                            contentDescription = stringResource(R.string.server_row_menu),
                            tint = if (isSolid) contentColor.copy(alpha = 0.85f)
                            else scheme.onSurfaceVariant.copy(alpha = if (reorder != null) 0.35f else 1f),
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowFlag(
    row: ServerRowUiModel,
    size: androidx.compose.ui.unit.Dp,
    rowState: ServerRowState,
    autoMode: Boolean,
    cookieSpin: Boolean,
    cookieFast: Boolean,
    ringColor: Color,
) {
    if (rowState == ServerRowState.CONNECTED || rowState == ServerRowState.CONNECTING) {
        CookieFlag(
            name = row.remarks,
            size = size,
            scalloped = rowState == ServerRowState.CONNECTED && autoMode,
            spin = rowState == ServerRowState.CONNECTED && cookieSpin,
            fast = rowState == ServerRowState.CONNECTED && cookieFast,
            connecting = rowState == ServerRowState.CONNECTING,
            off = false,
            flagCode = row.flagCode,
            ringColor = ringColor,
            outlineColor = ringColor,
        )
    } else {
        RoundFlag(name = row.remarks, size = size, flagCode = row.flagCode)
    }
}

@Composable
private fun RowName(
    remarks: String,
    emphasized: Boolean,
    color: Color,
    size: TextUnit,
    line: TextUnit,
    maxLines: Int,
) = Text(
    text = remember(remarks) { nameWithoutFlagIfDrawn(remarks) },
    color = color,
    fontSize = size,
    lineHeight = line,
    fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
    maxLines = maxLines,
    overflow = TextOverflow.Ellipsis,
)

/** Zero means untested; negative means no reply (rendered calmly in muted gray rather than screaming red). */
@Composable
private fun RowPing(
    millis: Long,
    isTesting: Boolean,
    style: TextStyle,
    solidColor: Color?,
) {
    val scheme = MaterialTheme.colorScheme
    if (isTesting) {
        PingDotsIndicator(color = solidColor ?: scheme.primary)
        return
    }
    if (millis == 0L) return
    val textColor = when {
        solidColor != null -> solidColor.copy(alpha = 0.86f)
        millis < 0L -> scheme.onSurfaceVariant
        else -> PingLevel.of(millis).color
    }
    Text(
        text = if (millis < 0L) stringResource(R.string.player_ping_none)
        else stringResource(R.string.server_test_delay_value, millis),
        style = style.copy(fontFeatureSettings = "tnum"),
        fontWeight = FontWeight.Medium,
        color = textColor,
        maxLines = 1,
    )
}
