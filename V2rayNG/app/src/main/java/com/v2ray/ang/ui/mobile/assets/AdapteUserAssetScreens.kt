package com.v2ray.ang.ui.mobile.assets

import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.AssetUrlCache
import com.v2ray.ang.extension.toastError
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteChoiceBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteInputBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteLazyPageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteNavRow
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteValueRow
import com.v2ray.ang.ui.mobile.compose.SheetChoice
import com.v2ray.ang.ui.mobile.compose.adapteRows
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.vm.AssetFileMetadata
import com.v2ray.ang.vm.UserAssetUiState
import java.text.SimpleDateFormat
import java.util.Date

private data class AdapteAssetDeleteTarget(val guid: String, val name: String) {
    companion object {
        val Saver = listSaver<AdapteAssetDeleteTarget?, String>(
            save = { target -> target?.let { listOf(it.guid, it.name) }.orEmpty() },
            restore = { list -> list.takeIf { it.size >= 2 }?.let { AdapteAssetDeleteTarget(it[0], it[1]) } },
        )
    }
}

private enum class AssetUrlSheetId { Name, Url, DeleteConfirm }

@Composable
internal fun AdapteUserAssetScreen(
    uiState: UserAssetUiState,
    isLoading: Boolean,
    geoFilesSource: String,
    geoFilesSourcesList: List<String>,
    onBackClick: () -> Unit,
    onGeoSourceSelected: (String) -> Unit,
    onAddFileClick: () -> Unit,
    onAddUrlClick: () -> Unit,
    onAddQrcodeClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onEditAsset: (String) -> Unit,
    onRemoveAsset: (String, String) -> Unit,
) {
    var showSourceSheet by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by rememberSaveable(stateSaver = AdapteAssetDeleteTarget.Saver) {
        mutableStateOf<AdapteAssetDeleteTarget?>(null)
    }
    val listState = rememberLazyListState()

    AdapteLazyPageScaffold(
        title = stringResource(R.string.title_user_asset_setting),
        onBackClick = onBackClick,
        listState = listState,
        isLoading = isLoading,
        pinned = {},
    ) {
        adapteRows(items = uiState.assets, key = { it.guid }) { item, shape ->
            AdapteAssetRow(
                item = item,
                fileMetadata = uiState.fileMetadata[item.guid],
                isDownloading = uiState.downloadingItem == item.assetUrl.remarks,
                enabled = !isLoading,
                shape = shape,
                onEdit = { onEditAsset(item.guid) },
                onDelete = { deleteTarget = AdapteAssetDeleteTarget(item.guid, item.assetUrl.remarks) },
            )
        }

        item(key = "asset_source") {
            AdapteSettingGroup {
                row { shape ->
                    AdapteNavRow(
                        title = stringResource(R.string.assets_source_title),
                        subtitle = geoFilesSource,
                        enabled = !isLoading,
                        shape = shape,
                        onClick = { showSourceSheet = true },
                    )
                }
            }
        }

        item(key = "asset_actions") {
            AdapteSettingGroup {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(if (isLoading) R.string.assets_updating else R.string.assets_update_files),
                        enabled = !isLoading,
                        shape = shape,
                        onClick = onDownloadClick,
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.assets_add_url),
                        enabled = !isLoading,
                        shape = shape,
                        onClick = onAddUrlClick,
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.assets_scan_qr),
                        enabled = !isLoading,
                        shape = shape,
                        onClick = onAddQrcodeClick,
                    )
                }
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.assets_choose_file),
                        enabled = !isLoading,
                        shape = shape,
                        onClick = onAddFileClick,
                    )
                }
            }
        }
    }

    if (showSourceSheet) {
        AdapteChoiceBottomSheet(
            title = stringResource(R.string.assets_source_title),
            options = geoFilesSourcesList.map { src -> SheetChoice(value = src, title = src) },
            selectedValue = geoFilesSource,
            onSelect = { selected ->
                showSourceSheet = false
                onGeoSourceSelected(selected)
            },
            onDismiss = { showSourceSheet = false },
        )
    }

    deleteTarget?.let { asset ->
        AdapteActionBottomSheet(
            title = asset.name,
            note = stringResource(R.string.confirm_delete_asset_file),
            confirmLabel = stringResource(R.string.acc_delete),
            onConfirm = {
                deleteTarget = null
                onRemoveAsset(asset.guid, asset.name)
            },
            onDismiss = { deleteTarget = null },
        )
    }
}

