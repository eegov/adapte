package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AngApplication
import com.v2ray.ang.dto.TierStatus
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.ui.mobile.compose.AppColors
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.liveBackground
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.resolvePlayerState
import com.v2ray.ang.ui.mobile.subscriptions.AdapteAddSheet
import com.v2ray.ang.ui.mobile.subscriptions.AutoIntroSheet
import com.v2ray.ang.ui.mobile.subscriptions.ManualCreateScreen
import com.v2ray.ang.vm.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val TIER_POLL_MS = 2_000L
private const val LIST_DELAY_MS = 300L
private const val SERVICE_ANSWER_MS = 700L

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

    ServerColors(mainViewModel)
    if (diagnostics) {
        Themed { DiagnosticsScreen(mainViewModel, uiState) { diagnostics = false } }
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

    val sheet = rememberListSheetState(showList)
    LaunchedEffect(showList) { sheet.follow(showList) }
    val setList: (Boolean) -> Unit = { open ->
        if (!open && showSearch) {
            onAction(MainAction.Search(""))
            onShowSearchChange(false)
        }
        if (open != showList) onShowListChange(open)
    }
    // The gesture outlives many recompositions, so it must not keep the first version of this.
    val latestSetList by rememberUpdatedState(setList)
    val flight = rememberModeFlight(player.mode, player.name, enabled = !showList && !sheet.cover.isEmpty)
    // Composing the list takes long, so it is ready before the first tap but after the first frames.
    var listWanted by remember { mutableStateOf(showList) }
    LaunchedEffect(uiState.serversVersion > 0) {
        if (uiState.serversVersion == 0L || listWanted) return@LaunchedEffect
        delay(LIST_DELAY_MS)
        listWanted = true
    }
    val scope = rememberCoroutineScope()
    val screens = rememberSaveableStateHolder()
    var cardGuid by rememberSaveable { mutableStateOf<String?>(null) }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showManualCreate by rememberSaveable { mutableStateOf(false) }
    val stringListSaver = listSaver<List<String>, String>(save = { it }, restore = { it })
    var autoIntroIds by rememberSaveable(stateSaver = stringListSaver) { mutableStateOf<List<String>>(emptyList()) }
    var autoIntroNames by rememberSaveable(stateSaver = stringListSaver) { mutableStateOf<List<String>>(emptyList()) }

    val handleAction: (MainAction) -> Unit = { action ->
        if (action == MainAction.RequestEnableAutoTiers) {
            scope.launch {
                val proposed = mainViewModel.loadProposedAutoTierGroups()
                if (proposed.isNotEmpty()) {
                    autoIntroIds = proposed.map { it.first }
                    autoIntroNames = proposed.map { it.second }
                } else {
                    onAction(MainAction.ConfigureAutoTiers)
                }
            }
        } else {
            onAction(action)
        }
    }

    if (showManualCreate) {
        Themed {
            ManualCreateScreen(
                onSelectConfigType = { configType ->
                    showManualCreate = false
                    onAction(MainAction.ImportManually(configType))
                },
                onCreateSubscription = {
                    showManualCreate = false
                    onAction(MainAction.CreateSubscription)
                },
                onBackClick = { showManualCreate = false },
            )
        }
        return
    }

    if (showAdd) Themed {
        AdapteAddSheet(
            onPasteClipboard = { onAction(MainAction.ImportClipboard) },
            onScanQr = { onAction(MainAction.ImportQRcode) },
            onChooseFile = { onAction(MainAction.ImportConfigLocal) },
            onCreateManually = { showManualCreate = true },
            onDismiss = { showAdd = false },
        )
    }
    if (autoIntroIds.isNotEmpty() && autoIntroNames.isNotEmpty()) {
        Themed {
            AutoIntroSheet(
                proposedGroupIds = autoIntroIds,
                proposedGroupNames = autoIntroNames,
                onEnable = { ids -> onAction(MainAction.EnableAutoTiers(ids)) },
                onChangeOrder = { onAction(MainAction.ConfigureAutoTiers) },
                onDismiss = {
                    autoIntroIds = emptyList()
                    autoIntroNames = emptyList()
                },
            )
        }
    }

    val colors = LocalLiveColors.current
    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(letterSpacing = 0.sp),
        LocalContentColor provides MaterialTheme.colorScheme.onSurface
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(mainViewModel) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        mainViewModel.cancelPendingLocate()
                    }
                }
                .liveBackground(colors) { surface }
                .sheetRoot(sheet)
                .sheetDrag(sheet, enabled = listWanted, onReleased = { latestSetList(it) })
        ) {
            PlayerScreen(
                state = player,
                hint = hint,
                isLoading = isLoading,
                onAction = handleAction,
                onMenu = { onNavigate(MainDestination.Settings) },
                onAdd = { showAdd = true },
                onOpenList = { setList(true) },
                modifier = Modifier.placedWhen { sheet.playerShown },
                onServerCard = uiState.playerServer(player.phase)?.let { guid -> { cardGuid = guid } },
                sheet = sheet,
                flight = flight
            )
            if (listWanted || showList) screens.SaveableStateProvider("list") {
                ServerListScreen(
                    mainViewModel = mainViewModel,
                    uiState = uiState,
                    player = player,
                    isLoading = isLoading,
                    open = showList,
                    sheet = sheet,
                    showSearch = showSearch,
                    onShowSearchChange = onShowSearchChange,
                    onAdd = { showAdd = true },
                    onClose = { setList(false) },
                    onDiagnostics = onDiagnostics,
                    onAction = handleAction,
                    cardGuid = cardGuid,
                    onCardChange = { cardGuid = it },
                    modifier = Modifier.placedWhen { sheet.listShown }
                )
            }
            // Both move in root coordinates, which start at the left in every language.
            FlyingCover(player, sheet, flight, Modifier.align(AbsoluteAlignment.TopLeft))
            ModeBadge(flight, sheet, Modifier.align(AbsoluteAlignment.TopLeft))
        }
    }
}

