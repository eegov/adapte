package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.extension.nullIfBlank
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.ServerSortMode
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.vm.MainViewModel
import com.v2ray.ang.vm.showsTarget
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

internal data class ServerRowUiModel(
    val guid: String,
    val profile: ProfileItem,
    val remarks: String,
    val statistics: String,
    val typeDescription: String,
    val testDelayMillis: Long,
    val subscriptionBadge: String,
    val flagCode: String? = null,
    val tech: ServerTech? = null,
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
        flagCode = ExitCountryStore.resolveFlagCode(profile.remarks, server.exitCountry),
        tech = ServerTech.of(profile, server.outbound),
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
private enum class ServerListItemKey { SubscriptionInfoHeader }

@Composable
internal fun GroupPagerPage(
    groupId: String,
    mainViewModel: MainViewModel,
    sortMode: ServerSortMode,
    sortReversed: Boolean,
    latencyRevision: Long,
    freezeOrder: Boolean,
    locateVersion: Long,
    selectedGuid: String?,
    activeGuid: String?,
    isRunning: Boolean,
    isConnecting: Boolean,
    playerPhase: PlayerPhase,
    autoMode: Boolean,
    testingGuids: Set<String>,
    locateTarget: LocateTarget?,
    doubleColumnDisplay: Boolean,
    searchQuery: String,
    reordering: Boolean,
    onSelectServer: (String) -> Unit,
    onServerCard: (String) -> Unit,
    onResetSearch: () -> Unit,
    contentPadding: PaddingValues,
    warmup: RowWarmup?,
    animateLocate: Boolean,
    headerContent: (@Composable (rowCount: Int) -> Unit)? = null,
) {
    val groupStateFlow = remember(groupId) {
        mainViewModel.serverGroupState(groupId)
    }
    val groupState by groupStateFlow.collectAsStateWithLifecycle()
    val canReorder = reordering && sortMode == ServerSortMode.DEFAULT && groupState.canReorder(groupId, searchQuery)
    val groupLocateTarget = locateTarget?.takeIf { it.groupId == groupId }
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
    val locale = currentUiLocale()
    val order = remember(groupId) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(groupState.rows, sortMode, sortReversed, latencyRevision, locale) {
        if (sortMode == ServerSortMode.DEFAULT) {
            order.value = emptyList()
            return@LaunchedEffect
        }
        val idle = snapshotFlow { !frozen && !listState.isScrollInProgress && !gridState.isScrollInProgress }
        idle.first { it }
        val next = mainViewModel.sortedOrder(groupState.rows, sortMode, sortReversed, locale)
        idle.first { it }
        order.value = next
    }
    val rows = remember(groupState.rows, order.value) { orderedRows(groupState.rows, order.value) }
    val renderedHeader: (@Composable () -> Unit)? = headerContent?.let { h -> { h(rows.size) } }
    if (rows.isEmpty()) {
        if (renderedHeader != null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding.plusListInsets()),
            ) {
                renderedHeader()
                EmptyGroupText(searching = searchQuery.isNotEmpty(), onResetSearch = onResetSearch)
            }
        } else {
            EmptyGroupText(searching = searchQuery.isNotEmpty(), onResetSearch = onResetSearch)
        }
        return
    }
    CompositionLocalProvider(LocalProfileFlash provides flash.value) {
        Themed {
            ServerListPage(
                rows = rows,
                listState = listState,
                gridState = gridState,
                locateVersion = locateVersion,
                selectedGuid = selectedGuid,
                activeGuid = activeGuid,
                isRunning = isRunning,
                isConnecting = isConnecting,
                playerPhase = playerPhase,
                autoMode = autoMode,
                testingGuids = testingGuids,
                locateTarget = groupLocateTarget,
                canReorder = canReorder,
                doubleColumnDisplay = doubleColumnDisplay && !canReorder,
                onSelectServer = onSelectServer,
                onServerCard = onServerCard,
                onLocateHandled = {
                    groupLocateTarget?.takeIf { mainViewModel.uiState.value.showsTarget(it) }?.let {
                        flash.value = ProfileFlash(it.serverGuid)
                        mainViewModel.onAction(MainAction.LocateHandled(it))
                    }
                },
                onMoveServer = { from, to ->
                    mainViewModel.onAction(MainAction.MoveServer(groupId, from, to))
                },
                contentPadding = contentPadding,
                warmup = warmup,
                animateLocate = animateLocate,
                headerContent = renderedHeader,
            )
        }
    }
}

