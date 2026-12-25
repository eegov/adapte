package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AngApplication
import com.v2ray.ang.dto.TierStatus
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.resolvePlayerState
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TIER_POLL_MS = 2_000L

@Composable
fun MainScreen(
    mainViewModel: MainViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
    showServersRequested: Boolean = false,
    onServersShown: () -> Unit = {},
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var showList by rememberSaveable { mutableStateOf(false) }
    // The active server is shown once per app opening. The player has no list, so the first opened list does it.
    var revealOnList by rememberSaveable { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()
    val activity = LocalActivity.current
    var started by remember { mutableStateOf(false) }
    val currentDiagnostics by rememberUpdatedState(diagnostics)
    val currentShowSearch by rememberUpdatedState(showSearch)
    val currentShowList by rememberUpdatedState(showList)

    LifecycleStartEffect(mainViewModel) {
        started = true
        val visible = !currentDiagnostics
        val fromBackground = (activity?.application as? AngApplication)?.consumeMainReveal() == true
        if (visible && fromBackground && !(currentShowList && currentShowSearch)) {
            mainViewModel.onAppOpened()
            revealOnList = !currentShowList
        }
        mainViewModel.setMainVisible(visible)
        onStopOrDispose {
            started = false
            if (activity?.isChangingConfigurations != true) mainViewModel.setMainVisible(false)
        }
    }
    LaunchedEffect(showServersRequested) {
        if (!showServersRequested) return@LaunchedEffect
        diagnostics = false
        if (!showList) {
            showList = true
            if (revealOnList) mainViewModel.onAppOpened()
            revealOnList = false
        }
        onServersShown()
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
                showList = showList,
                onShowListChange = { show ->
                    showList = show
                    if (show && revealOnList) mainViewModel.onAppOpened()
                    revealOnList = false
                },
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
    showList: Boolean,
    onShowListChange: (Boolean) -> Unit,
    showSearch: Boolean,
    onShowSearchChange: (Boolean) -> Unit,
    onDiagnostics: () -> Unit,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
) {
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val active = uiState.activeProfile
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(lifecycle, active?.guid) {
        if (active == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(400)
            while (true) {
                mainViewModel.testCurrentServerRealPing(automatic = true)
                delay(30_000)
            }
        }
    }
    val player = rememberPlayerState(mainViewModel, uiState)
    val hintAllowed = !showList && (player.phase == PlayerPhase.OFF || player.phase == PlayerPhase.CONNECTED)
    val hint = rememberModeHint(player.mode.takeIf { hintAllowed })

    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var showAdd by rememberSaveable { mutableStateOf(false) }
    if (showAdd) {
        SelectListDialog(
            options = ImportMenuAction.entries,
            optionText = { stringResource(it.labelRes) },
            onSelected = {
                showAdd = false
                onAction(it.action)
            },
            onDismiss = { showAdd = false }
        )
    }
    val screens = rememberSaveableStateHolder()

    ModalNavigationDrawer(
        drawerState = drawerState,
        // The list has its own horizontal swipes between groups.
        gesturesEnabled = !showList || drawerState.isOpen,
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
        Surface(color = MaterialTheme.colorScheme.surface) {
            ProvideTextStyle(LocalTextStyle.current.copy(letterSpacing = 0.sp)) {
                AnimatedContent(
                    targetState = showList,
                    transitionSpec = {
                        if (targetState) (slideInVertically { it / 3 } + fadeIn()) togetherWith fadeOut()
                        else fadeIn() togetherWith (slideOutVertically { it / 3 } + fadeOut())
                    },
                    label = "MainScreen"
                ) { list ->
                    screens.SaveableStateProvider(list) {
                        if (list) {
                            ServerListScreen(
                                mainViewModel = mainViewModel,
                                uiState = uiState,
                                player = player,
                                isLoading = isLoading,
                                showSearch = showSearch,
                                onShowSearchChange = onShowSearchChange,
                                onClose = {
                                    if (showSearch) {
                                        onAction(MainAction.Search(""))
                                        onShowSearchChange(false)
                                    }
                                    onShowListChange(false)
                                },
                                onDiagnostics = onDiagnostics,
                                onAction = onAction
                            )
                        } else {
                            PlayerScreen(
                                state = player,
                                hint = hint,
                                isLoading = isLoading,
                                onAction = onAction,
                                onMenu = { scope.launch { drawerState.open() } },
                                onAdd = { showAdd = true },
                                onOpenList = { onShowListChange(true) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberPlayerState(mainViewModel: MainViewModel, uiState: MainUiState): PlayerState {
    val mode by mainViewModel.autoTierMode.collectAsStateWithLifecycle()
    val canReplacePinned by mainViewModel.canReplacePinned.collectAsStateWithLifecycle()
    val profile by mainViewModel.playerProfile.collectAsStateWithLifecycle()
    LaunchedEffect(mainViewModel, uiState.selectedGuid, uiState.serversVersion) {
        // Version zero means that the groups were not read yet.
        if (uiState.serversVersion > 0) mainViewModel.loadPlayerProfile(uiState.selectedGuid)
    }
    val tier = rememberTierStatus(mainViewModel, uiState.isRunning, mode)
    return remember(uiState, profile, mode, tier, canReplacePinned) {
        resolvePlayerState(uiState, profile, mode, tier, canReplacePinned)
    }
}

/** Asks the daemon what failover is doing. A reply kept from an earlier visit says nothing about now. */
@Composable
private fun rememberTierStatus(mainViewModel: MainViewModel, running: Boolean, mode: AutoTierMode?): TierStatus? {
    val state by mainViewModel.tierState.collectAsStateWithLifecycle()
    var visitStartedAt by remember { mutableStateOf<Long?>(null) }
    val lifecycle = LocalLifecycleOwner.current
    val poll = running && (mode == AutoTierMode.AUTO || mode == AutoTierMode.PINNED)
    LaunchedEffect(lifecycle, poll) {
        if (!poll) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            visitStartedAt = SystemClock.elapsedRealtime()
            try {
                while (true) {
                    mainViewModel.requestHistory()
                    delay(TIER_POLL_MS)
                }
            } finally {
                visitStartedAt = null
            }
        }
    }
    val since = visitStartedAt ?: return null
    return state.status?.takeIf { it.respondedAtElapsedMs >= since }
}
