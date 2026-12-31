package com.v2ray.ang.ui.mobile.main.component

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AngApplication
import com.v2ray.ang.R
import com.v2ray.ang.dto.TierStatus
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.ui.mobile.compose.AppColors
import com.v2ray.ang.ui.mobile.compose.AppMotion
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.NotificationBottomInsetEffect
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.Themed
import com.v2ray.ang.ui.mobile.compose.liveBackground
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.PlayerState
import com.v2ray.ang.ui.mobile.main.resolvePlayerState
import com.v2ray.ang.ui.mobile.settings.AdapteSettingsScreen
import com.v2ray.ang.ui.mobile.settings.AdapteSettingsState
import com.v2ray.ang.ui.mobile.settings.SettingsExternalActions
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
private const val TRAFFIC_POLL_MS = 1_500L
private const val SERVICE_ANSWER_MS = 700L
private val CAPSULE_MAX_WIDTH = 480.dp

/** Bottom navigation tabs of the mobile Adapté shell. */
internal enum class MainTab { SERVERS, TRAFFIC, SETTINGS }

internal fun shouldShowFloatingCapsule(tab: MainTab, phase: PlayerPhase): Boolean =
    tab != MainTab.TRAFFIC && phase != PlayerPhase.NO_SERVERS && phase != PlayerPhase.LOADING

internal fun shouldApplySettingsOnTabSwitch(current: MainTab, next: MainTab): Boolean =
    current != next && current == MainTab.SETTINGS

internal data class EmbeddedSettingsHost(
    val stateProvider: () -> AdapteSettingsState,
    val isLoading: Boolean,
    val systemVpnSettingsAvailable: Boolean,
    val external: SettingsExternalActions,
    val onSettingsResumed: suspend () -> Unit,
    val onApplyPendingChanges: () -> Unit,
)

@Composable
internal fun MainScreen(
    mainViewModel: MainViewModel,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
    settingsHost: EmbeddedSettingsHost? = null,
    showServersRequested: Boolean = false,
    onServersShown: () -> Unit = {},
) {
    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
    var diagnostics by rememberSaveable { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var selectedTabName by rememberSaveable { mutableStateOf(MainTab.SERVERS.name) }
    val selectedTab = MainTab.entries.firstOrNull { it.name == selectedTabName } ?: MainTab.SERVERS
    var revealOnServers by rememberSaveable { mutableStateOf(false) }
    val screens = rememberSaveableStateHolder()
    val activity = LocalActivity.current
    var started by remember { mutableStateOf(false) }
    val currentDiagnostics by rememberUpdatedState(diagnostics)
    val currentShowSearch by rememberUpdatedState(showSearch)
    val currentTab by rememberUpdatedState(selectedTab)
    val currentSettingsHost by rememberUpdatedState(settingsHost)
    val currentOnServersShown by rememberUpdatedState(onServersShown)

    // Plain lambda reading live MutableState so Compose strong skipping never pins a stale tab.
    val switchTab: (MainTab) -> Unit = { next ->
        val current = MainTab.entries.firstOrNull { it.name == selectedTabName } ?: MainTab.SERVERS
        if (next != current) {
            if (shouldApplySettingsOnTabSwitch(current, next)) {
                currentSettingsHost?.onApplyPendingChanges?.invoke()
            }
            selectedTabName = next.name
            if (next == MainTab.SERVERS && revealOnServers) {
                mainViewModel.onAppOpened()
                revealOnServers = false
            }
        }
    }

    LifecycleStartEffect(mainViewModel) {
        started = true
        val visible = !currentDiagnostics
        val fromBackground = (activity?.application as? AngApplication)?.consumeMainReveal() == true
        if (visible && fromBackground && !(currentTab == MainTab.SERVERS && currentShowSearch)) {
            mainViewModel.onAppOpened()
            revealOnServers = currentTab != MainTab.SERVERS
        }
        mainViewModel.setMainVisible(visible)
        onStopOrDispose {
            started = false
            if (activity?.isChangingConfigurations != true) {
                if (currentTab == MainTab.SETTINGS) {
                    currentSettingsHost?.onApplyPendingChanges?.invoke()
                }
                mainViewModel.setMainVisible(false)
            }
        }
    }

    LaunchedEffect(showServersRequested) {
        if (!showServersRequested) return@LaunchedEffect
        diagnostics = false
        switchTab(MainTab.SERVERS)
        currentOnServersShown()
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
                selectedTab = selectedTab,
                onSelectTab = switchTab,
                showSearch = showSearch,
                onShowSearchChange = { showSearch = it },
                onDiagnostics = { diagnostics = true },
                onAction = onAction,
                onNavigate = onNavigate,
                settingsHost = settingsHost,
            )
        }
    }
}

