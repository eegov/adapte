package com.v2ray.ang.ui.mobile.main.component

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.res.stringResource
import com.v2ray.ang.AngApplication
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

@Composable
fun MainScreen(
    mainViewModel: MainViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()
    val activity = LocalActivity.current
    var started by remember { mutableStateOf(false) }
    val currentDiagnostics by rememberUpdatedState(diagnostics)
    val currentShowSearch by rememberUpdatedState(showSearch)

    LifecycleStartEffect(mainViewModel) {
        started = true
        val visible = !currentDiagnostics
        val fromBackground = (activity?.application as? AngApplication)?.consumeMainReveal() == true
        if (visible && fromBackground && !currentShowSearch) {
            mainViewModel.onAppOpened()
        }
        mainViewModel.setMainVisible(visible)
        onStopOrDispose {
            started = false
            if (activity?.isChangingConfigurations != true) mainViewModel.setMainVisible(false)
        }
    }
    LaunchedEffect(diagnostics) {
        if (started) mainViewModel.setMainVisible(!diagnostics)
    }

    if (diagnostics) {
        DiagnosticsScreen(mainViewModel, uiState) { diagnostics = false }
    } else {
        screens.SaveableStateProvider("main") {
            MainScreenContent(
                mainViewModel = mainViewModel,
                uiState = uiState,
                showSearch = showSearch,
                onShowSearchChange = { showSearch = it },
                onDiagnostics = { diagnostics = true },
                onAction = onAction,
                onNavigate = onNavigate,
            )
        }
    }
}

