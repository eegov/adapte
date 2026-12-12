package com.v2ray.ang.ui.mobile

import android.content.Intent
import android.os.Bundle
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.extension.toTrafficString
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.ui.mobile.base.BaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AppTopBar
import com.v2ray.ang.ui.mobile.compose.CollapsiblePreferenceGroupHeader
import com.v2ray.ang.ui.mobile.compose.DeleteConfirmDialog
import com.v2ray.ang.ui.mobile.compose.FormTextField
import com.v2ray.ang.ui.mobile.compose.ItemDivider
import com.v2ray.ang.ui.mobile.compose.NavigationBarsBottomPadding
import com.v2ray.ang.ui.mobile.compose.QRCodeDialog
import com.v2ray.ang.ui.mobile.compose.ReorderableListItem
import com.v2ray.ang.ui.mobile.compose.SelectListDialog
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.compose.verticalScrollbar
import com.v2ray.ang.util.Utils
import com.v2ray.ang.vm.SubscriptionsViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class SubscriptionShareAction(@StringRes val labelRes: Int) {
    QRCode(R.string.share_subscription_qrcode),
    Clipboard(R.string.share_subscription_clipboard)
}

private data class SubscriptionDeleteTarget(val guid: String, val name: String)

class SubSettingActivity : BaseComponentActivity() {
    private val viewModel: SubscriptionsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
    }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        SubSettingScreen(
            viewModel = viewModel,
            isLoading = isLoading,
            onBackClick = { finish() },
            onAddClick = { startActivity(Intent(this, SubEditActivity::class.java)) },
            onSubUpdate = { subId -> viewModel.updateSubscriptionsOnly(subId) },
            onEditSub = { subId ->
                startActivity(Intent(this, SubEditActivity::class.java).putExtra("subId", subId))
            },
            onRemoveSub = { subId -> removeSub(subId) },
            onShareQRCode = viewModel::shareQRCode,
            onShareClipboard = { url -> viewModel.shareClipboard(url) }
        )
    }

    override fun onResume() {
        super.onResume()
        viewModel.reload()
        viewModel.loadAutoTiers()
    }

    private fun removeSub(subId: String) {
        viewModel.remove(subId)
    }
}

