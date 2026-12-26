package com.v2ray.ang.ui.mobile.main.component

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.mobile.compose.LiveColors
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.live
import com.v2ray.ang.ui.mobile.compose.pressFeedback
import com.v2ray.ang.ui.mobile.compose.ramp
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.subscriptions.SubscriptionInfoCard
import com.v2ray.ang.ui.mobile.subscriptions.SubscriptionInfoSheet
import com.v2ray.ang.ui.mobile.subscriptions.announcementReadKey
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.ui.mobile.subscriptions.formatSubscriptionInfo
import com.v2ray.ang.ui.mobile.subscriptions.rememberSubscriptionFormatStrings
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val CAPSULE_MAX = 480.dp

/** Neighbour groups are composed when the first one is ready, so a swipe finds them. */
private const val NEIGHBOURS_DELAY_MS = 500L

/**
 * All servers by group. It is composed before it is opened, in small steps, and stays composed behind the main screen.
 *
 * The list moves by itself only for a locate request, see [MainUiState.locateTarget]. */
@Composable
internal fun ServerListScreen(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    player: PlayerState,
    isLoading: Boolean,
    open: Boolean,
    sheet: ListSheetState,
    showSearch: Boolean,
    onShowSearchChange: (Boolean) -> Unit,
    onAdd: () -> Unit,
    onClose: () -> Unit,
    onDiagnostics: () -> Unit,
    onAction: (MainAction) -> Unit,
    cardGuid: String?,
    onCardChange: (String?) -> Unit,
    modifier: Modifier = Modifier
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
    var showSubscriptionUpdateDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }
    var shareTarget by remember { mutableStateOf<Pair<String, ProfileItem>?>(null) }
    var readAnnouncements by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var infoGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    val formatStrings = rememberSubscriptionFormatStrings()
    val locale = currentUiLocale()
    val nowMillis = remember(groups) { System.currentTimeMillis() }
    val pagerState = rememberPagerState(
        initialPage = groups.indexOfFirst { it.id == uiState.selectedGroupId }.coerceAtLeast(0),
        pageCount = { groups.size.coerceAtLeast(1) }
    )
    var touchingRows by remember { mutableStateOf(false) }
    // The capsule floats over the lists, so they need its height to scroll clear of it.
    var capsuleHeightPx by remember { mutableIntStateOf(0) }

    val closeSearch = {
        onAction(MainAction.Search(""))
        onShowSearchChange(false)
    }
    LaunchedEffect(open) { if (!open) reordering = false }
    BackHandler(enabled = open) {
        when {
            reordering -> reordering = false
            showSearch -> closeSearch()
            else -> onClose()
        }
    }

    val target = uiState.locateTarget
    val blocked = touchingRows || showSearch || reordering ||
        showDelAllConfirm || showDelDuplicateConfirm || showDelInvalidConfirm || showSubscriptionUpdateDialog ||
        showRemoveConfirm != null || cardGuid != null || shareTarget != null || infoGroupId != null ||
        uiState.shareQRCodeBitmap != null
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
            // A previous programmatic scroll may still be unwinding. Only user input opts out.
            if (open) pagerState.animateScrollToPage(index) else pagerState.scrollToPage(index)
            if (mainViewModel.uiState.value.locateTarget === target && pagerState.settledPage == index &&
                mainViewModel.uiState.value.selectedGroupId != target.groupId) {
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
            showRemoveConfirm = showRemoveConfirm,
            onDismissRemove = { showRemoveConfirm = null },
            onConfirmRemove = { guid -> showRemoveConfirm = null; onAction(MainAction.RemoveServer(guid)) }
        )
        // The card of the main screen is shown from here too: this screen is composed behind it.
        cardGuid?.let { guid ->
            ServerCardSheet(
                guid = guid,
                uiState = uiState,
                onDismiss = { onCardChange(null) },
                onAction = onAction,
                onShare = { profile -> shareTarget = guid to profile },
                onRemove = { name ->
                    // The chosen server cannot be removed, so there is nothing to confirm: the refusal comes at once.
                    if (uiState.confirmRemove && guid != uiState.selectedGuid) showRemoveConfirm = ServerDeleteTarget(guid, name)
                    else onAction(MainAction.RemoveServer(guid))
                }
            )
        }
        shareTarget?.let { (guid, profile) ->
            ShareMethodDialog(
                guid = guid,
                profile = profile,
                more = false,
                onDismiss = { shareTarget = null },
                onAction = onAction,
                onRemove = { _, _ -> }
            )
        }
        uiState.shareQRCodeBitmap?.let {
            QRCodeDialog(bitmap = it, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
        }
        if (showSubscriptionUpdateDialog) {
            SubscriptionUpdateDialog(
                onLoadingStateChanged = { loading -> mainViewModel.setLoading(loading) },
                onUpdated = {
                    onAction(MainAction.RefreshGroups)
                    mainViewModel.refreshSelectedGuid()
                },
                onDismiss = { showSubscriptionUpdateDialog = false }
            )
        }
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

    // Stable, so a new UI state does not recompose every visible row.
    val latestState by rememberUpdatedState(uiState)
    val latestAction by rememberUpdatedState(onAction)
    val onSelectServer: (String) -> Unit = remember {
        { guid ->
            mainViewModel.cancelPendingLocate()
            latestAction(MainAction.SelectServer(guid))
            // Choosing a server means wanting to use it, like tapping a song.
            if (!latestState.isRunning && !latestState.isConnecting) latestAction(MainAction.ToggleService)
        }
    }
    val latestCardChange by rememberUpdatedState(onCardChange)
    val onServerCard: (String) -> Unit = remember { { guid -> latestCardChange(guid) } }

    Box(modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .listSurface(sheet, colors)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
        ) {
            Column(
              Modifier
                  .onSizeChanged { sheet.headerPx = it.height }
                  .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    if (reordering) {
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { reordering = false }, Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.server_reorder_done), live { primary }, fontSize = 16.sp)
                        }
                    } else {
                        HeaderButton(R.drawable.ic_expand_more_24dp, R.string.player_collapse_list, onClick = onClose)
                        Spacer(Modifier.weight(1f))
                        HeaderButton(R.drawable.ic_gauge_24dp, R.string.player_ping_group, uiState.status !is MainStatus.TestProgress) {
                            onAction(MainAction.TestRealAllServers)
                        }
                        HeaderButton(R.drawable.ic_search_24dp, R.string.acc_search) {
                            if (showSearch) closeSearch() else {
                                mainViewModel.cancelPendingLocate()
                                onShowSearchChange(true)
                            }
                        }
                        ServerListMenu(
                            byLatency = uiState.byLatency,
                            canTestGroup = !uiState.isTesting && uiState.selectedGroupId.isNotEmpty(),
                            canReorder = !uiState.byLatency && !showSearch && uiState.selectedGroupId.isNotEmpty(),
                            onDiagnostics = onDiagnostics,
                            onTestGroup = { tcp -> mainViewModel.testReport(uiState.selectedGroupId, tcp) },
                            onToggleLatency = mainViewModel::toggleLatencyOrder,
                            onReorder = { reordering = true }
                        ) { action ->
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
                                MainMoreMenuAction.SortByTestResults -> onAction(MainAction.SortByTestResults)
                                MainMoreMenuAction.TestAll -> onAction(MainAction.TestAllServers)
                                MainMoreMenuAction.TestAllRealPing -> onAction(MainAction.TestRealAllServers)
                                MainMoreMenuAction.UpdateSubscriptions -> onAction(MainAction.UpdateSubscriptions)
                                MainMoreMenuAction.UpdateSubscriptionsMore -> showSubscriptionUpdateDialog = true
                            }
                        }
                    }
                }
                LoadingLine(isLoading)
                if (showSearch) {
                    ServerSearchField(uiState.searchQuery) { onAction(MainAction.Search(it)) }
                } else {
                    GroupChips(
                        groups = groups,
                        selectedIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex.coerceAtLeast(0)),
                        open = open,
                        readAnnouncements = readAnnouncements,
                        onAdd = onAdd,
                        onEdit = { onAction(MainAction.EditGroup(it)) }
                    ) { page ->
                        mainViewModel.cancelPendingLocate()
                        scope.launch { pagerState.navigateToPageOptimized(targetPage = page) }
                    }
                }
                (uiState.status as? MainStatus.TestProgress)?.let {
                    Text(
                        mainViewModel.formatStatus(it),
                        modifier = Modifier.padding(start = 28.dp, end = 28.dp, top = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = live { onSurfaceVariant }
                    )
                }
            }
            if (groups.isEmpty()) {
                EmptyGroupText(searching = false)
                return@Column
            }
            if (!pagesReady) return@Column
            val capsuleHeight = with(LocalDensity.current) { capsuleHeightPx.toDp() }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().pointerInput(Unit) {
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
                key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
            ) { page ->
                val group = groups.getOrNull(page) ?: return@HorizontalPager
                val groupInfo = remember(group.usageInfo, nowMillis, locale, formatStrings) {
                    formatSubscriptionInfo(group.usageInfo, nowMillis, locale, formatStrings)
                }
                val groupAnnounceKey = groupInfo?.announcement?.let { announcementReadKey(group.id, it) }
                val announcementRead = groupAnnounceKey == null || groupAnnounceKey in readAnnouncements
                val headerContent: (@Composable () -> Unit)? = if (groupInfo != null && uiState.searchQuery.isEmpty()) {
                    {
                        Themed {
                            SubscriptionInfoCard(
                                info = groupInfo,
                                announcementRead = announcementRead,
                                onClick = {
                                    if (groupAnnounceKey != null && groupAnnounceKey !in readAnnouncements) {
                                        readAnnouncements = readAnnouncements + groupAnnounceKey
                                    }
                                    infoGroupId = group.id
                                },
                                modifier = Modifier.padding(bottom = 8.dp),
                            )
                        }
                    }
                } else null
                GroupPagerPage(
                    groupId = group.id,
                    mainViewModel = mainViewModel,
                    selectedGuid = uiState.activeProfile?.guid ?: uiState.selectedGuid,
                    byLatency = uiState.byLatency,
                    latencyRevision = uiState.latencyRevision,
                    freezeOrder = touchingRows || pagerState.isScrollInProgress || uiState.isTesting || target != null,
                    locateVersion = uiState.locateVersion,
                    locateTarget = target?.takeIf {
                        !blocked && capsuleHeightPx > 0 && group.id == uiState.selectedGroupId &&
                            page == pagerState.settledPage && !pagerState.isScrollInProgress
                    },
                    doubleColumnDisplay = uiState.doubleColumnDisplay,
                    searchQuery = uiState.searchQuery,
                    reordering = reordering,
                    onSelectServer = onSelectServer,
                    onServerCard = onServerCard,
                    contentPadding = remember(capsuleHeight) { PaddingValues(bottom = capsuleHeight + 8.dp) },
                    warmup = warmup.takeUnless { open && page == pagerState.settledPage },
                    animateLocate = open,
                    headerContent = headerContent,
                )
            }
        }
        ConnectionCapsule(
            state = player,
            sheet = sheet,
            onAction = { action ->
                if (action == MainAction.LocateSelectedServer) {
                    reordering = false
                    onShowSearchChange(false)
                }
                onAction(action)
            },
            onOpen = {
                reordering = false
                onClose()
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .onSizeChanged { capsuleHeightPx = it.height }
                .windowInsetsPadding(WindowInsets.navigationBars)
                .widthIn(max = CAPSULE_MAX)
                .padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 12.dp)
        )
    }
}

