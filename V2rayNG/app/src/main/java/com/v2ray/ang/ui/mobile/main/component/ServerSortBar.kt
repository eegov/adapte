package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.AdapteDropdownMenu
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.main.ServerSortMode

@StringRes
internal fun sortModeLabelRes(mode: ServerSortMode): Int = when (mode) {
    ServerSortMode.DEFAULT -> R.string.sort_default
    ServerSortMode.LATENCY -> R.string.by_latency
    ServerSortMode.NAME -> R.string.sort_name
    ServerSortMode.COUNTRY -> R.string.sort_country
}

internal enum class SortBarPingState {
    HIDDEN,
    DISABLED,
    IDLE,
    TESTING,
}

internal fun resolveSortBarPingState(
    reordering: Boolean,
    hasServers: Boolean,
    isTestingGroup: Boolean,
): SortBarPingState = when {
    reordering -> SortBarPingState.HIDDEN
    isTestingGroup -> SortBarPingState.TESTING
    hasServers -> SortBarPingState.IDLE
    else -> SortBarPingState.DISABLED
}

/**
 * In-scroll Metrolist-style sort split button and group action buttons directly above server rows.
 */
@Composable
internal fun ServerSortBar(
    sortMode: ServerSortMode,
    sortReversed: Boolean,
    reordering: Boolean,
    canReorder: Boolean,
    onSelectSortMode: (ServerSortMode) -> Unit,
    onToggleSortDirection: () -> Unit,
    onToggleReorder: () -> Unit,
    showSearchButton: Boolean = false,
    onOpenSearch: (() -> Unit)? = null,
    pingState: SortBarPingState = SortBarPingState.HIDDEN,
    onPingGroup: (() -> Unit)? = null,
    onCancelPing: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var menuExpanded by remember { mutableStateOf(false) }

    val canFlipDirection = sortMode != ServerSortMode.DEFAULT && !reordering
    val leadEnabled = !reordering
    val reorderEnabled = reordering || canReorder

    val arrowRotation by animateFloatAsState(
        targetValue = if (sortReversed && canFlipDirection) 180f else 0f,
        animationSpec = AppMotion.fastSpatialSpec(),
        label = "SortArrowFlip",
    )

    val reorderBg by animateColorAsState(
        targetValue = when {
            reordering -> scheme.primary
            reorderEnabled -> scheme.secondaryContainer
            else -> scheme.surfaceContainer
        },
        label = "ReorderBg",
    )
    val reorderFg by animateColorAsState(
        targetValue = when {
            reordering -> scheme.onPrimary
            reorderEnabled -> scheme.onSecondaryContainer
            else -> scheme.onSurfaceVariant.copy(alpha = 0.55f)
        },
        label = "ReorderFg",
    )

    val leadShape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp, topEnd = 5.dp, bottomEnd = 5.dp)
    val trailShape = RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp, topEnd = 22.dp, bottomEnd = 22.dp)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.weight(1f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.5.dp)) {
                Surface(
                    shape = leadShape,
                    color = if (leadEnabled) scheme.secondaryContainer else scheme.surfaceContainer,
                    contentColor = if (leadEnabled) scheme.onSecondaryContainer else scheme.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(min = 44.dp)
                        .pressFeedback(enabled = leadEnabled, pressedScale = 0.96f),
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clickable(
                                enabled = leadEnabled,
                                role = Role.DropdownList,
                                onClickLabel = stringResource(R.string.sort_menu_label),
                            ) { menuExpanded = true }
                            .padding(start = 16.dp, end = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(sortModeLabelRes(sortMode)),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                val flipDesc = stringResource(R.string.sort_flip_direction)
                Surface(
                    shape = trailShape,
                    color = if (canFlipDirection) scheme.secondaryContainer else scheme.surfaceContainer,
                    contentColor = if (canFlipDirection) scheme.onSecondaryContainer else scheme.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .widthIn(min = 44.dp)
                        .pressFeedback(enabled = canFlipDirection, pressedScale = 0.94f),
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .widthIn(min = 44.dp)
                            .clickable(
                                enabled = canFlipDirection,
                                role = Role.Button,
                                onClickLabel = flipDesc,
                                onClick = onToggleSortDirection,
                            )
                            .semantics { contentDescription = flipDesc },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_expand_more_24dp),
                            contentDescription = null,
                            modifier = Modifier
                                .size(20.dp)
                                .graphicsLayer { rotationZ = arrowRotation },
                        )
                    }
                }
            }

            AdapteDropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
            ) {
                ServerSortMode.entries.forEach { option ->
                    val isSelected = option == sortMode
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = stringResource(sortModeLabelRes(option)),
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) scheme.primary else scheme.onSurface,
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    painter = painterResource(R.drawable.ic_action_done),
                                    contentDescription = null,
                                    tint = scheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        } else null,
                        modifier = Modifier.semantics {
                            role = Role.RadioButton
                            selected = isSelected
                        },
                        onClick = {
                            menuExpanded = false
                            onSelectSortMode(option)
                        },
                    )
                }
            }
        }

        SortBarActionButtons(
            reordering = reordering,
            reorderEnabled = reorderEnabled,
            reorderBg = reorderBg,
            reorderFg = reorderFg,
            onToggleReorder = onToggleReorder,
            showSearchButton = showSearchButton,
            onOpenSearch = onOpenSearch,
            pingState = pingState,
            onPingGroup = onPingGroup,
            onCancelPing = onCancelPing,
        )
    }
}

