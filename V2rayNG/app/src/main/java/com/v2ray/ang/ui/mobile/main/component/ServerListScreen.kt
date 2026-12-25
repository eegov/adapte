package com.v2ray.ang.ui.mobile.main.component

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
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
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

private val CAPSULE_MAX = 480.dp

/** All servers by group. The list moves by itself only for a locate request, see [MainUiState.locateTarget]. */
@Composable
internal fun ServerListScreen(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    player: PlayerState,
    isLoading: Boolean,
    showSearch: Boolean,
    onShowSearchChange: (Boolean) -> Unit,
    onClose: () -> Unit,
    onDiagnostics: () -> Unit,
    onAction: (MainAction) -> Unit
) {
    val groups = uiState.groups
    val scope = rememberCoroutineScope()
    var reordering by rememberSaveable { mutableStateOf(false) }
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var showSubscriptionUpdateDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }
    var actionsTarget by remember { mutableStateOf<Pair<String, ProfileItem>?>(null) }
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
    BackHandler {
        when {
            reordering -> reordering = false
            showSearch -> closeSearch()
            else -> onClose()
        }
    }

    val target = uiState.locateTarget
    val blocked = touchingRows || showSearch || reordering ||
        showDelAllConfirm || showDelDuplicateConfirm || showDelInvalidConfirm || showSubscriptionUpdateDialog ||
        showRemoveConfirm != null || actionsTarget != null || uiState.shareQRCodeBitmap != null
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
            pagerState.animateScrollToPage(index)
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
    actionsTarget?.let { (guid, profile) ->
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = true,
            onDismiss = { actionsTarget = null },
            onAction = onAction,
            onRemove = { removed, name ->
                if (uiState.confirmRemove) showRemoveConfirm = ServerDeleteTarget(removed, name)
                else onAction(MainAction.RemoveServer(removed))
            }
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

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                if (reordering) {
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { reordering = false }, Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.server_reorder_done), fontSize = 16.sp)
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
            } else if (groups.size > 1) {
                GroupChips(groups, pagerState.currentPage.coerceIn(0, groups.lastIndex)) { page ->
                    mainViewModel.cancelPendingLocate()
                    scope.launch { pagerState.navigateToPageOptimized(targetPage = page) }
                }
            }
            (uiState.status as? MainStatus.TestProgress)?.let {
                Text(
                    mainViewModel.formatStatus(it),
                    Modifier.padding(start = 28.dp, end = 28.dp, top = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (groups.isEmpty()) {
                EmptyGroupText(searching = false)
                return@Column
            }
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
                beyondViewportPageCount = 1,
                key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
            ) { page ->
                val group = groups.getOrNull(page) ?: return@HorizontalPager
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
                    onSelectServer = { guid ->
                        mainViewModel.cancelPendingLocate()
                        onAction(MainAction.SelectServer(guid))
                        // Choosing a server means wanting to use it, like tapping a song.
                        if (!uiState.isRunning && !uiState.isConnecting) onAction(MainAction.ToggleService)
                    },
                    onMoreServer = { guid, profile -> actionsTarget = guid to profile },
                    contentPadding = PaddingValues(bottom = capsuleHeight + 8.dp)
                )
            }
        }
        ConnectionCapsule(
            state = player,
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
        Icon(painterResource(icon), stringResource(label))
    }
}

@Composable
private fun ServerSearchField(query: String, onChange: (String) -> Unit) {
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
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

@Composable
private fun GroupChips(groups: List<GroupMapItem>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        groups.forEachIndexed { index, group ->
            key(group.id) {
                val selected = index == selectedIndex
                val bringIntoView = remember { BringIntoViewRequester() }
                LaunchedEffect(selected) { if (selected) bringIntoView.bringIntoView() }
                Surface(
                    modifier = Modifier
                        .bringIntoViewRequester(bringIntoView),
                    shape = CircleShape,
                    color = if (selected) scheme.primary else scheme.surfaceContainer
                ) {
                    Box(
                        Modifier
                            .selectable(selected, role = Role.Tab, onClick = { onSelect(index) })
                            .heightIn(min = 48.dp)
                            .padding(horizontal = 22.dp),
                        Alignment.Center
                    ) {
                        Text(group.remarks, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    }
                }
            }
        }
    }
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
            Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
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
