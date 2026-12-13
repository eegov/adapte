package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.ui.mobile.compose.reorderableDragHandle
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.vm.MainViewModel
import com.v2ray.ang.vm.showsTarget
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyGridState
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlinx.coroutines.flow.first
import kotlin.math.abs

internal data class ServerRowUiModel(
    val guid: String,
    val profile: ProfileItem,
    val remarks: String,
    val statistics: String,
    val typeDescription: String,
    val testDelayMillis: Long,
    val subscriptionBadge: String,
)

internal data class ServerGroupUiState(
    val servers: List<ServersCache> = emptyList(),
    val rows: List<ServerRowUiModel> = emptyList(),
    val isFiltered: Boolean = false,
) {
    fun canReorder(groupId: String, searchQuery: String): Boolean =
        groupId.isNotEmpty() && searchQuery.isEmpty() && !isFiltered

    fun moveServer(fromGuid: String, toGuid: String): ServerGroupUiState? {
        if (isFiltered) return null
        val from = servers.indexOfFirst { it.guid == fromGuid }
        val to = servers.indexOfFirst { it.guid == toGuid }
        if (from == to || from < 0 || to < 0) return null
        return ServerGroupUiState(
            servers = servers.toMutableList().apply { moveItem(from, to) },
            rows = rows.toMutableList().apply { moveItem(from, to) }
        )
    }
}

internal fun buildServerRowUiModel(
    server: ServersCache,
    subscriptionRemarks: String,
): ServerRowUiModel {
    val profile = server.profile
    return ServerRowUiModel(
        guid = server.guid,
        profile = profile,
        remarks = profile.remarks,
        statistics = profile.description.nullIfBlank()
            ?: AngConfigManager.generateDescription(profile),
        typeDescription = serverProtocolDescription(profile),
        testDelayMillis = server.testDelayMillis,
        subscriptionBadge = subscriptionRemarks.firstOrNull()?.toString().orEmpty(),
    )
}

private fun serverProtocolDescription(profile: ProfileItem): String {
    if (profile.configType.isComplexType()) return profile.configType.name
    val parts = mutableListOf(profile.configType.name)
    profile.network?.let { network ->
        if (network.isNotBlank() && !network.equals("tcp", ignoreCase = true)) {
            parts.add(network)
        }
    }
    profile.security?.let { security ->
        if (security.isNotBlank()) {
            parts.add(
                if (profile.insecure == true && security.equals("tls", ignoreCase = true)) {
                    "$security insecure"
                } else {
                    security
                }
            )
        }
    }
    return parts.joinToString(" / ")
}

internal fun orderedRows(rows: List<ServerRowUiModel>, order: List<String>): List<ServerRowUiModel> {
    if (order.isEmpty()) return rows
    val remaining = rows.associateByTo(linkedMapOf()) { it.guid }
    return order.mapNotNull(remaining::remove) + remaining.values
}

private class ProfileFlash(val guid: String)
private val LocalProfileFlash = compositionLocalOf<ProfileFlash?> { null }