@Composable
private fun ServerListPage(
    listState: LazyListState,
    gridState: LazyGridState,
    locateVersion: Long,
    rows: List<ServerRowUiModel>,
    selectedGuid: String?,
    activeGuid: String?,
    isRunning: Boolean,
    isConnecting: Boolean,
    playerPhase: PlayerPhase,
    autoMode: Boolean,
    testingGuids: Set<String>,
    locateTarget: LocateTarget?,
    canReorder: Boolean,
    doubleColumnDisplay: Boolean,
    onSelectServer: (String) -> Unit,
    onServerCard: (String) -> Unit,
    onLocateHandled: () -> Unit,
    onMoveServer: (String, String) -> Unit,
    contentPadding: PaddingValues,
    warmup: RowWarmup?,
    animateLocate: Boolean,
    headerContent: (@Composable () -> Unit)? = null,
) {
    fun move(from: Any?, to: Any?) {
        if (from is String && to is String) onMoveServer(from, to)
    }

    val flash = LocalProfileFlash.current
    val cookieSpin = playerPhase == PlayerPhase.CONNECTED || playerPhase == PlayerPhase.SEARCHING
    val cookieFast = playerPhase == PlayerPhase.SEARCHING
    val row: @Composable (Int, ServerRowUiModel, Modifier?, Modifier, Boolean) -> Unit = { index, item, handle, rowHandle, dragging ->
        if (!warmup.rowReady()) Spacer(Modifier.height(ROW_MIN_HEIGHT)) else ServerRow(
            row = item,
            rowState = resolveServerRowState(
                guid = item.guid,
                selectedGuid = selectedGuid,
                activeGuid = activeGuid,
                isRunning = isRunning,
                isConnecting = isConnecting,
                reordering = canReorder,
            ),
            index = index,
            totalCount = rows.size,
            narrow = doubleColumnDisplay,
            isTesting = item.guid in testingGuids,
            autoMode = autoMode,
            cookieSpin = cookieSpin,
            cookieFast = cookieFast,
            flash = flash?.takeIf { it.guid == item.guid },
            reorder = handle?.let {
                RowReorder(
                    handle = it,
                    rowHandle = rowHandle,
                    dragging = dragging,
                    moveUp = rows.getOrNull(index - 1)?.let { to -> { onMoveServer(item.guid, to.guid) } },
                    moveDown = rows.getOrNull(index + 1)?.let { to -> { onMoveServer(item.guid, to.guid) } }
                )
            },
            onSelect = { onSelectServer(item.guid) },
            onCard = { onServerCard(item.guid) }
        )
    }
    val listPadding = contentPadding.plusListInsets()
    val headerCount = if (headerContent != null) 1 else 0
    if (doubleColumnDisplay) {
        key(locateVersion) {
            LocateTargetEffect(locateTarget, rows, gridState, headerCount, warmup, animateLocate, onLocateHandled)
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(gridState),
            contentPadding = listPadding,
            verticalArrangement = Arrangement.spacedBy(GridRowSpacing),
            horizontalArrangement = Arrangement.spacedBy(GridRowSpacing)
        ) {
            if (headerContent != null) {
                item(key = ServerListItemKey.SubscriptionInfoHeader, span = { GridItemSpan(maxLineSpan) }) {
                    headerContent()
                }
            }
            itemsIndexed(items = rows, key = { _, item -> item.guid }) { index, item ->
                row(index, item, null, Modifier, false)
            }
        }
    } else {
        val reorderableState = if (canReorder) {
            rememberReorderableLazyListState(listState) { from, to ->
                move(from.key, to.key)
            }
        } else null

        key(locateVersion) {
            LocateTargetEffect(locateTarget, rows, listState, headerCount, warmup, animateLocate, onLocateHandled)
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .verticalScrollbar(listState),
            contentPadding = listPadding,
            verticalArrangement = Arrangement.spacedBy(RowSpacing)
        ) {
            if (headerContent != null) {
                item(key = ServerListItemKey.SubscriptionInfoHeader) {
                    headerContent()
                }
            }
            itemsIndexed(items = rows, key = { _, item -> item.guid }) { index, item ->
                if (reorderableState != null) {
                    ReorderableItem(reorderableState, key = item.guid) { isDragging ->
                        row(index, item, Modifier.draggableHandle(), Modifier.longPressDraggableHandle(), isDragging)
                    }
                } else row(index, item, null, Modifier, false)
            }
        }
    }
}

