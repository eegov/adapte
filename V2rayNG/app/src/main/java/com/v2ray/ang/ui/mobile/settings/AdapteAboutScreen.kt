package com.v2ray.ang.ui.mobile.settings

import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteInfoRow
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchRow
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.AboutViewModel
import com.v2ray.ang.vm.CheckUpdateViewModel

/** The version, updates and links. The Telegram channel of v2rayNG is left out: it supports another app. */
@Composable
internal fun AdapteAboutScreen(
    about: AboutViewModel,
    updates: CheckUpdateViewModel,
    onTranslators: () -> Unit,
    onBackClick: () -> Unit,
) {
    val context = LocalContext.current
    val isLoading by updates.isLoading.collectAsStateWithLifecycle()
    val preRelease by updates.checkPreRelease.collectAsStateWithLifecycle()
    val showUpdate by updates.showUpdateDialog.collectAsStateWithLifecycle()
    val update by updates.updateResult.collectAsStateWithLifecycle()
    var showLicenses by rememberSaveable { mutableStateOf(false) }

    AdaptePageScaffold(
        title = stringResource(R.string.title_about),
        note = stringResource(R.string.app_name) + " " + BuildConfig.VERSION_NAME,
        isLoading = isLoading,
        onBackClick = onBackClick,
    ) {
        AdapteSettingGroup {
            row { shape ->
                AdapteActionRow(
                    title = stringResource(R.string.update_check_for_update),
                    shape = shape,
                    enabled = !isLoading,
                    onClick = updates::checkForUpdates,
                )
            }
            row { shape ->
                AdapteSwitchRow(
                    title = stringResource(R.string.update_check_pre_release),
                    checked = preRelease,
                    onCheckedChange = updates::toggleCheckPreRelease,
                    shape = shape,
                )
            }
            row { shape ->
                AdapteActionRow(stringResource(R.string.title_source_code), shape, { about.openSourceCodeUrl(context) })
            }
            row { shape ->
                AdapteActionRow(stringResource(R.string.about_licenses), shape, { showLicenses = true })
            }
            row { shape ->
                AdapteInfoRow(
                    title = stringResource(R.string.about_based),
                    subtitle = "${about.upstreamVersionText} (${about.coreVersion})",
                    shape = shape,
                )
            }
        }
        AdapteSettingGroup {
            row { shape ->
                AdapteActionRow(stringResource(R.string.title_pref_feedback), shape, { about.openIssuesUrl(context) })
            }
            row { shape ->
                AdapteNavRow(stringResource(R.string.title_translators), shape, onTranslators)
            }
            row { shape ->
                AdapteActionRow(
                    title = stringResource(R.string.title_privacy_policy),
                    shape = shape,
                    onClick = { about.openPrivacyPolicyUrl(context) },
                )
            }
            row { shape ->
                AdapteInfoRow(
                    title = stringResource(R.string.about_app_id),
                    subtitle = about.appIdText,
                    shape = shape,
                )
            }
        }
    }

    update?.takeIf { showUpdate }?.let { result ->
        UpdateDialog(result, onDismiss = updates::dismissUpdateDialog) {
            result.downloadUrl?.let { Utils.openUri(context, it) }
        }
    }
    if (showLicenses) LicensesDialog { showLicenses = false }
}

@Composable
private fun UpdateDialog(result: CheckUpdateResult, onDismiss: () -> Unit, onDownload: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.update_new_version_found, result.latestVersion.orEmpty())) },
        text = {
            val scrollState = rememberScrollState()
            Text(
                text = result.releaseNotes.orEmpty(),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .verticalScrollbar(scrollState),
            )
        },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onDownload() }) { Text(stringResource(R.string.update_now)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
        containerColor = MaterialTheme.colorScheme.surface,
    )
}

@Composable
private fun LicensesDialog(onDismiss: () -> Unit) {
    var scrollOffset by rememberSaveable { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.title_oss_license)) },
        text = {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        restoreScrollAfterLoad(scrollOffset)
                        setOnScrollChangeListener { _, _, y, _, _ -> scrollOffset = y }
                        loadUrl("file:///android_asset/open_source_licenses.html")
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 300.dp)
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_ok))
            }
        },
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.padding(bottom = 60.dp)
    )
}

private fun WebView.restoreScrollAfterLoad(offset: Int) {
    if (offset == 0) return
    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            if (newProgress != 100) return
            view.webChromeClient = null
            // WebView can still shift the scroll position between load completion and the first rendered frame.
            view.postVisualStateCallback(0, object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    view.scrollTo(0, offset)
                }
            })
        }
    }
}
