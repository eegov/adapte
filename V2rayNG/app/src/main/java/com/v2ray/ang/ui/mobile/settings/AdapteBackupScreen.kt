package com.v2ray.ang.ui.mobile.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.WebDavConfig
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteValueRow
import com.v2ray.ang.ui.mobile.compose.ConfirmDialog
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.FormError
import com.v2ray.ang.ui.mobile.compose.SHEET_TOP_RADIUS
import com.v2ray.ang.vm.BackupViewModel
import kotlinx.coroutines.launch

/** Actions that need the activity: file pickers, the share sheet and the cache folder. */
internal class BackupActions(
    val saveToFile: () -> Unit,
    val restoreFromFile: () -> Unit,
    val share: () -> Unit,
    val saveToWebDav: () -> Unit,
    val restoreFromWebDav: () -> Unit,
)

@Composable
internal fun AdapteBackupScreen(viewModel: BackupViewModel, actions: BackupActions, onBackClick: () -> Unit) {
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val webDav by viewModel.webDavConfig.collectAsStateWithLifecycle()
    val confirmHttp by viewModel.confirmHttp.collectAsStateWithLifecycle()
    var editingWebDav by remember { mutableStateOf(false) }
    var confirmingRestore by remember { mutableStateOf(false) }
    var confirmingCleanup by remember { mutableStateOf(false) }

    AdaptePageScaffold(
        title = stringResource(R.string.settings_root_backup),
        note = stringResource(R.string.backup_note),
        isLoading = isLoading,
        onBackClick = onBackClick,
    ) {
        AdapteSettingGroup {
            row { shape ->
                AdapteActionRow(stringResource(R.string.backup_save_file), shape, actions.saveToFile)
            }
            row { shape ->
                AdapteActionRow(stringResource(R.string.backup_restore_file), shape, actions.restoreFromFile)
            }
            row { shape ->
                AdapteActionRow(stringResource(R.string.backup_share), shape, actions.share)
            }
        }
        AdapteSettingGroup(title = stringResource(R.string.backup_location_webdav)) {
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.backup_server),
                    value = webDav?.baseUrl?.ifEmpty { null } ?: stringResource(R.string.settings_not_set),
                    shape = shape,
                    onClick = { editingWebDav = true },
                )
            }
            row { shape ->
                AdapteActionRow(stringResource(R.string.backup_save), shape, actions.saveToWebDav)
            }
            row { shape ->
                AdapteActionRow(stringResource(R.string.backup_restore), shape, { confirmingRestore = true })
            }
        }
        AdapteSettingGroup {
            row { shape ->
                AdapteActionRow(
                    title = stringResource(R.string.title_profile_storage_cleanup),
                    subtitle = stringResource(R.string.summary_profile_storage_cleanup),
                    shape = shape,
                    onClick = { confirmingCleanup = true },
                )
            }
        }
    }

    if (confirmHttp) {
        ConfirmDialog(
            message = stringResource(R.string.adapte_dav_warning),
            confirmText = stringResource(R.string.adapte_dav_continue),
            onConfirm = { viewModel.answerHttpWarning(true) },
            onDismiss = { viewModel.answerHttpWarning(false) },
        )
    }
    if (confirmingRestore) {
        ConfirmDialog(
            message = stringResource(R.string.backup_restore_warning),
            confirmText = stringResource(R.string.backup_restore),
            onConfirm = actions.restoreFromWebDav,
            onDismiss = { confirmingRestore = false },
        )
    }
    if (confirmingCleanup) {
        DeleteConfirmDialog(
            message = stringResource(R.string.message_profile_storage_cleanup),
            onConfirm = viewModel::cleanupProfileStorage,
            onDismiss = { confirmingCleanup = false },
        )
    }
    if (editingWebDav) {
        WebDavSheet(
            initial = webDav,
            onSave = viewModel::saveWebDavConfig,
            onDismiss = { editingWebDav = false },
        )
    }
}

/** Reevaluate [ExperimentalMaterial3Api] when Material 3 stabilizes ModalBottomSheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WebDavSheet(
    initial: WebDavConfig?,
    onSave: (WebDavConfig, (Int?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
) {
    var url by remember { mutableStateOf(initial?.baseUrl.orEmpty()) }
    var username by remember { mutableStateOf(initial?.username.orEmpty()) }
    var password by remember { mutableStateOf(initial?.password.orEmpty()) }
    var remotePath by remember { mutableStateOf(initial?.remoteBasePath ?: "/") }
    var error by remember(url) { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()

    fun draft() = WebDavConfig(
        baseUrl = url.trim(),
        username = username.trim().ifEmpty { null },
        password = password,
        remoteBasePath = remotePath.trim().ifEmpty { AppConfig.WEBDAV_BACKUP_DIR },
    )

    fun submit() {
        if (saving) return
        val submitted = draft()
        saving = true
        onSave(submitted) { failure ->
            saving = false
            if (failure == null) {
                // Text typed while the previous version was being saved stays in the form.
                if (draft() == submitted) onDismiss()
            } else {
                error = failure
                // The reason stands above the address, and the keyboard may hide the top of the form.
                scope.launch { scroll.scrollTo(0) }
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        shape = RoundedCornerShape(topStart = SHEET_TOP_RADIUS, topEnd = SHEET_TOP_RADIUS),
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(scroll)
                .padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 24.dp),
        ) {
            Text(
                text = stringResource(R.string.title_webdav_config_setting),
                fontSize = 24.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .padding(horizontal = 12.dp)
                    .semantics { heading() },
            )
            Spacer(Modifier.height(12.dp))
            error?.let {
                Column(Modifier.padding(horizontal = 12.dp)) { FormError(stringResource(it)) }
                Spacer(Modifier.height(4.dp))
            }
            WebDavField(
                label = stringResource(R.string.title_webdav_url),
                value = url,
                onValueChange = { url = it },
                keyboardType = KeyboardType.Uri,
                isError = error != null,
            )
            WebDavField(stringResource(R.string.title_webdav_user), username, { username = it })
            WebDavField(
                label = stringResource(R.string.title_webdav_pass),
                value = password,
                onValueChange = { password = it },
                // Shown as text, like before, but kept out of keyboard suggestions.
                keyboardType = KeyboardType.Password,
            )
            WebDavField(stringResource(R.string.title_webdav_remote_path), remotePath, { remotePath = it })
            Spacer(Modifier.height(16.dp))
            Button(
                onClick = ::submit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
                shape = CircleShape,
                contentPadding = PaddingValues(vertical = 16.dp),
            ) {
                Text(
                    text = stringResource(R.string.menu_item_save_config),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun WebDavField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    isError: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        isError = isError,
        singleLine = true,
        textStyle = TextStyle(fontSize = 18.sp, color = MaterialTheme.colorScheme.onSurface),
        shape = RoundedCornerShape(20.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
    )
}
