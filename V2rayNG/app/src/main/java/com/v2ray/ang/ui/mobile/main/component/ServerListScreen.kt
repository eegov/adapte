package com.v2ray.ang.ui.mobile.main.component

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.ui.mobile.compose.AdapteSearchField
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.live
import com.v2ray.ang.ui.mobile.compose.liveBackground
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.ModeButton
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.ServerSortMode
import com.v2ray.ang.ui.mobile.subscriptions.SubscriptionCompactStrip
import com.v2ray.ang.ui.mobile.subscriptions.SubscriptionInfoSheet
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.ui.mobile.subscriptions.formatSubscriptionInfo
import com.v2ray.ang.ui.mobile.subscriptions.rememberSubscriptionFormatStrings
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Neighbour groups are composed when the first one is ready, so a swipe finds them. */
private const val NEIGHBOURS_DELAY_MS = 500L

/** Utility actions kept in the mobile Servers overflow menu (sort/reorder/diagnostics live elsewhere). */
internal val MOBILE_LIST_MENU_ACTIONS = listOf(
    MainMoreMenuAction.UpdateSubscriptions,
    MainMoreMenuAction.LocateSelected,
    MainMoreMenuAction.DeleteInvalid,
    MainMoreMenuAction.DeleteDuplicate,
    MainMoreMenuAction.DeleteAll,
    MainMoreMenuAction.ExportAll,
    MainMoreMenuAction.RestartService,
)

/**
 * All servers by group on the Servers tab.
 *
 * The list moves by itself only for a locate request, see [MainUiState.locateTarget].
 */