@Composable
private fun HeaderButton(icon: Int, label: Int, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, Modifier.size(48.dp), enabled = enabled) {
        Icon(
            painterResource(icon), live { onSurface }, stringResource(label), Modifier.alpha(if (enabled) 1f else 0.38f)
        )
    }
}

@Composable
private fun ServerSearchField(query: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    Themed {
        TextField(
            value = query,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).focusRequester(focus),
            placeholder = { Text(stringResource(R.string.server_search)) },
            singleLine = true,
            shape = CircleShape,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() })
        )
    }
}

/** The groups and, always in reach at the end, the button that adds a subscription. */
@Composable
private fun GroupChips(
    groups: List<GroupMapItem>,
    selectedIndex: Int,
    open: Boolean,
    readAnnouncements: List<String>,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onSelect: (Int) -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            groups.forEachIndexed { index, group ->
                // "All" is a view of the other groups and has nothing to edit.
                val edit = if (group.id.isEmpty()) null else ({ onEdit(group.id) })
                val announce = group.usageInfo?.announce?.trim()?.takeIf { it.isNotEmpty() }
                val hasUnreadAnnouncement = announce != null &&
                    announcementReadKey(group.id, announce) !in readAnnouncements
                key(group.id) {
                    GroupChip(
                        name = group.remarks,
                        selected = index == selectedIndex,
                        open = open,
                        hasUnreadAnnouncement = hasUnreadAnnouncement,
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
    selected: Boolean,
    open: Boolean,
    hasUnreadAnnouncement: Boolean,
    onEdit: (() -> Unit)?,
    onClick: () -> Unit
) {
    val colors = LocalLiveColors.current
    val chosen = animateFloatAsState(
        if (selected) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec(), label = "Chip"
    )
    val bringIntoView = remember { BringIntoViewRequester() }
    var placed by remember { mutableStateOf(false) }
    var width by remember { mutableIntStateOf(0) }
    LaunchedEffect(selected, open) {
        if (!selected || !open) return@LaunchedEffect
        // Until its first opening the list has no place at all, and a chip without a place cannot be scrolled to.
        snapshotFlow { placed }.first { it }
        // A list that has just been opened gets its place in this frame.
        withFrameNanos { }
        // The chip grows by its button after it is chosen.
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
                onClick = onClick
            )
            .semantics { this.selected = selected }
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            name,
            color = remember(colors) { ColorProducer { lerp(colors[{ onSurface }], colors[{ onPrimary }], chosen.value) } },
            modifier = Modifier.padding(
                start = 22.dp,
                end = when {
                    selected && onEdit != null -> 0.dp
                    !selected && hasUnreadAnnouncement -> 8.dp
                    else -> 22.dp
                },
            ),
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        if (!selected && hasUnreadAnnouncement) {
            val dotDesc = stringResource(R.string.sub_new_announcement)
            Box(
                Modifier
                    .padding(end = 18.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .drawBehind { drawRect(colors[{ primary }]) }
                    .semantics { contentDescription = dotDesc }
            )
        }
        if (selected && onEdit != null) IconButton(onClick = onEdit, Modifier.size(48.dp)) {
            Icon(
                painterResource(R.drawable.ic_edit_24dp),
                tint = live { onPrimary },
                contentDescription = stringResource(R.string.group_edit),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** The list rises out of the "Servers" bar: same color, same corners, and the finger holds its upper edge. */
private fun Modifier.listSurface(sheet: ListSheetState, colors: LiveColors): Modifier = this
    .graphicsLayer { translationY = ((1f - sheet.value) * sheet.travelPx).coerceAtLeast(0f) }
    .drawBehind {
        val part = sheet.value.coerceIn(0f, 1f)
        val radius = (1f - part) * BAR_RADIUS.toPx()
        drawRoundRect(
            lerp(colors[{ surfaceContainer }], colors[{ surface }], part),
            size = Size(size.width, size.height + radius),
            cornerRadius = CornerRadius(radius),
            alpha = ramp(part, 0f, 0.06f)
        )
    }
    // Touches must not fall through to the main screen underneath.
    .pointerInput(Unit) { }
    .graphicsLayer {
        compositingStrategy = CompositingStrategy.ModulateAlpha
        alpha = sheet.listAlpha
    }

/** Waits a moment, because a group that is still loading looks empty too. */
@Composable
internal fun EmptyGroupText(searching: Boolean) {
    var settled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(500)
        settled = true
    }
    Box(Modifier.fillMaxSize()) {
        if (settled) Text(
            stringResource(if (searching) R.string.server_nothing_found else R.string.server_group_empty),
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = live { onSurfaceVariant }
        )
    }
}

@Composable
private fun ServerListMenu(
    byLatency: Boolean,
    canTestGroup: Boolean,
    canReorder: Boolean,
    onDiagnostics: () -> Unit,
    onTestGroup: (Boolean) -> Unit,
    onToggleLatency: () -> Unit,
    onReorder: () -> Unit,
    onAction: (MainMoreMenuAction) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var chooseMethod by remember { mutableStateOf(false) }
    Box {
        HeaderButton(R.drawable.ic_more_vert_24dp, R.string.acc_more) { chooseMethod = false; expanded = true }
        if (expanded) Themed {
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.by_latency)) },
                    trailingIcon = { Checkbox(checked = byLatency, onCheckedChange = null) },
                    modifier = Modifier.semantics {
                        role = Role.Checkbox
                        toggleableState = ToggleableState(byLatency)
                    },
                    onClick = { expanded = false; onToggleLatency() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.server_reorder)) },
                    enabled = canReorder,
                    onClick = { expanded = false; onReorder() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.diag_title)) },
                    onClick = { expanded = false; onDiagnostics() }
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.diag_full_group)) },
                    enabled = canTestGroup,
                    onClick = { chooseMethod = !chooseMethod }
                )
                if (chooseMethod) {
                    listOf(false, true).forEach { tcp ->
                        DropdownMenuItem(
                            text = {
                                Text(stringResource(if (tcp) R.string.title_ping_all_server else R.string.title_real_ping_all_server))
                            },
                            enabled = canTestGroup,
                            onClick = { expanded = false; onTestGroup(tcp) }
                        )
                    }
                } else MoreMenuContent(byLatency) { action ->
                    expanded = false
                    onAction(action)
                }
            }
        }
    }
}
