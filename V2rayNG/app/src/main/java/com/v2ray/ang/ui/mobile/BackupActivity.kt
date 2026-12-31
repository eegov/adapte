package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.FileChooserHelper
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.settings.AdapteBackupScreen
import com.v2ray.ang.ui.mobile.settings.BackupActions
import com.v2ray.ang.vm.BackupViewModel
import kotlinx.coroutines.launch
import java.io.File

class BackupActivity : BaseComponentActivity() {

    private val viewModel: BackupViewModel by viewModels()
    private val files = FileChooserHelper(
        this,
        onFileSelected = { viewModel.restoreFromUri(cacheDir, it) },
        onDocumentCreated = { viewModel.exportBackupToUri(cacheDir, getString(R.string.app_name), it) }
    )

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
                saveToFile = { files.createDocument(viewModel.generateBackupFileName(getString(R.string.app_name))) },
                restoreFromFile = files::launch,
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
}
