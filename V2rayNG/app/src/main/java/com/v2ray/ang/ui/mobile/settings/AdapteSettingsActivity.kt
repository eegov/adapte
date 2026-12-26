package com.v2ray.ang.ui.mobile.settings

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.ui.mobile.AboutActivity
import com.v2ray.ang.ui.mobile.BackupActivity
import com.v2ray.ang.ui.mobile.LogcatActivity
import com.v2ray.ang.ui.mobile.PerAppProxyActivity
import com.v2ray.ang.ui.mobile.RoutingSettingActivity
import com.v2ray.ang.ui.mobile.SubSettingActivity
import com.v2ray.ang.ui.mobile.UserAssetActivity
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.vm.SettingsViewModel
import kotlinx.coroutines.launch

class AdapteSettingsActivity : BaseComponentActivity() {

    private val viewModel: SettingsViewModel by viewModels()
    private lateinit var settingsState: AdapteSettingsState

    override fun onCreate(savedInstanceState: Bundle?) {
        settingsState = AdapteSettingsState(viewModel)
        super.onCreate(savedInstanceState)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch { viewModel.refreshSystemVpnSettingsAvailability() }
                launch { settingsState.refreshFromStorage() }
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        val systemVpnSettingsAvailable by viewModel.systemVpnSettingsAvailable.collectAsStateWithLifecycle()

        AdapteSettingsScreen(
            state = settingsState,
            isLoading = isLoading,
            systemVpnSettingsAvailable = systemVpnSettingsAvailable,
            external = SettingsExternalActions(
                onOpenSubscriptions = { startActivity(Intent(this, SubSettingActivity::class.java)) },
                onOpenAuto = {
                    startActivity(
                        Intent(this, SubSettingActivity::class.java)
                            .putExtra(AppConfig.EXTRA_SHOW_AUTO_TIERS, true)
                    )
                },
                onOpenApps = { startActivity(Intent(this, PerAppProxyActivity::class.java)) },
                onOpenRouting = { startActivity(Intent(this, RoutingSettingActivity::class.java)) },
                onOpenAssets = { startActivity(Intent(this, UserAssetActivity::class.java)) },
                onOpenDiagnostics = { startActivity(Intent(this, DiagnosticsActivity::class.java)) },
                onOpenLogcat = { startActivity(Intent(this, LogcatActivity::class.java)) },
                onOpenBackup = { startActivity(Intent(this, BackupActivity::class.java)) },
                onOpenCheckUpdate = {
                    startActivity(
                        Intent(this, AboutActivity::class.java)
                            .putExtra(AboutActivity.EXTRA_CHECK_UPDATE, true)
                    )
                },
                onOpenAbout = { startActivity(Intent(this, AboutActivity::class.java)) },
                onOpenSystemVpnSettings = { viewModel.openSystemVpnSettings(this) },
                onOpenModeHelp = { viewModel.openModeHelp(this) },
            ),
            onClose = { finish() },
        )
    }
}
