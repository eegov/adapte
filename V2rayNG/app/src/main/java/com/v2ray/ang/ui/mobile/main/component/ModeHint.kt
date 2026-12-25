package com.v2ray.ang.ui.mobile.main.component

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalAccessibilityManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.mobile.main.ModeButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val HINT_MS = 4_500L

/** Each mode is explained once in the lifetime of the installation. */
internal enum class ModeHint(val mode: ModeButton, @param:StringRes val text: Int, private val key: String) {
    AUTO(ModeButton.AUTO, R.string.player_hint_auto, AppConfig.PREF_HINT_AUTO_SHOWN),
    PINNED(ModeButton.PINNED, R.string.player_hint_pinned, AppConfig.PREF_HINT_PINNED_SHOWN);

    /** Reads and writes storage. True only for the first caller. */
    fun takeFirstTime(): Boolean {
        if (MmkvManager.decodeSettingsBool(key, false)) return false
        return MmkvManager.encodeSettings(key, true)
    }
}

/** Returns the hint to show now. [mode] is null while the screen cannot show one. A rotation keeps the hint. */
@Composable
internal fun rememberModeHint(mode: ModeButton?): ModeHint? {
    var shown by rememberSaveable { mutableStateOf<ModeHint?>(null) }
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(mode) {
        val hint = ModeHint.entries.find { it.mode == mode }
        if (shown != hint) {
            shown = null
            if (hint == null || !withContext(Dispatchers.IO) { hint.takeFirstTime() }) return@LaunchedEffect
            shown = hint
        }
        if (hint == null) return@LaunchedEffect
        delay(accessibility?.calculateRecommendedTimeoutMillis(HINT_MS, containsText = true) ?: HINT_MS)
        shown = null
    }
    return shown?.takeIf { it.mode == mode }
}
