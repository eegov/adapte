package com.v2ray.ang.ui.mobile.main.component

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

/**
 * In-scroll Metrolist-style sort split button and reorder toggle placed directly above server rows.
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

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = CircleShape,
                color = reorderBg,
                contentColor = reorderFg,
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .pressFeedback(enabled = reorderEnabled, pressedScale = 0.96f),
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .clickable(
                            enabled = reorderEnabled,
                            role = Role.Button,
                            onClick = onToggleReorder,
                        )
                        .padding(horizontal = 15.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(
                            if (reordering) R.drawable.ic_action_done else R.drawable.ic_drag_dots_24dp
                        ),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(
                            if (reordering) R.string.server_reorder_save else R.string.server_reorder_action
                        ),
                        fontSize = 13.5.sp,
                        fontWeight = if (reordering) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (showSearchButton && onOpenSearch != null) {
                val searchDesc = stringResource(R.string.acc_search)
                Surface(
                    shape = CircleShape,
                    color = scheme.secondaryContainer,
                    contentColor = scheme.onSecondaryContainer,
                    modifier = Modifier
                        .size(44.dp)
                        .pressFeedback(pressedScale = 0.94f),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clickable(role = Role.Button, onClick = onOpenSearch)
                            .semantics { contentDescription = searchDesc },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_search_24dp),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}
