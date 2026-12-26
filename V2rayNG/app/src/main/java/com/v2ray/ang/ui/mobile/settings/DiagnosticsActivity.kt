package com.v2ray.ang.ui.mobile.settings

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.main.component.DiagnosticsScreen
import com.v2ray.ang.vm.MainViewModel
import java.lang.ref.WeakReference

/**
 * Shares the live MainActivity ViewModel with DiagnosticsActivity inside the same process without
 * creating a second MainViewModel (which would send MSG_UNREGISTER_CLIENT on finish).
 */
internal object MainDiagnosticsHost {
    @Volatile
    private var ref: WeakReference<MainViewModel>? = null

    fun attach(viewModel: MainViewModel) {
        ref = WeakReference(viewModel)
    }

    fun detach(viewModel: MainViewModel) {
        if (ref?.get() === viewModel) ref = null
    }

    fun current(): MainViewModel? = ref?.get()
}

class DiagnosticsActivity : BaseComponentActivity() {

    private val fallbackViewModel: MainViewModel by viewModels {
        MainViewModel.Factory(application)
    }
    private lateinit var activeViewModel: MainViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        // Reuse MainActivity's live ViewModel when present (keeps report-only results and avoids
        // unregistering MainActivity's service client); fall back to our own after process death
        // or background destruction of MainActivity.
        activeViewModel = MainDiagnosticsHost.current() ?: fallbackViewModel
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val uiState by activeViewModel.uiState.collectAsStateWithLifecycle()
        DiagnosticsScreen(vm = activeViewModel, state = uiState, close = { finish() })
    }
}
