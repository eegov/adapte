package com.v2ray.ang.ui.mobile.settings

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.extension.toast
import com.v2ray.ang.handler.LocalProxyCredentials
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun proxyRequirement(deps: SettingsDependencies): String {
    val reason = when {
        deps.hevTunEnabled -> stringResource(R.string.settings_tun_hev_section)
        deps.root -> stringResource(R.string.settings_root_proxy_title)
        deps.sharing -> stringResource(R.string.settings_root_share_title)
        else -> return stringResource(R.string.settings_proxy_enabled_sub)
    }
    return stringResource(R.string.adapte_proxy_required, reason)
}

@Composable
internal fun proxyHttpSummary(deps: SettingsDependencies) =
    stringResource(if (deps.authenticated) R.string.adapte_proxy_http_unavailable else R.string.settings_proxy_http_sub)

private class CredentialDraft(private val state: AdapteSettingsState) {
    var user by mutableStateOf(state.socksUsername)
    var password by mutableStateOf(state.socksPassword)
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
    val incomplete get() = user.isBlank() != password.isBlank()

    suspend fun submit(generate: Boolean, onSaved: () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        try {
            if (generate) {
                val next = withContext(Dispatchers.Default) { LocalProxyCredentials.generate() }
                user = next.username
                password = next.password
            } else {
                val next = LocalProxyCredentials(user.trim(), password.trim())
                failed = !state.updateCredentials(next)
                if (!failed) onSaved()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "Local proxy credential edit failed: ${e.javaClass.simpleName}")
            failed = true
        } finally {
            busy = false
        }
    }
}

@Composable
internal fun ProxyCredentialsDialog(state: AdapteSettingsState, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    // Keep the draft out of saved instance state and the recent-apps preview.
    val draft = remember(state) { CredentialDraft(state) }
    val busy = draft.busy

    AlertDialog(
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.adapte_proxy_credentials)) },
        text = {
            CredentialFields(draft) { scope.launch { draft.submit(true, onDismiss) } }
        },
        confirmButton = {
            TextButton(
                onClick = { scope.launch { draft.submit(false, onDismiss) } },
                enabled = !busy && !draft.incomplete,
            ) {
                Text(stringResource(R.string.acc_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}

@Composable
private fun CredentialFields(draft: CredentialDraft, onGenerate: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        CredentialField(stringResource(R.string.settings_proxy_user_title), draft.user, !draft.busy) {
            draft.user = it
            draft.failed = false
        }
        CredentialField(stringResource(R.string.settings_proxy_pass_title), draft.password, !draft.busy) {
            draft.password = it
            draft.failed = false
        }
        TextButton(onClick = onGenerate, enabled = !draft.busy) {
            Text(stringResource(R.string.adapte_proxy_generate))
        }
        when {
            draft.failed -> Text(stringResource(R.string.adapte_proxy_failed), color = MaterialTheme.colorScheme.error)
            draft.incomplete -> Text(stringResource(R.string.adapte_proxy_pair), color = MaterialTheme.colorScheme.error)
            draft.user.isBlank() -> Text(stringResource(R.string.adapte_proxy_anonymous))
        }
    }
}

@Composable
private fun CredentialField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    val context = LocalContext.current
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.replace("\n", "").replace("\r", "")) },
        label = { Text(label) },
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
        trailingIcon = {
            IconButton(
                enabled = enabled && value.isNotBlank(),
                onClick = { copySecret(context, label, value.trim()) },
            ) {
                Icon(painterResource(R.drawable.ic_copy), stringResource(R.string.adapte_proxy_copy, label))
            }
        },
    )
}

private fun copySecret(context: Context, label: String, value: String) {
    try {
        Utils.setSensitiveClipboard(context, value, label)
        context.toast(R.string.toast_success)
    } catch (e: RuntimeException) {
        LogUtil.w(AppConfig.TAG, "Local proxy copy failed: ${e.javaClass.simpleName}")
        context.toast(R.string.toast_failure)
    }
}