@Composable
private fun SortBarActionButtons(
    reordering: Boolean,
    reorderEnabled: Boolean,
    reorderBg: Color,
    reorderFg: Color,
    onToggleReorder: () -> Unit,
    showSearchButton: Boolean,
    onOpenSearch: (() -> Unit)?,
    pingState: SortBarPingState,
    onPingGroup: (() -> Unit)?,
    onCancelPing: (() -> Unit)?,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reordering) {
            SortBarSaveReorderButton(
                enabled = reorderEnabled,
                containerColor = reorderBg,
                contentColor = reorderFg,
                onClick = onToggleReorder,
            )
            return@Row
        }
        SortBarIdleActionButtons(
            reorderEnabled = reorderEnabled,
            reorderBg = reorderBg,
            reorderFg = reorderFg,
            onToggleReorder = onToggleReorder,
            onOpenSearch = onOpenSearch.takeIf { showSearchButton },
            pingState = pingState,
            onPingGroup = onPingGroup,
            onCancelPing = onCancelPing,
        )
    }
}

@Composable
private fun SortBarIdleActionButtons(
    reorderEnabled: Boolean,
    reorderBg: Color,
    reorderFg: Color,
    onToggleReorder: () -> Unit,
    onOpenSearch: (() -> Unit)?,
    pingState: SortBarPingState,
    onPingGroup: (() -> Unit)?,
    onCancelPing: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    SortBarCircleButton(
        iconRes = R.drawable.ic_drag_dots_24dp,
        contentDescription = stringResource(R.string.server_reorder_action),
        containerColor = reorderBg,
        contentColor = reorderFg,
        enabled = reorderEnabled,
        onClick = onToggleReorder,
    )
    onOpenSearch?.let { openSearch ->
        SortBarCircleButton(
            iconRes = R.drawable.ic_search_24dp,
            contentDescription = stringResource(R.string.acc_search),
            containerColor = scheme.secondaryContainer,
            contentColor = scheme.onSecondaryContainer,
            onClick = openSearch,
        )
    }
    if (pingState != SortBarPingState.HIDDEN && onPingGroup != null) {
        SortBarPingButton(
            pingState = pingState,
            onPingGroup = onPingGroup,
            onCancelPing = onCancelPing,
        )
    }
}

@Composable
private fun SortBarSaveReorderButton(
    enabled: Boolean,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .heightIn(min = 44.dp)
            .pressFeedback(enabled = enabled, pressedScale = 0.96f),
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 44.dp)
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                )
                .padding(horizontal = 15.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_action_done),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.server_reorder_save),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SortBarPingButton(
    pingState: SortBarPingState,
    onPingGroup: () -> Unit,
    onCancelPing: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val (targetBg, targetFg) = when (pingState) {
        SortBarPingState.TESTING -> scheme.primary to scheme.onPrimary
        SortBarPingState.IDLE -> scheme.secondaryContainer to scheme.onSecondaryContainer
        SortBarPingState.DISABLED, SortBarPingState.HIDDEN ->
            scheme.surfaceContainer to scheme.onSurfaceVariant.copy(alpha = 0.55f)
    }
    val pingBg by animateColorAsState(targetValue = targetBg, label = "PingBg")
    val pingFg by animateColorAsState(targetValue = targetFg, label = "PingFg")
    val isTesting = pingState == SortBarPingState.TESTING
    val iconRes = if (isTesting) R.drawable.ic_stop_24dp else R.drawable.ic_gauge_24dp
    val descRes = if (isTesting) R.string.action_cancel else R.string.player_ping_group
    val action = if (isTesting && onCancelPing != null) onCancelPing else onPingGroup
    SortBarCircleButton(
        iconRes = iconRes,
        contentDescription = stringResource(descRes),
        containerColor = pingBg,
        contentColor = pingFg,
        enabled = pingState != SortBarPingState.DISABLED,
        onClick = action,
    )
}

@Composable
private fun SortBarCircleButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    enabled: Boolean = true,
    iconSize: Dp = 20.dp,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier
            .size(44.dp)
            .pressFeedback(enabled = enabled, pressedScale = 0.94f),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    enabled = enabled,
                    role = Role.Button,
                    onClickLabel = contentDescription,
                    onClick = onClick,
                )
                .semantics { this.contentDescription = contentDescription },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(iconSize),
            )
        }
    }
}