/** The flag of the main screen on its way to the flag of the capsule. Lies above both and never takes touches. */
@Composable
private fun FlyingCover(player: PlayerState, sheet: ListSheetState, flight: ModeFlight, modifier: Modifier) {
    if (sheet.cover.isEmpty) return
    val side = with(LocalDensity.current) { sheet.cover.width.toDp() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    FlagCover(
        name = player.name,
        phase = player.phase,
        pinned = player.mode.isPinned,
        visible = sheet.coverShown,
        atRest = sheet.atPlayer,
        round = { sheet.fold },
        flagCode = player.flagCode,
        modifier = modifier
            .placedWhen { sheet.coverShown }
            .size(side)
            .graphicsLayer {
                val place = sheet.flagPlace(CAPSULE_FLAG_INSET.toPx(), CAPSULE_FLAG_FACE.toPx(), rtl)
                translationX = place.center.x - size.width / 2
                translationY = place.center.y - size.height / 2
                val zoom = place.width / sheet.cover.width * flight.coverScale
                scaleX = zoom
                scaleY = zoom
                rotationZ = flight.coverTurn
                // Hands over to the exact flag of the capsule.
                alpha = sheet.coverAlpha
            }
    )
}

/**
 * Gray while the VPN is off, then the flag of the running server. A connection attempt keeps the colors.
 * Also follows the service while another screen of the app covers this one, because that screen has the same colors.
 */
@Composable
private fun ServerColors(mainViewModel: MainViewModel) {
    LaunchedEffect(mainViewModel) {
        var settled = false
        mainViewModel.uiState
            .map { state ->
                val active = state.activeProfile
                Triple(
                    state.isRunning,
                    state.isConnecting,
                    active?.let { it.name to ExitCountryStore.resolveFlagCode(it.name, it.exitCountry) }
                )
            }
            .distinctUntilChanged()
            .collectLatest { (running, connecting, active) ->
                if (connecting) return@collectLatest
                if (running) {
                    if (active != null && active.first.isNotEmpty()) AppColors.showServer(active.first, active.second)
                } else {
                    // A new screen knows nothing until the service answers. Do not flash gray in between.
                    if (!settled) delay(SERVICE_ANSWER_MS)
                    AppColors.showOff()
                }
                settled = true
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