@Composable
internal fun ServerListScreen(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    player: PlayerState,
    isLoading: Boolean,
    open: Boolean,
    showSearch: Boolean,
    onShowSearchChange: (Boolean) -> Unit,
    onAdd: () -> Unit,
    onAction: (MainAction) -> Unit,
    cardOpen: Boolean,
    onServerCard: (String) -> Unit,
    bottomContentPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val groups = uiState.groups
    val colors = LocalLiveColors.current
    val warmup = remember { RowWarmup() }
    var pagesReady by remember { mutableStateOf(false) }
    var neighboursReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        pagesReady = true
        delay(NEIGHBOURS_DELAY_MS)
        neighboursReady = true
    }
    val scope = rememberCoroutineScope()
    var reordering by rememberSaveable { mutableStateOf(false) }
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var infoGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var readAnnouncements by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val formatStrings = rememberSubscriptionFormatStrings()
    val locale = currentUiLocale()
    val nowMillis = remember(groups) { System.currentTimeMillis() }
    val pagerState = rememberPagerState(
        initialPage = groups.indexOfFirst { it.id == uiState.selectedGroupId }.coerceAtLeast(0),
        pageCount = { groups.size.coerceAtLeast(1) },
    )
    var touchingRows by remember { mutableStateOf(false) }

    val closeSearch = {
        onAction(MainAction.Search(""))
        onShowSearchChange(false)
    }
    LaunchedEffect(open, uiState.sortMode, showSearch, uiState.selectedGroupId) {
        if (!open || uiState.sortMode != ServerSortMode.DEFAULT || showSearch || uiState.selectedGroupId.isEmpty()) {
            reordering = false
        }
    }
    BackHandler(enabled = open && (reordering || showSearch)) {
        when {
            reordering -> reordering = false
            showSearch -> closeSearch()
        }
    }

    val target = uiState.locateTarget
    val blocked = touchingRows || showSearch || reordering ||
        showDelAllConfirm || showDelDuplicateConfirm || showDelInvalidConfirm ||
        cardOpen || infoGroupId != null || uiState.shareQRCodeBitmap != null
    LaunchedEffect(blocked) {
        if (blocked) mainViewModel.cancelAutoReveal()
    }
    val groupIds = groups.map { it.id }
    LaunchedEffect(target, uiState.locateVersion, groupIds, blocked, uiState.selectedGroupId) {
        if (groups.isEmpty()) return@LaunchedEffect
        if (target != null) {
            if (blocked) return@LaunchedEffect
            val index = groupIds.indexOf(target.groupId)
            if (index < 0) return@LaunchedEffect
            if (open) pagerState.animateScrollToPage(index) else pagerState.scrollToPage(index)
            if (mainViewModel.uiState.value.locateTarget === target && pagerState.settledPage == index &&
                mainViewModel.uiState.value.selectedGroupId != target.groupId
            ) {
                onAction(MainAction.SelectGroup(target.groupId))
            }
        } else if (!touchingRows && !pagerState.isScrollInProgress) {
            val index = groupIds.indexOf(uiState.selectedGroupId)
            if (index >= 0 && pagerState.settledPage != index) pagerState.scrollToPage(index)
        }
    }
    val latestGroups by rememberUpdatedState(groups)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .drop(1)
            .collect { page ->
                val state = mainViewModel.uiState.value
                val group = latestGroups.getOrNull(page) ?: return@collect
                if (state.locateTarget == null && group.id != state.selectedGroupId) {
                    onAction(MainAction.SelectGroup(group.id))
                }
            }
    }

    Themed(afterFrames = 3) {
        MainDialogs(
            showDelAllConfirm = showDelAllConfirm,
            onDismissDelAll = { showDelAllConfirm = false },
            onConfirmDelAll = { showDelAllConfirm = false; onAction(MainAction.RemoveAllServers) },
            showDelDuplicateConfirm = showDelDuplicateConfirm,
            onDismissDelDuplicate = { showDelDuplicateConfirm = false },
            onConfirmDelDuplicate = { showDelDuplicateConfirm = false; onAction(MainAction.RemoveDuplicateServers) },
            showDelInvalidConfirm = showDelInvalidConfirm,
            onDismissDelInvalid = { showDelInvalidConfirm = false },
            onConfirmDelInvalid = { showDelInvalidConfirm = false; onAction(MainAction.RemoveInvalidServers) },
            showRemoveConfirm = null,
            onDismissRemove = {},
            onConfirmRemove = {},
        )
        infoGroupId?.let { gid ->
            val group = groups.firstOrNull { it.id == gid }
            val formatted = group?.let { formatSubscriptionInfo(it.usageInfo, nowMillis, locale, formatStrings) }
            if (group != null && formatted != null) {
                SubscriptionInfoSheet(
                    title = group.remarks,
                    info = formatted,
                    onDismiss = { infoGroupId = null },
                    onOpenSettings = if (group.id.isNotEmpty()) {
                        { onAction(MainAction.EditGroup(group.id)) }
                    } else null,
                )
            } else {
                infoGroupId = null
            }
        }
    }

    // Selecting a server when VPN is off only highlights it without starting the tunnel.
    val latestAction by rememberUpdatedState(onAction)
    val onSelectServer: (String) -> Unit = remember {
        { guid ->
            mainViewModel.cancelPendingLocate()
            latestAction(MainAction.SelectServer(guid))
        }
    }
    val latestServerCard by rememberUpdatedState(onServerCard)
    val onRowCard: (String) -> Unit = remember { { guid -> latestServerCard(guid) } }

    val noServersAnywhere = player.phase == PlayerPhase.NO_SERVERS ||
        (uiState.serversVersion > 0L && groups.isEmpty())

    Column(
        modifier
            .fillMaxSize()
            .liveBackground(colors) { surface }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        Column(
            Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        ) {
            if (noServersAnywhere) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BrandTitle()
                    Spacer(Modifier.weight(1f))
                    HeaderButton(R.drawable.ic_add_24dp, R.string.acc_add, onClick = onAdd)
                }
                LoadingLine(isLoading)
            } else {
                if (showSearch) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        HeaderButton(R.drawable.ic_chevron_left_24dp, R.string.acc_back, onClick = closeSearch)
                        Themed {
                            AdapteSearchField(
                                query = uiState.searchQuery,
                                onQueryChange = { onAction(MainAction.Search(it)) },
                                placeholder = stringResource(R.string.server_search),
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                } else {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BrandTitle()
                        Spacer(Modifier.weight(1f))
                        if (reordering) {
                            Themed {
                                Surface(
                                    color = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .padding(end = 4.dp)
                                        .heightIn(min = 38.dp)
                                        .clip(CircleShape)
                                        .clickable(role = Role.Button) { reordering = false },
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.server_reorder_done),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                        } else {
                            HeaderButton(
                                R.drawable.ic_gauge_24dp,
                                R.string.player_ping_group,
                                enabled = uiState.status !is MainStatus.TestProgress,
                            ) {
                                onAction(MainAction.TestRealAllServers)
                            }
                            HeaderButton(R.drawable.ic_search_24dp, R.string.acc_search) {
                                mainViewModel.cancelPendingLocate()
                                onShowSearchChange(true)
                            }
                            ServerListMenu { action ->
                                when (action) {
                                    MainMoreMenuAction.RestartService -> onAction(MainAction.RestartService)
                                    MainMoreMenuAction.DeleteAll -> showDelAllConfirm = true
                                    MainMoreMenuAction.DeleteDuplicate -> showDelDuplicateConfirm = true
                                    MainMoreMenuAction.DeleteInvalid -> showDelInvalidConfirm = true
                                    MainMoreMenuAction.ExportAll -> onAction(MainAction.ExportAll)
                                    MainMoreMenuAction.LocateSelected -> {
                                        onShowSearchChange(false)
                                        onAction(MainAction.LocateSelectedServer)
                                    }
                                    MainMoreMenuAction.UpdateSubscriptions -> onAction(MainAction.UpdateSubscriptions)
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
                LoadingLine(isLoading)
                if (!showSearch) {
                    GroupChips(
                        groups = groups,
                        selectedIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex.coerceAtLeast(0)),
                        open = open,
                        onAdd = onAdd,
                        onEdit = { onAction(MainAction.EditGroup(it)) },
                    ) { page ->
                        reordering = false
                        mainViewModel.cancelPendingLocate()
                        scope.launch { pagerState.navigateToPageOptimized(targetPage = page) }
                    }
                }
                (uiState.status as? MainStatus.TestProgress)?.let {
                    Text(
                        mainViewModel.formatStatus(it),
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 2.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = live { onSurfaceVariant },
                    )
                }
            }
        }

        if (noServersAnywhere) {
            Themed {
                EmptyServersScreen(onAdd = onAdd)
            }
            return@Column
        }
        if (groups.isEmpty() || !pagesReady) return@Column

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touchingRows = true
                        try {
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            } while (change.pressed)
                        } finally {
                            touchingRows = false
                        }
                    }
                },
            userScrollEnabled = !reordering,
            beyondViewportPageCount = if (neighboursReady) 1 else 0,
            key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" },
        ) { page ->
            val group = groups.getOrNull(page) ?: return@HorizontalPager
            val groupInfo = remember(group.usageInfo, nowMillis, locale, formatStrings) {
                formatSubscriptionInfo(group.usageInfo, nowMillis, locale, formatStrings)
            }
            val headerContent: @Composable (rowCount: Int) -> Unit = { rowCount ->
                val groupCanReorder = uiState.sortMode == ServerSortMode.DEFAULT &&
                    uiState.searchQuery.isEmpty() &&
                    group.id.isNotEmpty() &&
                    rowCount > 1
                LaunchedEffect(group.id, uiState.selectedGroupId, groupCanReorder, reordering) {
                    if (reordering && group.id == uiState.selectedGroupId && !groupCanReorder) {
                        reordering = false
                    }
                }
                Themed {
                    Column {
                        if (groupInfo != null && uiState.searchQuery.isEmpty()) {
                            val announcement = groupInfo.announcement
                            val unread = announcement != null && readAnnouncements[group.id] != announcement
                            SubscriptionCompactStrip(
                                info = groupInfo,
                                hasUnreadAnnouncement = unread,
                                onOpenInfo = {
                                    if (announcement != null) {
                                        readAnnouncements = readAnnouncements + (group.id to announcement)
                                    }
                                    infoGroupId = group.id
                                },
                                onRefresh = {
                                    mainViewModel.updateSubscriptionsOnly(group.id.ifEmpty { null })
                                },
                                refreshEnabled = !isLoading,
                                modifier = Modifier.padding(bottom = 10.dp),
                            )
                        }
                        ServerSortBar(
                            sortMode = uiState.sortMode,
                            sortReversed = uiState.sortReversed,
                            reordering = reordering,
                            canReorder = groupCanReorder,
                            onSelectSortMode = { mode ->
                                if (mode != ServerSortMode.DEFAULT) reordering = false
                                onAction(MainAction.SetSortMode(mode))
                            },
                            onToggleSortDirection = { onAction(MainAction.ToggleSortDirection) },
                            onToggleReorder = { reordering = !reordering },
                        )
                    }
                }
            }
            GroupPagerPage(
                groupId = group.id,
                mainViewModel = mainViewModel,
                sortMode = uiState.sortMode,
                sortReversed = uiState.sortReversed,
                latencyRevision = uiState.latencyRevision,
                freezeOrder = touchingRows ||
                    pagerState.isScrollInProgress ||
                    (uiState.sortMode == ServerSortMode.LATENCY && uiState.testingGuids.isNotEmpty()) ||
                    target != null,
                locateVersion = uiState.locateVersion,
                selectedGuid = uiState.selectedGuid,
                activeGuid = uiState.activeProfile?.guid,
                isRunning = uiState.isRunning,
                isConnecting = uiState.isConnecting,
                playerPhase = player.phase,
                autoMode = player.mode == ModeButton.AUTO,
                testingGuids = uiState.testingGuids,
                locateTarget = target?.takeIf {
                    !blocked && group.id == uiState.selectedGroupId &&
                        page == pagerState.settledPage && !pagerState.isScrollInProgress
                },
                doubleColumnDisplay = uiState.doubleColumnDisplay,
                searchQuery = uiState.searchQuery,
                reordering = reordering,
                onSelectServer = onSelectServer,
                onServerCard = onRowCard,
                onResetSearch = closeSearch,
                contentPadding = remember(bottomContentPadding) { PaddingValues(bottom = bottomContentPadding + 8.dp) },
                warmup = warmup.takeUnless { open && page == pagerState.settledPage },
                animateLocate = open,
                headerContent = headerContent,
            )
        }
    }
}

