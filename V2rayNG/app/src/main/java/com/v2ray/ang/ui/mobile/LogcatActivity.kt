package com.v2ray.ang.ui.mobile

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.settings.AdapteLogScreen
import com.v2ray.ang.vm.LogcatViewModel
import kotlinx.coroutines.launch

class LogcatActivity : BaseComponentActivity() {
    private val viewModel: LogcatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeViewModel()
        if (lastNonConfigurationInstance == null) viewModel.loadLogcat()
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.viewModelEvent.collect { event ->
                    when (event) {
                        is LogcatViewModel.LogcatViewModelEvent.ShareLogcat -> {
                            handleShareLogcat(event.uri, event.title)
                        }

                        else -> {}
                    }
                }
            }
        }
    }

    @Composable
    override fun ScreenContent() {
        AdapteLogScreen(
            viewModel = viewModel,
            onBackClick = { finish() },
            onShare = { viewModel.shareLogcat(cacheDir) }
        )
    }

    private fun handleShareLogcat(uri: Uri, title: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TITLE, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newUri(contentResolver, title, uri)
        }

        startActivity(
            Intent.createChooser(
                shareIntent,
                getString(R.string.logcat_share)
            )
        )
    }
}