@Composable
private fun MainScreenContent(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    showSearch: Boolean,
    onShowSearchChange: (Boolean) -> Unit,
    onDiagnostics: () -> Unit,
    onAction: (MainAction) -> Unit,
    onNavigate: (MainDestination) -> Unit,
    settingsHost: EmbeddedSettingsHost?,
) {
    val isLoading by mainViewModel.isLoading.collectAsStateWithLifecycle()
    val traffic by mainViewModel.trafficStats.collectAsStateWithLifecycle()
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

    LaunchedEffect(lifecycle, uiState.isRunning) {
        if (!uiState.isRunning) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                mainViewModel.requestTrafficStats()
                delay(TRAFFIC_POLL_MS)
            }
        }
    }

    LaunchedEffect(lifecycle, selectedTab, settingsHost) {
        if (selectedTab != MainTab.SETTINGS || settingsHost == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            settingsHost.onSettingsResumed()
        }
    }

    val player = rememberPlayerState(
        mainViewModel = mainViewModel,
        uiState = uiState,
        pollHistoryAlways = selectedTab == MainTab.TRAFFIC,
    )
    val capsuleVisible = shouldShowFloatingCapsule(selectedTab, player.phase)
    var capsuleHeightPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val capsuleBottomPadding = if (capsuleVisible) {
        with(density) { capsuleHeightPx.toDp() }.coerceAtLeast(76.dp)
    } else {
        0.dp
    }

    val scope = rememberCoroutineScope()
    val tabStates = rememberSaveableStateHolder()
    var cardGuid by rememberSaveable { mutableStateOf<String?>(null) }
    var shareTarget by remember { mutableStateOf<Pair<String, ProfileItem>?>(null) }
    var showRemoveConfirm by rememberSaveable(stateSaver = ServerDeleteTarget.Saver) {
        mutableStateOf<ServerDeleteTarget?>(null)
    }
    var showAdd by rememberSaveable { mutableStateOf(false) }
    var showManualCreate by rememberSaveable { mutableStateOf(false) }
    val stringListSaver = listSaver<List<String>, String>(save = { it }, restore = { it })
    var autoIntroIds by rememberSaveable(stateSaver = stringListSaver) { mutableStateOf<List<String>>(emptyList()) }
    var autoIntroNames by rememberSaveable(stateSaver = stringListSaver) { mutableStateOf<List<String>>(emptyList()) }

    BackHandler(enabled = selectedTab != MainTab.SERVERS) {
        onSelectTab(MainTab.SERVERS)
    }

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

    NotificationBottomInsetEffect(if (capsuleVisible) 88.dp + capsuleBottomPadding else 88.dp)

    Themed {
        if (showAdd) {
            AdapteAddSheet(
                onPasteClipboard = { onAction(MainAction.ImportClipboard) },
                onScanQr = { onAction(MainAction.ImportQRcode) },
                onChooseFile = { onAction(MainAction.ImportConfigLocal) },
                onCreateManually = { showManualCreate = true },
                onDismiss = { showAdd = false },
            )
        }
        if (autoIntroIds.isNotEmpty() && autoIntroNames.isNotEmpty()) {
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
        cardGuid?.let { guid ->
            ServerCardSheet(
                guid = guid,
                uiState = uiState,
                onDismiss = { cardGuid = null },
                onAction = handleAction,
                onShare = { profile -> shareTarget = guid to profile },
                onRemove = { name ->
                    if (uiState.confirmRemove && guid != uiState.selectedGuid) {
                        showRemoveConfirm = ServerDeleteTarget(guid, name)
                    } else {
                        handleAction(MainAction.RemoveServer(guid))
                    }
                },
            )
        }
        shareTarget?.let { (guid, profile) ->
            ShareMethodDialog(
                guid = guid,
                profile = profile,
                more = false,
                onDismiss = { shareTarget = null },
                onAction = handleAction,
                onRemove = { _, _ -> },
            )
        }
        showRemoveConfirm?.let { target ->
            DeleteConfirmDialog(
                message = stringResource(R.string.confirm_delete_profile),
                itemName = target.profileName,
                onConfirm = {
                    showRemoveConfirm = null
                    handleAction(MainAction.RemoveServer(target.guid))
                },
                onDismiss = { showRemoveConfirm = null },
            )
        }
        uiState.shareQRCodeBitmap?.let {
            QRCodeDialog(bitmap = it, onDismiss = { onAction(MainAction.DismissQRCodeDialog) })
        }
    }

    val colors = LocalLiveColors.current
    val capsuleServerKey = uiState.activeProfile?.guid ?: uiState.selectedGuid.orEmpty()

    CompositionLocalProvider(
        LocalTextStyle provides LocalTextStyle.current.copy(letterSpacing = 0.sp),
        LocalContentColor provides MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(mainViewModel) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        mainViewModel.cancelPendingLocate()
                    }
                }
                .liveBackground(colors) { surface },
        ) {
            Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        (fadeIn(AppMotion.defaultEffectsSpec()) +
                            scaleIn(initialScale = 0.96f, animationSpec = AppMotion.defaultSpatialSpec()))
                            .togetherWith(
                                fadeOut(AppMotion.fastEffectsSpec()) +
                                    scaleOut(targetScale = 0.96f, animationSpec = AppMotion.fastSpatialSpec())
                            )
                    },
                    label = "MainTabTransition",
                ) { tab ->
                    tabStates.SaveableStateProvider(tab.name) {
                        when (tab) {
                            MainTab.SERVERS -> {
                                ServerListScreen(
                                    mainViewModel = mainViewModel,
                                    uiState = uiState,
                                    player = player,
                                    isLoading = isLoading,
                                    open = selectedTab == MainTab.SERVERS,
                                    showSearch = showSearch,
                                    onShowSearchChange = onShowSearchChange,
                                    onAdd = { showAdd = true },
                                    onAction = handleAction,
                                    cardOpen = cardGuid != null || shareTarget != null || showRemoveConfirm != null,
                                    onServerCard = { cardGuid = it },
                                    bottomContentPadding = capsuleBottomPadding,
                                )
                            }

                            MainTab.TRAFFIC -> {
                                Themed {
                                    TrafficTabScreen(
                                        mainViewModel = mainViewModel,
                                        uiState = uiState,
                                        state = player,
                                        traffic = traffic,
                                        isLoading = isLoading,
                                        onAction = handleAction,
                                        onAdd = { showAdd = true },
                                        onChooseServer = { onSelectTab(MainTab.SERVERS) },
                                        onOpenDiagnostics = onDiagnostics,
                                        onServerCard = uiState.playerServer(player.phase)?.let { guid -> { cardGuid = guid } },
                                    )
                                }
                            }

                            MainTab.SETTINGS -> {
                                if (settingsHost != null) {
                                    val settingsState = remember(settingsHost) { settingsHost.stateProvider() }
                                    Themed {
                                        AdapteSettingsScreen(
                                            state = settingsState,
                                            isLoading = settingsHost.isLoading,
                                            systemVpnSettingsAvailable = settingsHost.systemVpnSettingsAvailable,
                                            external = settingsHost.external,
                                            onClose = { onSelectTab(MainTab.SERVERS) },
                                            onApplyPendingChanges = settingsHost.onApplyPendingChanges,
                                            embedded = true,
                                            bottomPadding = capsuleBottomPadding,
                                        )
                                    }
                                } else {
                                    LaunchedEffect(Unit) { onNavigate(MainDestination.Settings) }
                                }
                            }
                        }
                    }
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = capsuleVisible,
                    enter = fadeIn(AppMotion.defaultEffectsSpec()) + slideInVertically(AppMotion.fastSpatialSpec()) { it / 2 },
                    exit = fadeOut(AppMotion.fastEffectsSpec()) + slideOutVertically(AppMotion.fastSpatialSpec()) { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .onSizeChanged { capsuleHeightPx = it.height }
                        .widthIn(max = CAPSULE_MAX_WIDTH)
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                ) {
                    Themed {
                        FloatingConnectionCapsule(
                            state = player,
                            traffic = traffic,
                            serverKey = capsuleServerKey,
                            onAction = handleAction,
                            onOpenTraffic = { onSelectTab(MainTab.TRAFFIC) },
                            onLocateServer = {
                                onShowSearchChange(false)
                                onSelectTab(MainTab.SERVERS)
                                handleAction(MainAction.LocateSelectedServer)
                            },
                            onChooseServer = { onSelectTab(MainTab.SERVERS) },
                        )
                    }
                }
            }

            Themed {
                MainBottomNavigationBar(
                    selectedTab = selectedTab,
                    onSelectTab = onSelectTab,
                )
            }
        }
    }
}