@Composable
fun SubSettingScreen(
    viewModel: SubscriptionsViewModel,
    isLoading: Boolean,
    onBackClick: () -> Unit,
    onAddClick: () -> Unit,
    onSubUpdate: (String?) -> Unit,
    onEditSub: (String) -> Unit,
    onRemoveSub: (String) -> Unit,
    onShareQRCode: (String) -> Unit,
    onShareClipboard: (String) -> Unit
) {
    val subscriptions by viewModel.subsFlow.collectAsStateWithLifecycle()
    val autoTiers by viewModel.autoTiers.collectAsStateWithLifecycle()
    var showAutoTiers by rememberSaveable { mutableStateOf(false) }
    var tierChecked by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var tierExpanded by rememberSaveable { mutableStateOf(false) }
    var tierValues by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var announceTitle by rememberSaveable { mutableStateOf<String?>(null) }
    var announceText by rememberSaveable { mutableStateOf<String?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var removeTarget by remember { mutableStateOf<SubscriptionDeleteTarget?>(null) }
    val confirmRemove = MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false)

    var shareTarget by remember { mutableStateOf<Pair<String, String>?>(null) }
    val qrCodeBitmap by viewModel.qrCode.collectAsStateWithLifecycle()

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        viewModel.move(from.index, to.index)
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            AppTopBar(
                title = stringResource(R.string.title_sub_setting),
                onBackClick = onBackClick,
                isLoading = isLoading,
                actions = {
                    IconButton(onClick = onAddClick) {
                        Icon(painterResource(R.drawable.ic_add_24dp), contentDescription = stringResource(R.string.acc_add_subscription))
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(
                                painterResource(R.drawable.ic_more_vert_24dp),
                                contentDescription = stringResource(R.string.acc_more)
                            )
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.auto_tiers)) },
                                enabled = autoTiers != null,
                                onClick = {
                                    showMenu = false
                                    autoTiers?.let {
                                        tierChecked = ArrayList(it.groupIds)
                                        tierExpanded = false
                                        tierValues = it.draft()
                                    }
                                    showAutoTiers = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.title_sub_update)) },
                                onClick = {
                                    showMenu = false
                                    onSubUpdate(null)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.title_sub_update_more)) },
                                onClick = {
                                    showMenu = false
                                    showUpdateDialog = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScrollbar(lazyListState),
            contentPadding = NavigationBarsBottomPadding()
        ) {
            itemsIndexed(
                items = subscriptions,
                key = { _, item -> item.guid }
            ) { _, subCache ->
                ReorderableItem(reorderableState, key = subCache.guid) { isDragging ->
                    ReorderableListItem(
                        scope = this,
                        isDragging = isDragging
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = subCache.subscription.remarks,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (subCache.subscription.url.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = subCache.subscription.url,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Column(
                                    horizontalAlignment = Alignment.End,
                                    modifier = Modifier.padding(start = 8.dp)
                                ) {
                                    Row {
                                        if (subCache.subscription.url.isNotEmpty()) {
                                            IconButton(onClick = { onSubUpdate(subCache.guid) }) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_refresh_24dp),
                                                    contentDescription = stringResource(R.string.title_sub_update)
                                                )
                                            }
                                            IconButton(onClick = {
                                                shareTarget = Pair(subCache.guid, subCache.subscription.url)
                                            }) {
                                                Icon(
                                                    painter = painterResource(R.drawable.ic_share_24dp),
                                                    contentDescription = stringResource(R.string.acc_share_subscription)
                                                )
                                            }
                                        }
                                        IconButton(onClick = { onEditSub(subCache.guid) }) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_edit_24dp),
                                                contentDescription = stringResource(R.string.acc_edit)
                                            )
                                        }
                                        IconButton(onClick = {
                                            if (confirmRemove) removeTarget = SubscriptionDeleteTarget(subCache.guid, subCache.subscription.remarks)
                                            else onRemoveSub(subCache.guid)
                                        }) {
                                            Icon(
                                                painter = painterResource(R.drawable.ic_delete_24dp),
                                                contentDescription = stringResource(R.string.acc_delete)
                                            )
                                        }
                                    }
                                    if (subCache.subscription.url.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Switch(
                                            checked = subCache.subscription.enabled,
                                            onCheckedChange = { checked ->
                                                val updated = subCache.subscription.copy()
                                                updated.enabled = checked
                                                viewModel.update(subCache.guid, updated)
                                            },
                                            modifier = Modifier.scale(0.7f),
                                            colors = SwitchDefaults.colors(
                                                checkedThumbColor = MaterialTheme.colorScheme.onSecondary,
                                                checkedTrackColor = MaterialTheme.colorScheme.secondary
                                            )
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))
                            val usageInfo = subCache.subscription.usageInfo
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (usageInfo != null && usageInfo.showTraffic) {
                                    val totalText = if (usageInfo.total > 0L) {
                                        usageInfo.total.toTrafficString()
                                    } else {
                                        stringResource(R.string.sub_info_unlimited)
                                    }
                                    Text(
                                        text = stringResource(R.string.sub_info_traffic, usageInfo.used.toTrafficString(), totalText),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                                Text(
                                    text = Utils.formatTimestamp(subCache.subscription.lastUpdated),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                            val announcement = usageInfo?.announce?.takeIf { it.isNotBlank() }
                            if (announcement != null) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "${stringResource(R.string.sub_announcement)}: $announcement",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            announceTitle = subCache.subscription.remarks
                                            announceText = announcement
                                        }
                                        .padding(horizontal = 14.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    ItemDivider()
                }
            }
        }
    }

    if (shareTarget != null) {
        val (_, url) = shareTarget!!
        SelectListDialog(
            options = SubscriptionShareAction.entries,
            optionText = { stringResource(it.labelRes) },
            onSelected = { action ->
                shareTarget = null
                when (action) {
                    SubscriptionShareAction.QRCode -> onShareQRCode(url)
                    SubscriptionShareAction.Clipboard -> onShareClipboard(url)
                }
            },
            onDismiss = { shareTarget = null }
        )
    }

    // QR Code Dialog
    if (qrCodeBitmap != null) {
        QRCodeDialog(
            bitmap = qrCodeBitmap,
            onDismiss = viewModel::dismissQRCode
        )
    }

    removeTarget?.let { target ->
        DeleteConfirmDialog(
            message = stringResource(R.string.confirm_delete_subscription_group),
            itemName = target.name,
            onConfirm = {
                removeTarget = null
                onRemoveSub(target.guid)
            },
            onDismiss = { removeTarget = null }
        )
    }

    val initialTiers = autoTiers
    if (showAutoTiers && initialTiers != null) {
        val checked = tierChecked ?: ArrayList(initialTiers.groupIds).also { tierChecked = it }
        val values = tierValues ?: initialTiers.draft().also { tierValues = it }
        AutoTierDialog(
            subscriptions = subscriptions,
            checked = checked,
            expanded = tierExpanded,
            values = values,
            onCheckedChange = { tierChecked = it },
            onExpandedChange = { tierExpanded = it },
            onValuesChange = { tierValues = it },
            onDismiss = {
                showAutoTiers = false
                tierChecked = null
                tierExpanded = false
                tierValues = null
            },
            onSave = {
                viewModel.saveAutoTiers(it) {
                    showAutoTiers = false
                    tierChecked = null
                    tierExpanded = false
                    tierValues = null
                }
            }
        )
    }

    if (showUpdateDialog) {
        SubscriptionUpdateDialog(
            onLoadingStateChanged = { loading -> viewModel.setLoading(loading) },
            onUpdated = { viewModel.reload() },
            onDismiss = { showUpdateDialog = false }
        )
    }

    val currentAnnounce = announceText
    if (currentAnnounce != null) {
        val heading = announceTitle?.takeIf { it.isNotBlank() }?.let {
            "${stringResource(R.string.sub_announcement)} — $it"
        } ?: stringResource(R.string.sub_announcement)
        AlertDialog(
            onDismissRequest = {
                announceTitle = null
                announceText = null
            },
            title = { Text(heading) },
            text = { Text(currentAnnounce) },
            confirmButton = {
                TextButton(onClick = {
                    announceTitle = null
                    announceText = null
                }) {
                    Text(stringResource(android.R.string.ok))
                }
            }
        )
    }
}