@Composable
private fun BrandTitle() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_adapte_mark),
            tint = live { primary },
            contentDescription = null,
            modifier = Modifier.size(26.dp),
        )
        Text(
            text = stringResource(R.string.app_name),
            color = live { onSurface },
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun EmptyServersScreen(onAdd: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp)
            .padding(bottom = 80.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CookieFlag(
            name = "",
            size = 68.dp,
            scalloped = false,
            spin = false,
            off = true,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.player_no_servers),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            color = scheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.player_no_servers_hint),
            fontSize = 14.sp,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(
            onClick = onAdd,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = scheme.primary,
                contentColor = scheme.onPrimary,
            ),
            modifier = Modifier.heightIn(min = 48.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.player_add_subscription),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun HeaderButton(icon: Int, label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, Modifier.size(44.dp), enabled = enabled) {
        Icon(
            painterResource(icon),
            live { onSurface },
            stringResource(label),
            Modifier.alpha(if (enabled) 1f else 0.38f),
        )
    }
}

/** Compact Metrolist group chips with server count badges and a soft trailing fade before +. */
@Composable
private fun GroupChips(
    groups: List<GroupMapItem>,
    selectedIndex: Int,
    open: Boolean,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onSelect: (Int) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        Modifier
            .fillMaxWidth()
            .padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .weight(1f)
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    val fadeBrush = if (rtl) {
                        Brush.horizontalGradient(
                            0f to Color.Transparent,
                            0.12f to Color.Black,
                            1f to Color.Black,
                        )
                    } else {
                        Brush.horizontalGradient(
                            0f to Color.Black,
                            0.88f to Color.Black,
                            1f to Color.Transparent,
                        )
                    }
                    drawRect(brush = fadeBrush, blendMode = BlendMode.DstIn)
                }
                .horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            groups.forEachIndexed { index, group ->
                val edit = if (group.id.isEmpty()) null else ({ onEdit(group.id) })
                key(group.id) {
                    GroupChip(
                        name = group.remarks,
                        count = group.serverCount,
                        selected = index == selectedIndex,
                        open = open,
                        onEdit = edit,
                    ) { onSelect(index) }
                }
            }
        }
        HeaderButton(R.drawable.ic_add_24dp, R.string.acc_add, onClick = onAdd)
    }
}