@Composable
private fun AdapteAssetRow(
    item: AssetUrlCache,
    fileMetadata: AssetFileMetadata?,
    isDownloading: Boolean,
    enabled: Boolean,
    shape: Shape,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val locale = currentUiLocale()
    val scheme = MaterialTheme.colorScheme
    val notFoundText = stringResource(R.string.msg_file_not_found)
    val metadataText = remember(fileMetadata, locale, notFoundText) {
        if (fileMetadata != null) {
            val fileSize = Formatter.formatFileSize(context, fileMetadata.length)
            val skeleton = if (DateFormat.is24HourFormat(context)) "yMMMdHm" else "yMMMdhm"
            val formattedDate = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, skeleton), locale)
                .format(Date(fileMetadata.lastModified))
            "$fileSize \u00B7 $formattedDate"
        } else {
            notFoundText
        }
    }
    val showEditButton = item.assetUrl.locked != true && item.assetUrl.url != "file"

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = scheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.assetUrl.remarks,
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = metadataText,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                )
                if (isDownloading) {
                    Spacer(modifier = Modifier.height(6.dp))
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = scheme.primary,
                    )
                }
            }
            if (showEditButton) {
                IconButton(onClick = onEdit, enabled = enabled) {
                    Icon(
                        painter = painterResource(R.drawable.ic_edit_24dp),
                        contentDescription = stringResource(R.string.acc_edit),
                        tint = scheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            IconButton(onClick = onDelete, enabled = enabled) {
                Icon(
                    painter = painterResource(R.drawable.ic_delete_24dp),
                    contentDescription = stringResource(R.string.acc_delete),
                    tint = scheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
internal fun AdapteUserAssetUrlScreen(
    editAssetId: String,
    initialRemarks: String,
    initialUrl: String,
    onBackClick: () -> Unit,
    onSave: (String, String) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val notSetLabel = stringResource(R.string.settings_not_set)
    val invalidFieldError = stringResource(R.string.acc_invalid_field_value)

    var remarks by rememberSaveable(editAssetId, initialRemarks) { mutableStateOf(initialRemarks) }
    var url by rememberSaveable(editAssetId, initialUrl) { mutableStateOf(initialUrl) }
    var activeSheetName by rememberSaveable(editAssetId) { mutableStateOf<String?>(null) }
    val activeSheet = activeSheetName?.let { name ->
        AssetUrlSheetId.entries.firstOrNull { it.name == name }
    }

    fun saveIfValid() {
        if (remarks.isBlank()) {
            context.toastError(R.string.acc_invalid_field_value)
            activeSheetName = AssetUrlSheetId.Name.name
            return
        }
        if (url.isBlank()) {
            context.toastError(R.string.toast_invalid_url)
            activeSheetName = AssetUrlSheetId.Url.name
            return
        }
        onSave(remarks.trim(), url.trim())
    }

    AdaptePageScaffold(
        title = stringResource(R.string.title_user_asset_add_url),
        onBackClick = onBackClick,
        actions = {
            IconButton(onClick = { saveIfValid() }) {
                Icon(
                    painter = painterResource(R.drawable.ic_fab_check),
                    contentDescription = stringResource(R.string.acc_save),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        },
    ) {
        AdapteSettingGroup {
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.sub_setting_remarks),
                    value = remarks.ifBlank { notSetLabel },
                    shape = shape,
                    onClick = { activeSheetName = AssetUrlSheetId.Name.name },
                )
            }
            row { shape ->
                AdapteValueRow(
                    title = stringResource(R.string.title_url),
                    value = url.ifBlank { notSetLabel },
                    shape = shape,
                    onClick = { activeSheetName = AssetUrlSheetId.Url.name },
                )
            }
        }

        if (editAssetId.isNotEmpty()) {
            AdapteSettingGroup {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.assets_delete_source),
                        danger = true,
                        shape = shape,
                        onClick = { activeSheetName = AssetUrlSheetId.DeleteConfirm.name },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
        Button(
            onClick = { saveIfValid() },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp),
            shape = CircleShape,
            contentPadding = PaddingValues(vertical = 16.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Text(
                text = stringResource(R.string.acc_save),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }

    when (activeSheet) {
        null -> Unit
        AssetUrlSheetId.Name -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.sub_setting_remarks),
                initialValue = remarks,
                onConfirm = { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return@AdapteInputBottomSheet invalidFieldError
                    remarks = trimmed
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        AssetUrlSheetId.Url -> {
            AdapteInputBottomSheet(
                title = stringResource(R.string.title_url),
                initialValue = url,
                keyboardType = KeyboardType.Uri,
                onConfirm = { raw ->
                    val trimmed = raw.trim()
                    if (trimmed.isEmpty()) return@AdapteInputBottomSheet invalidFieldError
                    url = trimmed
                    null
                },
                onDismiss = { activeSheetName = null },
            )
        }

        AssetUrlSheetId.DeleteConfirm -> {
            AdapteActionBottomSheet(
                title = initialRemarks.ifBlank { stringResource(R.string.assets_delete_source) },
                note = stringResource(R.string.confirm_delete_asset_source),
                confirmLabel = stringResource(R.string.acc_delete),
                onConfirm = {
                    activeSheetName = null
                    onDelete()
                },
                onDismiss = { activeSheetName = null },
            )
        }
    }
}