@Composable
private fun MainScreenContent(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    showSearch: Boolean,
    onShowSearchChange: (Boolean) -> Unit,
    onDiagnostics: () -> Unit,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val groups = uiState.groups
    val autoTierMode by mainViewModel.autoTierMode.collectAsStateWithLifecycle()
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val isRunning = uiState.isRunning
    val active = uiState.activeProfile
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle, active?.guid) {
        if (active == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            kotlinx.coroutines.delay(400)
            while (true) {
                mainViewModel.testCurrentServerRealPing(automatic = true)
                kotlinx.coroutines.delay(30_000)
            }
        }
    }
    val displayText = when (val status = uiState.status) {
        MainStatus.Connected -> stringResource(R.string.connection_test_pending)
        is MainStatus.ConnectionTest -> if (status.result.delayMillis >= 0) {
            stringResource(R.string.server_test_delay_value, status.result.delayMillis)
        } else stringResource(R.string.diag_error)
        else -> mainViewModel.formatStatus(status)
    }
    val selectedGuid = active?.guid ?: uiState.selectedGuid
    val doubleColumnDisplay = uiState.doubleColumnDisplay
    val confirmRemove = uiState.confirmRemove
    val shareQRCodeBitmap = uiState.shareQRCodeBitmap

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val searchQuery = uiState.searchQuery
    var showDelAllConfirm by remember { mutableStateOf(false) }
    var showDelDuplicateConfirm by remember { mutableStateOf(false) }
    var showDelInvalidConfirm by remember { mutableStateOf(false) }
    var showSubscriptionUpdateDialog by remember { mutableStateOf(false) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }

    var shareTarget by remember { mutableStateOf<Triple<String, ProfileItem, Boolean>?>(null) }
    val removeServer: (String, String) -> Unit = { guid, profileName ->
        if (confirmRemove) {
            showRemoveConfirm = ServerDeleteTarget(guid, profileName)
        } else {
            onAction(MainAction.RemoveServer(guid))
        }
    }

    val pagerState = rememberPagerState(
        initialPage = 0,
        pageCount = { groups.size.coerceAtLeast(1) }
    )

    var touchingRows by remember { mutableStateOf(false) }
    val target = uiState.locateTarget
    val blocked = touchingRows || showSearch || drawerState.targetValue == DrawerValue.Open ||
        showDelAllConfirm || showDelDuplicateConfirm || showDelInvalidConfirm || showSubscriptionUpdateDialog ||
        showRemoveConfirm != null || shareTarget != null || shareQRCodeBitmap != null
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
    // Height of the floating connection bar, so the server lists can scroll clear of it.
    var bottomBarHeightPx by remember { mutableIntStateOf(0) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .drop(1)
            .collect { page ->
                val currentGroups = latestGroups
                val state = mainViewModel.uiState.value
                if (page in currentGroups.indices && state.locateTarget == null &&
                    currentGroups[page].id != state.selectedGroupId) {
                    onAction(MainAction.SelectGroup(currentGroups[page].id))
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

    if (shareTarget != null) {
        val (guid, profile, more) = shareTarget!!
        ShareMethodDialog(
            guid = guid,
            profile = profile,
            more = more,
            onDismiss = { shareTarget = null },
            onAction = onAction,
            onRemove = removeServer,
        )
    }
    if (shareQRCodeBitmap != null) {
        QRCodeDialog(bitmap = shareQRCodeBitmap, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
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

    ModalNavigationDrawer(
        drawerState = drawerState,
        modifier = Modifier.pointerInput(mainViewModel) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                mainViewModel.cancelPendingLocate()
            }
        },
        drawerContent = {
            MainDrawerContent(
                drawerState = drawerState,
                onNavigate = { route ->
                    scope.launch { drawerState.close() }
                    onNavigate(route)
                }
            )
        }
    ) {
        Scaffold(
            contentWindowInsets = ScaffoldDefaults.contentWindowInsets,
            topBar = {
                MainTopBar(
                    onDiagnostics = onDiagnostics,
                    byLatency = uiState.byLatency,
                    onToggleLatency = mainViewModel::toggleLatencyOrder,
                    canTestGroup = !uiState.isTesting && uiState.selectedGroupId.isNotEmpty(),
                    onTestGroup = { tcp -> mainViewModel.testReport(uiState.selectedGroupId, tcp) },
                    isLoading = isLoading,
                    showSearch = showSearch,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { onAction(MainAction.Search(it)) },
                    onSearchClose = {
                        onAction(MainAction.Search(""))
                        onShowSearchChange(false)
                    },
                    onSearchToggle = { show: Boolean ->
                        if (show) mainViewModel.cancelPendingLocate()
                        onShowSearchChange(show)
                    },
                    onMenuClick = {
                        mainViewModel.cancelPendingLocate()
                        scope.launch { drawerState.open() }
                    },
                    onAction = onAction,
                    onMoreMenuAction = { action ->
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
                )
            },
            floatingActionButton = {},
        ) { innerPadding ->
            val layoutDirection = LocalLayoutDirection.current
            val bottomBarHeight = with(LocalDensity.current) { bottomBarHeightPx.toDp() }

            Box(Modifier.fillMaxSize()) {
                if (groups.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            // No bottom padding: the lists run behind the floating connection bar.
                            .padding(
                                start = innerPadding.calculateStartPadding(layoutDirection),
                                top = innerPadding.calculateTopPadding(),
                                end = innerPadding.calculateEndPadding(layoutDirection)
                            )
                    ) {
                        if (groups.size > 1) {
                            GroupTabBar(
                                groups = groups,
                                selectedTabIndex = pagerState.currentPage.coerceIn(0, groups.lastIndex),
                                mainViewModel = mainViewModel,
                                onTabClick = { targetIndex ->
                                    mainViewModel.cancelPendingLocate()
                                    scope.launch {
                                        pagerState.navigateToPageOptimized(
                                            targetPage = targetIndex,
                                            animateAdjacentPage = true
                                        )
                                    }
                                }
                            )
                        }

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
                            userScrollEnabled = true,
                            beyondViewportPageCount = 1,
                            key = { page -> groups.getOrNull(page)?.id ?: "group-page-$page" }
                        ) { page ->
                            val group = groups.getOrNull(page) ?: return@HorizontalPager

                            GroupPagerPage(
                                groupId = group.id,
                                mainViewModel = mainViewModel,
                                selectedGuid = selectedGuid,
                                byLatency = uiState.byLatency,
                                latencyRevision = uiState.latencyRevision,
                                freezeOrder = touchingRows || pagerState.isScrollInProgress || uiState.isTesting ||
                                    target != null,
                                locateVersion = uiState.locateVersion,
                                locateTarget = uiState.locateTarget?.takeIf {
                                    !blocked && bottomBarHeightPx > 0 && group.id == uiState.selectedGroupId && page == pagerState.settledPage &&
                                        !pagerState.isScrollInProgress
                                },
                                doubleColumnDisplay = doubleColumnDisplay,
                                searchQuery = searchQuery,
                                onSelectServer = { guid ->
                                    mainViewModel.cancelPendingLocate()
                                    onAction(MainAction.SelectServer(guid))
                                },
                                onEditServer = { guid, profile -> onAction(MainAction.EditServer(guid, profile)) },
                                onShareServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, false)
                                },
                                onMoreServer = { guid, profile ->
                                    shareTarget = Triple(guid, profile, true)
                                },
                                onRemoveServer = removeServer,
                                contentPadding = PaddingValues(
                                    start = 0.dp,
                                    top = 0.dp,
                                    end = 0.dp,
                                    bottom = bottomBarHeight + 8.dp
                                )
                            )
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .widthIn(max = BAR_MAX_WIDTH)
                        .onSizeChanged { bottomBarHeightPx = it.height }
                ) {
                    autoTierMode?.let { mode ->
                        AutoTierToggle(mode, onAction, Modifier.padding(horizontal = 16.dp))
                    }
                    MainBottomBar(
                        displayText = displayText,
                        profileName = if (active?.missing == true) {
                            stringResource(R.string.toast_server_not_found_in_group)
                        } else active?.name.orEmpty(),
                        groupName = groups.firstOrNull { it.id.isNotEmpty() && it.id == active?.groupId }?.remarks.orEmpty(),
                        isRunning = isRunning,
                        onAction = { action ->
                            if (action == MainAction.LocateSelectedServer) onShowSearchChange(false)
                            onAction(action)
                        }
                    )
                }
            }
        }
    }
}
