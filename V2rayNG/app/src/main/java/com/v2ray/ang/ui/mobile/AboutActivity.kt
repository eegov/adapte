package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.v2ray.ang.ui.TranslatorsActivity
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.settings.AdapteAboutScreen
import com.v2ray.ang.vm.AboutViewModel
import com.v2ray.ang.vm.CheckUpdateViewModel

class AboutActivity : BaseComponentActivity() {

    private val viewModel: AboutViewModel by viewModels()
    private val updateViewModel: CheckUpdateViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_CHECK_UPDATE, false)) {
            updateViewModel.checkForUpdates()
        }
    }

    @Composable
    override fun ScreenContent() {
        AdapteAboutScreen(
            about = viewModel,
            updates = updateViewModel,
            onTranslators = { startActivity(Intent(this, TranslatorsActivity::class.java)) },
            onBackClick = { finish() }
        )
    }

    companion object {
        /** Starts the update check as soon as the screen opens. */
        const val EXTRA_CHECK_UPDATE = "check_update"
    }
}