@Composable
fun GroupPagerPage(
    groupId: String,
    mainViewModel: MainViewModel,
    byLatency: Boolean,
    latencyRevision: Long,
    freezeOrder: Boolean,
    locateVersion: Long,
    selectedGuid: String?,
    locateTarget: LocateTarget?,
    doubleColumnDisplay: Boolean,
    searchQuery: String,
    onSelectServer: (String) -> Unit,
    onEditServer: (String, ProfileItem) -> Unit,
    onShareServer: (String, ProfileItem) -> Unit,
    onMoreServer: (String, ProfileItem) -> Unit,
    onRemoveServer: (String, String) -> Unit,
    contentPadding: PaddingValues
) {
    val groupStateFlow = remember(groupId) {
        mainViewModel.serverGroupState(groupId)
    }
    val groupState by groupStateFlow.collectAsStateWithLifecycle()
    val canReorder = !byLatency && groupState.canReorder(groupId, searchQuery)
    val groupLocateTarget = locateTarget?.takeIf { it.groupId == groupId }
    val actions = remember(
        onSelectServer,
        onEditServer,
        onShareServer,
        onMoreServer,
        onRemoveServer,
    ) {
        ServerRowActions(
            select = onSelectServer,
            edit = onEditServer,
            share = onShareServer,
            more = onMoreServer,
            remove = onRemoveServer,
        )
    }

    val flash = remember(groupId) { mutableStateOf<ProfileFlash?>(null) }
    LaunchedEffect(flash.value) {
        if (flash.value != null) {
            kotlinx.coroutines.delay(1000)
            flash.value = null
        }
    }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val frozen by rememberUpdatedState(freezeOrder || flash.value != null)
    val order = remember(groupId, byLatency) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(groupState.rows, byLatency, latencyRevision) {
        if (!byLatency) return@LaunchedEffect
        val idle = snapshotFlow { !frozen && !listState.isScrollInProgress && !gridState.isScrollInProgress }
        idle.first { it }
        val next = mainViewModel.latencyOrder(groupState.rows)
        idle.first { it }
        order.value = next
    }
    val rows = remember(groupState.rows, order.value) { orderedRows(groupState.rows, order.value) }
    CompositionLocalProvider(LocalProfileFlash provides flash.value) {
        ServerListPage(
            rows = rows,
            listState = listState,
            gridState = gridState,
            locateVersion = locateVersion,
            selectedGuid = selectedGuid,
            locateTarget = groupLocateTarget,
            canReorder = canReorder,
            doubleColumnDisplay = doubleColumnDisplay,
            actions = actions,
            onLocateHandled = {
                groupLocateTarget?.takeIf { mainViewModel.uiState.value.showsTarget(it) }?.let {
                    flash.value = ProfileFlash(it.serverGuid)
                    mainViewModel.onAction(MainAction.LocateHandled(it))
                }
            },
            onMoveServer = { from, to ->
                mainViewModel.onAction(MainAction.MoveServer(groupId, from, to))
            },
            contentPadding = contentPadding
        )
    }
}

private class ServerRowActions(
    val select: (String) -> Unit,
    val edit: (String, ProfileItem) -> Unit,
    val share: (String, ProfileItem) -> Unit,
    val more: (String, ProfileItem) -> Unit,
    val remove: (String, String) -> Unit,
)

@Composable
private fun ServerListPage(
    listState: LazyListState,
    gridState: LazyGridState,
    locateVersion: Long,
    rows: List<ServerRowUiModel>,
    selectedGuid: String?,
    locateTarget: LocateTarget?,
    canReorder: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions,
    onLocateHandled: () -> Unit,
    onMoveServer: (String, String) -> Unit,
    contentPadding: PaddingValues
) {
    fun move(from: Any?, to: Any?) {
        if (from is String && to is String) onMoveServer(from, to)
    }

    val cardContentPadding = contentPadding.plusServerCardInsets()
    if (doubleColumnDisplay) {
        val reorderableGridState = if (canReorder) {
            rememberReorderableLazyGridState(gridState) { from, to ->
                move(from.key, to.key)
            }
        } else null

        key(locateVersion) { LocateTargetEffect(locateTarget, rows, gridState, onLocateHandled) }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(gridState),
            contentPadding = cardContentPadding,
            verticalArrangement = Arrangement.spacedBy(ServerCardSpacing),
            horizontalArrangement = Arrangement.spacedBy(ServerCardSpacing)
        ) {
            itemsIndexed(items = rows, key = { _, item -> item.guid }) { _, row ->
                val content: @Composable () -> Unit = {
                    ServerItemColumn(
                        row = row,
                        isSelected = row.guid == selectedGuid,
                        doubleColumnDisplay = true,
                        actions = actions
                    )
                }
                if (canReorder && reorderableGridState != null) {
                    ReorderableItem(
                        reorderableGridState,
                        key = row.guid
                    ) { isDragging ->
                        ServerCard(
                            modifier = reorderableDragHandle(),
                            isDragging = isDragging
                        ) { content() }
                    }
                } else {
                    ServerCard { content() }
                }
            }
        }
    } else {
        val reorderableState = if (canReorder) {
            rememberReorderableLazyListState(listState) { from, to ->
                move(from.key, to.key)
            }
        } else null

        key(locateVersion) { LocateTargetEffect(locateTarget, rows, listState, onLocateHandled) }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(listState),
            contentPadding = cardContentPadding,
            verticalArrangement = Arrangement.spacedBy(ServerCardSpacing)
        ) {
            itemsIndexed(items = rows, key = { _, item -> item.guid }) { _, row ->
                if (canReorder && reorderableState != null) {
                    ReorderableItem(
                        reorderableState,
                        key = row.guid
                    ) { isDragging ->
                        ServerCard(
                            modifier = reorderableDragHandle(),
                            isDragging = isDragging
                        ) {
                            ServerItemRow(
                                row = row,
                                isSelected = row.guid == selectedGuid,
                                actions = actions
                            )
                        }
                    }
                } else {
                    ServerCard {
                        ServerItemRow(
                            row = row,
                            isSelected = row.guid == selectedGuid,
                            actions = actions
                        )
                    }
                }
            }
        }
    }
}

