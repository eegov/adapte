package com.v2ray.ang.ui.mobile.apps

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.v2ray.ang.R
import com.v2ray.ang.dto.AppInfo
import com.v2ray.ang.ui.mobile.compose.AdapteActionBottomSheet
import com.v2ray.ang.ui.mobile.compose.AdapteLazyPageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSearchField
import com.v2ray.ang.ui.mobile.compose.AdapteSegmentedToggle
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.AdapteSwitchRow
import com.v2ray.ang.ui.mobile.compose.AdapteVpnApplyBanner
import com.v2ray.ang.ui.mobile.compose.AppDropdownMenuItems
import com.v2ray.ang.ui.mobile.compose.adapteRows
import com.v2ray.ang.util.AppIconFetcher

private enum class AdaptePerAppMenuAction(@param:StringRes val labelRes: Int) {
    SelectAll(R.string.menu_item_select_all),
    InvertSelection(R.string.menu_item_invert_selection),
    SelectProxyApps(R.string.menu_item_select_proxy_app),
    ImportSelection(R.string.menu_item_import_proxy_app),
    ExportSelection(R.string.menu_item_export_proxy_app),
}

@Composable
internal fun AdaptePerAppProxyScreen(
    apps: List<AppInfo>,
    isLoading: Boolean,
    blacklist: Set<String>,
    perAppProxyEnabled: Boolean,
    bypassApps: Boolean,
    searchQuery: String,
    showApplyBanner: Boolean,
    onBackClick: () -> Unit,
    onApplyRestart: () -> Unit,
    onPerAppProxyChanged: (Boolean) -> Unit,
    onBypassAppsChanged: (Boolean) -> Unit,
    onToggleApp: (String) -> Unit,
    onSearch: (String) -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onSelectProxyAuto: () -> Unit,
    onImportProxyApp: () -> Unit,
    onExportProxyApp: () -> Unit,
) {
    var showMenu by remember { mutableStateOf(false) }
    var showInfoSheet by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val modeOptions = listOf(
        true to stringResource(R.string.apps_mode_bypass),
        false to stringResource(R.string.apps_mode_proxy),
    )

    AdapteLazyPageScaffold(
        title = stringResource(R.string.settings_root_apps),
        onBackClick = onBackClick,
        listState = listState,
        isLoading = isLoading,
        actions = {
            IconButton(onClick = { showInfoSheet = true }) {
                Icon(
                    painter = painterResource(R.drawable.ic_about_24dp),
                    contentDescription = stringResource(R.string.acc_per_app_proxy_information),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
            Box {
                IconButton(onClick = { showMenu = true }, enabled = !isLoading) {
                    Icon(
                        painter = painterResource(R.drawable.ic_more_vert_24dp),
                        contentDescription = stringResource(R.string.acc_more),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    AppDropdownMenuItems(AdaptePerAppMenuAction.entries, { it.labelRes }) { action ->
                        showMenu = false
                        when (action) {
                            AdaptePerAppMenuAction.SelectAll -> onSelectAll()
                            AdaptePerAppMenuAction.InvertSelection -> onInvertSelection()
                            AdaptePerAppMenuAction.SelectProxyApps -> onSelectProxyAuto()
                            AdaptePerAppMenuAction.ImportSelection -> onImportProxyApp()
                            AdaptePerAppMenuAction.ExportSelection -> onExportProxyApp()
                        }
                    }
                }
            }
        },
        pinned = {
            AdapteVpnApplyBanner(
                visible = showApplyBanner,
                message = stringResource(R.string.apps_changed_banner),
                onApply = onApplyRestart,
            )
        },
    ) {
        item(key = "per_app_enable") {
            AdapteSettingGroup {
                row { shape ->
                    AdapteSwitchRow(
                        title = stringResource(R.string.apps_enable_toggle),
                        checked = perAppProxyEnabled,
                        onCheckedChange = onPerAppProxyChanged,
                        shape = shape,
                    )
                }
            }
        }

        if (perAppProxyEnabled) {
            item(key = "per_app_mode") {
                Column(modifier = Modifier.padding(top = 16.dp)) {
                    AdapteSegmentedToggle(
                        options = modeOptions,
                        selectedValue = bypassApps,
                        onSelect = onBypassAppsChanged,
                    )
                    Text(
                        text = stringResource(
                            if (bypassApps) R.string.settings_apps_except else R.string.settings_apps_selected
                        ),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp),
                    )
                }
            }

            item(key = "per_app_search") {
                AdapteSearchField(
                    query = searchQuery,
                    onQueryChange = onSearch,
                    placeholder = stringResource(R.string.menu_item_search),
                    autoFocus = false,
                    modifier = Modifier.padding(top = 14.dp),
                )
            }

            if (apps.isEmpty() && !isLoading && searchQuery.isNotBlank()) {
                item(key = "per_app_empty") {
                    Text(
                        text = stringResource(R.string.apps_empty_search),
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 20.dp),
                    )
                }
            } else {
                adapteRows(items = apps, key = { it.packageName }) { app, shape ->
                    AdapteAppSwitchRow(
                        app = app,
                        checked = app.packageName in blacklist,
                        shape = shape,
                        onCheckedChange = { onToggleApp(app.packageName) },
                    )
                }
            }
        }
    }

    if (showInfoSheet) {
        AdapteActionBottomSheet(
            title = stringResource(R.string.settings_root_apps),
            note = stringResource(R.string.summary_pref_per_app_proxy),
            onDismiss = { showInfoSheet = false },
        )
    }
}

@Composable
private fun AdapteAppSwitchRow(
    app: AppInfo,
    checked: Boolean,
    shape: Shape,
    onCheckedChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val iconRequest = remember(app.packageName) {
        ImageRequest.Builder(context)
            .data("appicon:${app.packageName}")
            .fetcherFactory(AppIconFetcher.Factory(context))
            .build()
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            ),
        shape = shape,
        color = scheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            AsyncImage(
                model = iconRequest,
                contentDescription = null,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Fit,
                error = painterResource(R.drawable.ic_image_24dp),
                fallback = painterResource(R.drawable.ic_image_24dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.appName,
                    fontSize = 16.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = app.packageName,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = scheme.onPrimary,
                    checkedTrackColor = scheme.primary,
                    uncheckedThumbColor = scheme.onSurfaceVariant,
                    uncheckedTrackColor = scheme.surfaceContainerHighest,
                    uncheckedBorderColor = Color.Transparent,
                ),
            )
        }
    }
}