private val ListHorizontalInset = 14.dp
private val ListTopInset = 6.dp
private val RowSpacing = 3.dp
private val GridRowSpacing = 8.dp

@Composable
private fun PaddingValues.plusListInsets(): PaddingValues {
    val layoutDirection = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(layoutDirection) + ListHorizontalInset,
        top = calculateTopPadding() + ListTopInset,
        end = calculateEndPadding(layoutDirection) + ListHorizontalInset,
        bottom = calculateBottomPadding() + RowSpacing
    )
}

internal fun showsServer(key: Any, guid: String, top: Int, size: Int, end: Int): Boolean =
    key == guid && size > 0 && end > 0 && top >= 0 && top + size.coerceAtMost(end) <= end

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyListState,
    headerCount: Int,
    warmup: RowWarmup?,
    animate: Boolean,
    onHandled: () -> Unit,
) {
    LocateRow(target, rows, headerCount, animate, onHandled, ready = {
        state.layoutInfo.totalItemsCount == rows.size + headerCount && state.layoutInfo.viewportSize.height > 0 &&
            !state.isScrollInProgress && (warmup == null || warmup.waiting == 0)
    }, visible = { guid ->
        val layout = state.layoutInfo
        layout.visibleItemsInfo.any {
            showsServer(it.key, guid, it.offset, it.size, layout.viewportEndOffset - layout.afterContentPadding)
        }
    }) { index, smooth ->
        if (smooth) state.animateScrollToItem(index + headerCount) else state.scrollToItem(index + headerCount)
    }
}

@Composable
private fun LocateTargetEffect(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    state: LazyGridState,
    headerCount: Int,
    warmup: RowWarmup?,
    animate: Boolean,
    onHandled: () -> Unit,
) {
    LocateRow(target, rows, headerCount, animate, onHandled, ready = {
        state.layoutInfo.totalItemsCount == rows.size + headerCount && state.layoutInfo.viewportSize.height > 0 &&
            !state.isScrollInProgress && (warmup == null || warmup.waiting == 0)
    }, visible = { guid ->
        val layout = state.layoutInfo
        layout.visibleItemsInfo.any {
            showsServer(it.key, guid, it.offset.y, it.size.height, layout.viewportEndOffset - layout.afterContentPadding)
        }
    }) { index, smooth ->
        if (smooth) state.animateScrollToItem(index + headerCount) else state.scrollToItem(index + headerCount)
    }
}

@Composable
private fun LocateRow(
    target: LocateTarget?,
    rows: List<ServerRowUiModel>,
    headerCount: Int,
    animate: Boolean,
    onHandled: () -> Unit,
    ready: () -> Boolean,
    visible: (String) -> Boolean,
    scroll: suspend (Int, Boolean) -> Unit,
) {
    if (target == null) return
    val index = rows.indexOfFirst { it.guid == target.serverGuid }
    if (index < 0) return
    val handled by rememberUpdatedState(onHandled)
    val latestReady by rememberUpdatedState(ready)
    val latestVisible by rememberUpdatedState(visible)
    val latestScroll by rememberUpdatedState(scroll)
    LaunchedEffect(target, index, rows.size, headerCount) {
        snapshotFlow { latestReady() }.first { it }
        if (!latestVisible(target.serverGuid)) latestScroll(index, animate)
        // Recheck the actual key after remeasurement, including a same-size replacement.
        withFrameNanos { }
        if (!latestVisible(target.serverGuid)) latestScroll(index, false)
        snapshotFlow { latestReady() && latestVisible(target.serverGuid) }.first { it }
        handled()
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
