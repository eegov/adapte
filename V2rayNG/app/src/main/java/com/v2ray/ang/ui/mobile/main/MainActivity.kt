package com.v2ray.ang.ui.mobile.main

import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.enums.PermissionType
import com.v2ray.ang.extension.toast
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.QRCodeScanContract
import com.v2ray.ang.ui.mobile.AboutActivity
import com.v2ray.ang.ui.mobile.BackupActivity
import com.v2ray.ang.ui.mobile.CheckUpdateActivity
import com.v2ray.ang.ui.mobile.LogcatActivity
import com.v2ray.ang.ui.mobile.PerAppProxyActivity
import com.v2ray.ang.ui.mobile.RoutingSettingActivity
import com.v2ray.ang.ui.mobile.SubEditActivity
import com.v2ray.ang.ui.mobile.SubSettingActivity
import com.v2ray.ang.ui.mobile.UserAssetActivity
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppColors
import com.v2ray.ang.ui.mobile.main.component.EmbeddedSettingsHost
import com.v2ray.ang.ui.mobile.main.component.MainDestination
import com.v2ray.ang.ui.mobile.main.component.MainScreen
import com.v2ray.ang.ui.mobile.settings.AdapteSettingsActivity
import com.v2ray.ang.ui.mobile.settings.AdapteSettingsState
import com.v2ray.ang.ui.mobile.settings.DiagnosticsActivity
import com.v2ray.ang.ui.mobile.settings.MainDiagnosticsHost
import com.v2ray.ang.ui.mobile.settings.SettingsExternalActions
import com.v2ray.ang.ui.mobile.server.ProfileEditorResult
import com.v2ray.ang.ui.mobile.server.ServerCustomConfigActivity
import com.v2ray.ang.ui.mobile.server.ServerGroupActivity
import com.v2ray.ang.ui.mobile.server.ServerHttpActivity
import com.v2ray.ang.ui.mobile.server.ServerHysteria2Activity
import com.v2ray.ang.ui.mobile.server.ServerMasqueActivity
import com.v2ray.ang.ui.mobile.server.ServerProxyChainActivity
import com.v2ray.ang.ui.mobile.server.ServerShadowsocksActivity
import com.v2ray.ang.ui.mobile.server.ServerSocksActivity
import com.v2ray.ang.ui.mobile.server.ServerTrojanActivity
import com.v2ray.ang.ui.mobile.server.ServerVlessActivity
import com.v2ray.ang.ui.mobile.server.ServerVmessActivity
import com.v2ray.ang.ui.mobile.server.ServerWireguardActivity
import com.v2ray.ang.ui.mobile.subscriptions.createManualServerIntent
import com.v2ray.ang.util.Base64Util
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.MainViewModel
import com.v2ray.ang.vm.SettingsViewModel
import kotlinx.coroutines.launch

open class MainActivity : HelperBaseComponentActivity() {

