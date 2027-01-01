package com.v2ray.ang.ui.mobile.compose

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.settings.MainDiagnosticsHost

/**
 * True only when the VPN daemon is actively running and not mid-restart/connecting, so an ordered
 * restart broadcast has a registered daemon receiver.
 */
@Composable
internal fun rememberCanApplyVpnRestart(): Boolean {
    val host = MainDiagnosticsHost.current() ?: return false
    val state by host.uiState.collectAsStateWithLifecycle()
    return state.isRunning && !state.isConnecting
}

/**
 * Sends an ordered restart broadcast to the active daemon and consumes [SettingsChangeManager]
 * only if the daemon actually handled the restart AND no newer edit arrived while the broadcast
 * was in flight.
 */
internal fun applyPendingVpnRestart(
    context: Context,
    sendRestart: (Context, (Boolean) -> Unit) -> Unit = { ctx, onResult ->
        MessageHelper.sendMsg2ServiceForResult(
            ctx = ctx,
            what = AppConfig.MSG_STATE_RESTART,
            content = LauncherManager.RELOAD_PROFILE,
            onResult = onResult,
        )
    },
    clearIfUnchanged: () -> Boolean,
) {
    val appContext = context.applicationContext ?: context
    sendRestart(appContext) { handled ->
        if (handled && clearIfUnchanged()) {
            SettingsChangeManager.consumeRestartService()
            val host = MainDiagnosticsHost.current()
            if (host?.uiState?.value?.isRunning == true) {
                host.setConnecting(true)
            }
        }
    }
}

/** Pinned banner offering immediate VPN restart after changing per-app or routing settings. */
@Composable
internal fun AdapteVpnApplyBanner(
    visible: Boolean,
    message: String,
    onApply: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
        modifier = modifier,
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = scheme.secondaryContainer,
            contentColor = scheme.onSecondaryContainer,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = message,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = onApply,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = scheme.primary,
                        contentColor = scheme.onPrimary,
                    ),
                    modifier = Modifier.heightIn(min = 38.dp),
                ) {
                    Text(
                        text = stringResource(R.string.vpn_apply_now),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