internal fun showsServer(key: Any, guid: String, top: Int, size: Int, end: Int): Boolean =
    key == guid && size > 0 && end > 0 && top >= 0 && top + size.coerceAtMost(end) <= end

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyListState,
    onHandled: () -> Unit,
) {
    LocateRow(target, rows, onHandled, ready = {
        state.layoutInfo.totalItemsCount == rows.size && state.layoutInfo.viewportSize.height > 0 &&
            !state.isScrollInProgress
    }, visible = { guid ->
        val layout = state.layoutInfo
        layout.visibleItemsInfo.any {
            showsServer(it.key, guid, it.offset, it.size, layout.viewportEndOffset - layout.afterContentPadding)
        }
    }) { index, animate ->
        if (animate) state.animateScrollToItem(index) else state.scrollToItem(index)
    }
}

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyGridState,
    onHandled: () -> Unit,
) {
    LocateRow(target, rows, onHandled, ready = {
        state.layoutInfo.totalItemsCount == rows.size && state.layoutInfo.viewportSize.height > 0 &&
            !state.isScrollInProgress
    }, visible = { guid ->
        val layout = state.layoutInfo
        layout.visibleItemsInfo.any {
            showsServer(it.key, guid, it.offset.y, it.size.height, layout.viewportEndOffset - layout.afterContentPadding)
        }
    }) { index, animate ->
        if (animate) state.animateScrollToItem(index) else state.scrollToItem(index)
    }
}

@Composable
private fun LocateRow(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    onHandled: () -> Unit,
    ready: () -> Boolean,
    visible: (String) -> Boolean,
    scroll: suspend (Int, Boolean) -> Unit,
) {
    if (target == null) return
    val index = rows.indexOfFirst { it.guid == target.serverGuid }
    if (index < 0) return
    val handled by rememberUpdatedState(onHandled)
    LaunchedEffect(target, index, rows.size) {
        snapshotFlow { ready() }.first { it }
        if (!visible(target.serverGuid)) scroll(index, true)
        // Recheck the actual key after remeasurement, including a same-size replacement.
        withFrameNanos { }
        if (!visible(target.serverGuid)) scroll(index, false)
        snapshotFlow { ready() && visible(target.serverGuid) }.first { it }
        handled()
    }
}

@Composable
private fun ServerItemRow(
    row: ServerRowUiModel,
    isSelected: Boolean,
    actions: ServerRowActions
) {
    ServerListItem(
        row = row,
        isSelected = isSelected,
        doubleColumnDisplay = false,
        actions = actions
    )
}

@Composable
private fun ServerItemColumn(
    row: ServerRowUiModel,
    isSelected: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions
) {
    ServerListItem(
        row = row,
        isSelected = isSelected,
        doubleColumnDisplay = doubleColumnDisplay,
        actions = actions
    )
}

private val ServerCardHorizontalInset = 12.dp
private val ServerCardVerticalInset = 8.dp
private val ServerCardSpacing = 8.dp