    protected val mainViewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }

    private val settingsViewModel: SettingsViewModel by viewModels()
    private val adapteSettingsState: AdapteSettingsState by lazy {
        AdapteSettingsState(settingsViewModel)
    }

    private val qrScanner = registerForActivityResult(QRCodeScanContract()) { text ->
        if (text != null) mainViewModel.onAction(MainAction.ImportBatchConfig(text))
    }

    /** Set by the "Servers" button of the notification until the screen opens the list. */
    private var showServersRequested by mutableStateOf(false)

    private val requestVpnPermission =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (it.resultCode == RESULT_OK) startV2Ray()
        }

    private val profileEditorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val data = result.data ?: return@registerForActivityResult
            val action = data.getStringExtra(ProfileEditorResult.EXTRA_ACTION)
                ?: return@registerForActivityResult
            if (action != ProfileEditorResult.ACTION_SAVED &&
                action != ProfileEditorResult.ACTION_DELETED
            ) return@registerForActivityResult
            val restartService = data.getBooleanExtra(
                ProfileEditorResult.EXTRA_RESTART_SERVICE, false
            )
            val selectedProfileSaved = action == ProfileEditorResult.ACTION_SAVED &&
                    data.getStringExtra(ProfileEditorResult.EXTRA_GUID) == mainViewModel.uiState.value.selectedGuid
            mainViewModel.onAction(MainAction.RefreshGroups)
            if (restartService || selectedProfileSaved) restartRunningService()
        }

    protected val settingsActivityLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            applyPendingSettingsChanges()
        }

    private fun applyPendingSettingsChanges() {
        val restartService = SettingsChangeManager.consumeRestartService()
        val refreshGroups = SettingsChangeManager.consumeSetupGroupTab()
        mainViewModel.refreshUiSettings()
        if (refreshGroups) mainViewModel.onAction(MainAction.RefreshGroups)
        if (restartService) restartRunningService()
    }

    override val drawsLiveColors: Boolean get() = true

    override fun onCreate(savedInstanceState: Bundle?) {
        if (drawsLiveColors) AppColors.start()
        super.onCreate(savedInstanceState)
        MainDiagnosticsHost.attach(mainViewModel)
        mainViewModel.onAction(MainAction.Initialize)

        if (drawsLiveColors) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    launch { settingsViewModel.refreshSystemVpnSettingsAvailability() }
                    launch { adapteSettingsState.refreshFromStorage() }
                }
            }
        }

        checkAndRequestPermission(PermissionType.POST_NOTIFICATIONS) {}
        handleRefreshIntent(intent)
        // A recreated activity gets its old intent again, while the screen restores its own state.
        if (savedInstanceState == null) handleShowServersIntent(intent)
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) MainDiagnosticsHost.detach(mainViewModel)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRefreshIntent(intent)
        handleShowServersIntent(intent)
    }

    private fun handleShowServersIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AppConfig.EXTRA_SHOW_SERVERS, false) == true) {
            intent.removeExtra(AppConfig.EXTRA_SHOW_SERVERS)
            showServersRequested = true
        }
    }

    private fun handleRefreshIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT, false) == true) {
            intent.removeExtra(AppConfig.EXTRA_REFRESH_AFTER_IMPORT)
            mainViewModel.onAction(MainAction.RefreshGroups)
        }
    }

    @Composable
    override fun ScreenContent() {
        BackHandler { moveTaskToBack(false) }
        MainContent(mainViewModel, ::handleMainAction, ::navigateTo)
    }

    @Composable
    protected open fun MainContent(
        mainViewModel: MainViewModel,
        onAction: (MainAction) -> Unit,
        onNavigate: (MainDestination) -> Unit
    ) {
        val settingsLoading by settingsViewModel.isLoading.collectAsStateWithLifecycle()
        val systemVpnSettingsAvailable by settingsViewModel.systemVpnSettingsAvailable.collectAsStateWithLifecycle()
        val settingsHost = remember(settingsLoading, systemVpnSettingsAvailable) {
            EmbeddedSettingsHost(
                state = adapteSettingsState,
                isLoading = settingsLoading,
                systemVpnSettingsAvailable = systemVpnSettingsAvailable,
                external = SettingsExternalActions(
                    onOpenSubscriptions = { onNavigate(MainDestination.Subscriptions) },
                    onOpenAuto = { onAction(MainAction.ConfigureAutoTiers) },
                    onOpenApps = { onNavigate(MainDestination.PerAppProxy) },
                    onOpenRouting = { onNavigate(MainDestination.Routing) },
                    onOpenAssets = { onNavigate(MainDestination.UserAssets) },
                    onOpenDiagnostics = {
                        settingsActivityLauncher.launch(Intent(this, DiagnosticsActivity::class.java))
                    },
                    onOpenLogcat = { onNavigate(MainDestination.Logcat) },
                    onOpenBackup = { onNavigate(MainDestination.BackupRestore) },
                    onOpenCheckUpdate = {
                        settingsActivityLauncher.launch(
                            Intent(this, AboutActivity::class.java).putExtra(AboutActivity.EXTRA_CHECK_UPDATE, true)
                        )
                    },
                    onOpenAbout = { onNavigate(MainDestination.About) },
                    onOpenSystemVpnSettings = { settingsViewModel.openSystemVpnSettings(this) },
                    onOpenModeHelp = { settingsViewModel.openModeHelp(this) },
                ),
                onSettingsTabOpened = {
                    lifecycleScope.launch { adapteSettingsState.refreshFromStorage() }
                },
                onApplyPendingChanges = ::applyPendingSettingsChanges,
            )
        }
        MainScreen(
            mainViewModel = mainViewModel,
            onAction = onAction,
            onNavigate = onNavigate,
            settingsHost = settingsHost,
            showServersRequested = showServersRequested,
            onServersShown = { showServersRequested = false },
        )
    }

    private fun handleMainAction(action: MainAction) {
        when (action) {
            MainAction.ToggleService -> handleFabAction()
            MainAction.CancelConnecting -> mainViewModel.cancelConnecting()
            MainAction.TestCurrentServer -> handleLayoutTestClick()
            MainAction.ImportQRcode -> qrScanner.launch(Unit)
            MainAction.ImportConfigLocal -> importConfigLocal()
            is MainAction.ImportManually -> importManually(action.type)
            MainAction.CreateSubscription -> settingsActivityLauncher.launch(
                Intent(this, SubEditActivity::class.java)
            )
            MainAction.RestartService -> {
                if (mainViewModel.uiState.value.isRunning) mainViewModel.setConnecting(true)
                LauncherManager.restartServiceOrStart(this, ::requestServiceStart)
            }
            MainAction.LocateSelectedServer -> mainViewModel.triggerLocateSelectedServer()
            MainAction.ConfigureAutoTiers -> settingsActivityLauncher.launch(
                Intent(this, SubSettingActivity::class.java).putExtra(AppConfig.EXTRA_SHOW_AUTO_TIERS, true)
            )
            MainAction.Exit -> {
                LauncherManager.stopService(this)
                finishAndRemoveTask()
            }

            is MainAction.SelectServer -> setSelectServer(action.guid)
            is MainAction.EditServer -> editServer(action.guid, action.profile)
            is MainAction.EditGroup -> settingsActivityLauncher.launch(
                Intent(this, SubEditActivity::class.java).putExtra("subId", action.groupId)
            )
            else -> mainViewModel.onAction(action)
        }
    }

    private fun navigateTo(destination: MainDestination) {
        val intent = when (destination) {
            MainDestination.Subscriptions -> Intent(this, SubSettingActivity::class.java)
            MainDestination.PerAppProxy -> Intent(this, PerAppProxyActivity::class.java)
            MainDestination.Routing -> Intent(this, RoutingSettingActivity::class.java)
            MainDestination.UserAssets -> Intent(this, UserAssetActivity::class.java)
            MainDestination.Settings -> Intent(this, AdapteSettingsActivity::class.java)
            MainDestination.Logcat -> Intent(this, LogcatActivity::class.java)
            MainDestination.CheckUpdate -> Intent(this, CheckUpdateActivity::class.java)
            MainDestination.BackupRestore -> Intent(this, BackupActivity::class.java)
            MainDestination.About -> Intent(this, AboutActivity::class.java)
            MainDestination.Promotion -> {
                Utils.openUri(
                    this,
                    "${Base64Util.decode(AppConfig.APP_PROMOTION_URL)}?t=${System.currentTimeMillis()}"
                )
                return
            }
        }
        settingsActivityLauncher.launch(intent)
    }

    private fun handleFabAction() {
        if (mainViewModel.uiState.value.isRunning) {
            LauncherManager.stopService(this)
        } else {
            requestServiceStart()
        }
    }

    private fun requestServiceStart() {
        if (!SettingsManager.isVpnMode()) {
            startV2Ray()
            return
        }
        val intent = VpnService.prepare(this)
        if (intent == null) startV2Ray() else requestVpnPermission.launch(intent)
    }

    private fun handleLayoutTestClick() {
        if (mainViewModel.uiState.value.isRunning) {
            mainViewModel.testCurrentServerRealPing()
        }
    }

    private fun startV2Ray() {
        if (mainViewModel.uiState.value.selectedGuid.isNullOrEmpty()) {
            toast(R.string.title_file_chooser)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN
        ) {
            checkAndRequestPermission(PermissionType.ACCESS_LOCAL_NETWORK) {}
        }
        // A fresh start already reads the latest settings from MMKV, so drop any stale restart marker.
        SettingsChangeManager.consumeRestartService()
        mainViewModel.cancelPendingLocate()
        mainViewModel.setConnecting(true)
        if (!LauncherManager.startService(this, showStartToast = false)) mainViewModel.setConnecting(false)
    }

    private fun restartRunningService() {
        if (mainViewModel.uiState.value.isRunning) mainViewModel.setConnecting(true)
        LauncherManager.restartService(this)
    }

    private fun importManually(createConfigType: Int) {
        val intent = createManualServerIntent(
            context = this,
            createConfigType = createConfigType,
            subscriptionId = mainViewModel.uiState.value.selectedGroupId,
        )
        profileEditorLauncher.launch(intent)
    }

    private fun importConfigLocal() {
        launchFileChooser { uri ->
            if (uri == null) return@launchFileChooser
            try {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    mainViewModel.onAction(MainAction.ImportBatchConfig(reader.readText()))
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to read content from URI", e)
            }
        }
    }

    private fun editServer(guid: String, profile: ProfileItem) {
        val activityClass = when (profile.configType) {
            EConfigType.CUSTOM, EConfigType.CUSTOM_OUTBOUND -> ServerCustomConfigActivity::class.java
            EConfigType.POLICYGROUP -> ServerGroupActivity::class.java
            EConfigType.PROXYCHAIN -> ServerProxyChainActivity::class.java
            EConfigType.VMESS -> ServerVmessActivity::class.java
            EConfigType.VLESS -> ServerVlessActivity::class.java
            EConfigType.SHADOWSOCKS -> ServerShadowsocksActivity::class.java
            EConfigType.SOCKS -> ServerSocksActivity::class.java
            EConfigType.HTTP -> ServerHttpActivity::class.java
            EConfigType.TROJAN -> ServerTrojanActivity::class.java
            EConfigType.WIREGUARD -> ServerWireguardActivity::class.java
            EConfigType.HYSTERIA2 -> ServerHysteria2Activity::class.java
            EConfigType.MASQUE -> ServerMasqueActivity::class.java
            else -> ServerHttpActivity::class.java
        }
        val intent = Intent(this, activityClass).apply {
            putExtra("guid", guid)
            putExtra("isRunning", mainViewModel.uiState.value.isRunning)
            putExtra("createConfigType", profile.configType.value)
            // The main screen edits a server of any group. The editor moves a server without a group into this one.
            putExtra("subscriptionId", profile.subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID })
        }
        profileEditorLauncher.launch(intent)
    }

    private fun setSelectServer(guid: String) {
        val state = mainViewModel.uiState.value
        if (guid != state.selectedGuid) {
            val restart = state.needsRestartFor(guid, MmkvManager.getSelectServer())
            mainViewModel.updateSelectedGuid(guid)
            if (restart) restartRunningService()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            moveTaskToBack(false)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}