@Composable
private fun AutoTierDialog(
    subscriptions: List<SubscriptionCache>,
    checked: ArrayList<String>,
    expanded: Boolean,
    values: ArrayList<String>,
    onCheckedChange: (ArrayList<String>) -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    onValuesChange: (ArrayList<String>) -> Unit,
    onDismiss: () -> Unit,
    onSave: (AutoTierSettings) -> Unit
) {
    val selected = subscriptions.map { it.guid }.filter { it in checked }.toSet()
    val settings = AutoTierSettings.fromDraft(selected, values)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.auto_tiers)) },
        text = {
            LazyColumn {
                item { Text(stringResource(R.string.auto_tiers_hint)) }
                itemsIndexed(subscriptions, key = { _, sub -> sub.guid }) { _, sub ->
                    val enabled = sub.guid in selected
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(value = enabled, role = Role.Checkbox) { value ->
                                onCheckedChange(ArrayList(if (value) selected + sub.guid else selected - sub.guid))
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(checked = enabled, onCheckedChange = null)
                        Spacer(Modifier.width(12.dp))
                        Text(sub.subscription.remarks, modifier = Modifier.weight(1f))
                    }
                }
                item {
                    CollapsiblePreferenceGroupHeader(
                        title = stringResource(R.string.title_advanced),
                        expanded = expanded,
                        onExpandedChange = onExpandedChange
                    )
                    if (!expanded && settings == null && selected.size != 1) {
                        Text(stringResource(R.string.acc_invalid_field_value), color = MaterialTheme.colorScheme.error)
                    }
                }
                if (expanded) {
                    items(AutoTierSettings.Field.entries.size) { index ->
                        val field = AutoTierSettings.Field.entries[index]
                        val value = values[index]
                        val invalid = field.parse(value) == null
                        FormTextField(
                            label = stringResource(field.labelRes()),
                            value = value,
                            onValueChange = { input ->
                                val sanitized = input.replace("\n", "").replace("\r", "")
                                onValuesChange(ArrayList(values).apply { set(index, sanitized) })
                            },
                            keyboardType = KeyboardType.Number,
                            maxLines = 1,
                            isError = invalid,
                            supportingText = if (invalid) {
                                stringResource(R.string.auto_tier_range, field.range.first, field.range.last)
                            } else null
                        )
                    }
                    item {
                        TextButton(onClick = { onValuesChange(AutoTierSettings().draft()) }) {
                            Text(stringResource(R.string.auto_tier_defaults))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { settings?.let(onSave) }, enabled = settings != null) {
                Text(stringResource(R.string.acc_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}

@StringRes
private fun AutoTierSettings.Field.labelRes(): Int = when (this) {
    AutoTierSettings.Field.INTERVAL -> R.string.auto_tier_interval
    AutoTierSettings.Field.RETRY -> R.string.auto_tier_retry
    AutoTierSettings.Field.TIMEOUT -> R.string.auto_tier_timeout
    AutoTierSettings.Field.RECOVERY -> R.string.auto_tier_recovery
    AutoTierSettings.Field.DOWNLOAD -> R.string.auto_tier_download
    AutoTierSettings.Field.SPEED -> R.string.auto_tier_speed
}