@Composable
private fun MainBottomNavigationBar(
    selectedTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val itemColors = NavigationBarItemDefaults.colors(
        selectedIconColor = scheme.onSecondaryContainer,
        selectedTextColor = scheme.primary,
        indicatorColor = scheme.secondaryContainer,
        unselectedIconColor = scheme.onSurfaceVariant,
        unselectedTextColor = scheme.onSurfaceVariant,
    )
    NavigationBar(
        containerColor = scheme.surface,
        tonalElevation = 0.dp,
        windowInsets = WindowInsets.navigationBars,
    ) {
        MainTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val (iconRes, labelRes) = when (tab) {
                MainTab.SERVERS -> R.drawable.ic_nav_servers_24dp to R.string.player_servers
                MainTab.TRAFFIC -> R.drawable.ic_nav_traffic_24dp to R.string.nav_traffic
                MainTab.SETTINGS -> R.drawable.ic_tune_24dp to R.string.title_settings
            }
            val label = stringResource(labelRes)
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                    )
                },
                label = {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                colors = itemColors,
            )
        }
    }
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
private fun rememberPlayerState(
    mainViewModel: MainViewModel,
    uiState: MainUiState,
    pollHistoryAlways: Boolean = false,
): PlayerState {
    val mode by mainViewModel.autoTierMode.collectAsStateWithLifecycle()
    val canReplacePinned by mainViewModel.canReplacePinned.collectAsStateWithLifecycle()
    val profile by mainViewModel.playerProfile.collectAsStateWithLifecycle()
    LaunchedEffect(mainViewModel, uiState.selectedGuid, uiState.serversVersion) {
        // Version zero means that the groups were not read yet.
        if (uiState.serversVersion > 0) mainViewModel.loadPlayerProfile(uiState.selectedGuid)
    }
    val tier = rememberTierStatus(mainViewModel, uiState.isRunning, mode, pollHistoryAlways)
    return remember(uiState, profile, mode, tier, canReplacePinned) {
        resolvePlayerState(uiState, profile, mode, tier, canReplacePinned)
    }
}

/** Asks the daemon what failover is doing. A reply kept from an earlier visit says nothing about now. */
@Composable
private fun rememberTierStatus(
    mainViewModel: MainViewModel,
    running: Boolean,
    mode: AutoTierMode?,
    pollHistoryAlways: Boolean = false,
): TierStatus? {
    val state by mainViewModel.tierState.collectAsStateWithLifecycle()
    var visitStartedAt by remember { mutableStateOf<Long?>(null) }
    val lifecycle = LocalLifecycleOwner.current
    val poll = running && (pollHistoryAlways || mode == AutoTierMode.AUTO || mode == AutoTierMode.PINNED)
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
