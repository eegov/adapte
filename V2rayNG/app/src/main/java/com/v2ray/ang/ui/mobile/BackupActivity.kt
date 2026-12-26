package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.settings.AdapteBackupScreen
import com.v2ray.ang.ui.mobile.settings.BackupActions
import com.v2ray.ang.vm.BackupViewModel
import kotlinx.coroutines.launch
import java.io.File

class BackupActivity : HelperBaseComponentActivity() {

    private val viewModel: BackupViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeViewModel()
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.viewModelEvent.collect { event ->
                    when (event) {
                        is BackupViewModel.BackupViewModelEvent.ShareFile -> {
                            handleShareFile(event.filePath)
                        }

                        is BackupViewModel.BackupViewModelEvent.RestoreSuccess -> {
                            SettingsManager.initApp(this@BackupActivity)
                        }

                        else -> {}
                    }
                }
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        AdapteBackupScreen(
            viewModel = viewModel,
            actions = BackupActions(
                saveToFile = ::backupViaLocal,
                restoreFromFile = ::restoreViaLocal,
                share = { viewModel.shareBackup(cacheDir, getString(R.string.app_name)) },
                saveToWebDav = { viewModel.backupViaWebDav(cacheDir, getString(R.string.app_name)) },
                restoreFromWebDav = { viewModel.restoreViaWebDav(cacheDir) }
            ),
            onBackClick = { finish() }
        )
    }

    private fun handleShareFile(filePath: String) {
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType("application/zip")
                    .setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .putExtra(
                        Intent.EXTRA_STREAM,
                        FileProvider.getUriForFile(
                            this,
                            BuildConfig.APPLICATION_ID + ".cache",
                            File(filePath)
                        )
                    ),
                getString(R.string.title_configuration_share)
            )
        )
    }

    private fun backupViaLocal() {
        val appName = getString(R.string.app_name)
        val defaultFileName = viewModel.generateBackupFileName(appName)

        launchCreateDocument(defaultFileName) { uri ->
            if (uri != null) {
                viewModel.exportBackupToUri(cacheDir, appName, uri)
            }
        }
    }

    private fun restoreViaLocal() {
        launchFileChooser { uri ->
            if (uri != null) {
                viewModel.restoreFromUri(cacheDir, uri)
            }
        }
    }
}