@Composable
private fun GroupChip(
    name: String,
    count: Int,
    selected: Boolean,
    open: Boolean,
    onEdit: (() -> Unit)?,
    onClick: () -> Unit,
) {
    val colors = LocalLiveColors.current
    val chosen = animateFloatAsState(
        if (selected) 1f else 0f,
        MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "Chip",
    )
    val bringIntoView = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(0) }
    LaunchedEffect(selected, open) {
        if (!selected || !open) return@LaunchedEffect
        snapshotFlow { placed }.first { it }
        withFrameNanos { }
        snapshotFlow { width }.collectLatest { bringIntoView.bringIntoView() }
    }
    Row(
        Modifier
            .onPlaced { placed = true }
            .onSizeChanged { width = it.width }
            .bringIntoViewRequester(bringIntoView)
            .pressFeedback(pressedScale = 0.94f)
            .clip(CircleShape)
            .drawBehind { drawRect(lerp(colors[{ surfaceContainer }], colors[{ primary }], chosen.value)) }
            .combinedClickable(
                role = Role.Tab,
                onLongClickLabel = onEdit?.let { stringResource(R.string.group_edit) },
                onLongClick = onEdit,
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .heightIn(min = 38.dp)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = name,
            color = remember(colors) { ColorProducer { lerp(colors[{ onSurface }], colors[{ onPrimary }], chosen.value) } },
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
        if (count > 0) {
            Text(
                text = count.toString(),
                color = remember(colors) {
                    ColorProducer {
                        val base = lerp(colors[{ onSurface }], colors[{ onPrimary }], chosen.value)
                        base.copy(alpha = if (chosen.value > 0.5f) 0.78f else 0.65f)
                    }
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
            )
        }
    }
}

/** Waits a moment, because a group that is still loading looks empty too. */
@Composable
internal fun EmptyGroupText(
    searching: Boolean,
    onResetSearch: (() -> Unit)? = null,
) {
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(500)
        settled = true
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        if (settled) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(if (searching) R.string.server_nothing_found else R.string.server_group_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    color = live { onSurfaceVariant },
                    textAlign = TextAlign.Center,
                )
                if (searching && onResetSearch != null) {
                    Themed {
                        FilledTonalButton(
                            onClick = onResetSearch,
                            shape = CircleShape,
                        ) {
                            Text(text = stringResource(R.string.server_search_reset))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerListMenu(
    onAction: (MainMoreMenuAction) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        HeaderButton(R.drawable.ic_more_vert_24dp, R.string.acc_more) { expanded = true }
        if (expanded) Themed {
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                shape = RoundedCornerShape(20.dp),
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                MOBILE_LIST_MENU_ACTIONS.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(stringResource(action.labelRes)) },
                        onClick = {
                            expanded = false
                            onAction(action)
                        },
                    )
                }
            }
        }
    }
}