@Composable
private fun PaddingValues.plusServerCardInsets(): PaddingValues {
    val layoutDirection = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(layoutDirection) + ServerCardHorizontalInset,
        top = calculateTopPadding() + ServerCardVerticalInset,
        end = calculateEndPadding(layoutDirection) + ServerCardHorizontalInset,
        bottom = calculateBottomPadding() + ServerCardVerticalInset
    )
}

// ReorderableListItem and ReorderableGridItem in Components.kt wrap content in a rectangular
// Surface, so a rounded card inside them would get a square shadow while dragging. This card owns
// the shape and the drag elevation; the long-press handle still comes from reorderableDragHandle().
@Composable
private fun ServerCard(
    modifier: Modifier = Modifier,
    isDragging: Boolean = false,
    content: @Composable () -> Unit
) {
    val elevation by animateDpAsState(
        targetValue = if (isDragging) 4.dp else 0.dp,
        label = "ServerCardElevation"
    )
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = elevation,
        content = content
    )
}

@Composable
private fun ServerListItem(
    row: ServerRowUiModel,
    isSelected: Boolean,
    doubleColumnDisplay: Boolean,
    actions: ServerRowActions
) {
    val testResult = if (row.testDelayMillis == 0L) {
        ""
    } else if (row.testDelayMillis < 0L) {
        stringResource(R.string.diag_error)
    } else {
        stringResource(R.string.server_test_delay_value, row.testDelayMillis)
    }
    val flash = LocalProfileFlash.current?.takeIf { it.guid == row.guid }
    val highlight = remember(row.guid) { Animatable(0f) }
    LaunchedEffect(flash) {
        if (flash != null) {
            highlight.snapTo(0.24f)
            highlight.animateTo(0f, tween(900))
        } else highlight.snapTo(0f)
    }
    val selectedStateDescription = if (isSelected) {
        stringResource(R.string.acc_selected_server)
    } else {
        null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = highlight.value))
            .semantics {
                if (selectedStateDescription != null) {
                    stateDescription = selectedStateDescription
                }
            }
            .clickable { actions.select(row.guid) }
    ) {
        Box(
            Modifier
                .width(10.dp)
                .fillMaxHeight()
        ) {
            if (isSelected) {
                Row {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        Modifier
                            .width(4.dp)
                            .fillMaxHeight()
                            .padding(vertical = 10.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        }

        Column(
            Modifier
                .weight(1f)
                .padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(row.remarks, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (doubleColumnDisplay) {
                    IconButton(onClick = { actions.more(row.guid, row.profile) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_more_vert_24dp),
                            stringResource(R.string.acc_more),
                            Modifier.size(24.dp)
                        )
                    }
                } else {
                    IconButton(onClick = { actions.share(row.guid, row.profile) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_share_24dp),
                            stringResource(R.string.title_configuration_share),
                            Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = { actions.edit(row.guid, row.profile) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_edit_24dp),
                            stringResource(R.string.acc_edit),
                            Modifier.size(24.dp)
                        )
                    }
                    IconButton(onClick = { actions.remove(row.guid, row.remarks) }, Modifier.size(36.dp)) {
                        Icon(
                            painterResource(R.drawable.ic_delete_24dp),
                            stringResource(R.string.acc_delete),
                            Modifier.size(24.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (row.subscriptionBadge.isNotBlank()) {
                    Box(
                        Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)), Alignment.Center
                    ) {
                        Text(row.subscriptionBadge.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Text(
                    row.statistics,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    row.typeDescription,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    testResult,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (row.testDelayMillis < 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

internal suspend fun PagerState.navigateToPageOptimized(
    targetPage: Int,
    animateAdjacentPage: Boolean = true
) {
    if (pageCount <= 0) return
    val target = targetPage.coerceIn(0, pageCount - 1)
    val current = settledPage.coerceIn(0, pageCount - 1)
    if (target == current) return

    if (abs(target - current) == 1 && animateAdjacentPage) {
        animateScrollToPage(target)
    } else {
        scrollToPage(target)
    }
}
