package com.v2ray.ang.ui.mobile

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.helper.QRCodeScanContract
import com.v2ray.ang.ui.mobile.base.HelperBaseComponentActivity
import com.v2ray.ang.ui.mobile.compose.AdapteActionRow
import com.v2ray.ang.ui.mobile.compose.AdapteDraggableNavRow
import com.v2ray.ang.ui.mobile.compose.AdapteLazyPageScaffold
import com.v2ray.ang.ui.mobile.compose.AdaptePageScaffold
import com.v2ray.ang.ui.mobile.compose.AdapteSettingGroup
import com.v2ray.ang.ui.mobile.compose.SubscriptionUpdateDialog
import com.v2ray.ang.ui.mobile.compose.groupRowShape
import com.v2ray.ang.ui.mobile.subscriptions.AdapteAddSheet
import com.v2ray.ang.ui.mobile.subscriptions.ManualCreateScreen
import com.v2ray.ang.ui.mobile.subscriptions.createManualServerIntent
import com.v2ray.ang.ui.mobile.subscriptions.currentUiLocale
import com.v2ray.ang.ui.mobile.subscriptions.formatLatestLastUpdated
import com.v2ray.ang.ui.mobile.subscriptions.formatSubscriptionListSubtitle
import com.v2ray.ang.ui.mobile.subscriptions.rememberSubscriptionFormatStrings
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.vm.SubscriptionsViewModel
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class SubsListItemKey { Actions }

class SubSettingActivity : HelperBaseComponentActivity() {
    private val viewModel: SubscriptionsViewModel by viewModels()

    private val qrScanner = registerForActivityResult(QRCodeScanContract()) { text ->
        if (text != null) viewModel.importBatchConfig(text)
    }

    private val profileEditorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                SettingsChangeManager.makeSetupGroupTab()
                viewModel.notifyServerCreated()
            }
        }

    @Composable
    override fun ScreenContent() {
        val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
        SubSettingScreen(
            viewModel = viewModel,
            autoTiersOnly = intent.getBooleanExtra(AppConfig.EXTRA_SHOW_AUTO_TIERS, false),
            isLoading = isLoading,
            onBackClick = { finish() },
            onPasteClipboard = { viewModel.importClipboard() },
            onScanQr = { qrScanner.launch(Unit) },
            onChooseFile = ::importConfigLocal,
            onCreateServer = { configType ->
                profileEditorLauncher.launch(createManualServerIntent(this, configType, ""))
            },
            onCreateSubscription = {
                startActivity(Intent(this, SubEditActivity::class.java))
            },
            onSubUpdate = { subId -> viewModel.updateSubscriptionsOnly(subId) },
            onEditSub = { subId ->
                startActivity(Intent(this, SubEditActivity::class.java).putExtra("subId", subId))
            },
        )
    }

    override fun onResume() {
        super.onResume()
        viewModel.reloadInBackground()
        viewModel.loadAutoTiers()
    }

    private fun importConfigLocal() {
        launchFileChooser { uri ->
            if (uri == null) return@launchFileChooser
            try {
                contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    viewModel.importBatchConfig(reader.readText())
                }
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to read content from URI", e)
            }
        }
    }
}

@Composable
fun SubSettingScreen(
    viewModel: SubscriptionsViewModel,
    autoTiersOnly: Boolean,
    isLoading: Boolean,
    onBackClick: () -> Unit,
    onPasteClipboard: () -> Unit,
    onScanQr: () -> Unit,
    onChooseFile: () -> Unit,
    onCreateServer: (Int) -> Unit,
    onCreateSubscription: () -> Unit,
    onSubUpdate: (String?) -> Unit,
    onEditSub: (String) -> Unit,
) {
    val subscriptions by viewModel.subsFlow.collectAsStateWithLifecycle()
    val autoTiers by viewModel.autoTiers.collectAsStateWithLifecycle()
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var showManualCreate by rememberSaveable { mutableStateOf(false) }
    var showUpdateDialog by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(viewModel) {
        viewModel.serverCreatedEvents.collect {
            showManualCreate = false
        }
    }

    if (autoTiersOnly) {
        val loaded = autoTiers
        if (loaded == null) {
            AdaptePageScaffold(
                title = stringResource(R.string.auto_tier_mode_auto),
                isLoading = true,
                onBackClick = onBackClick,
            ) {
                Box {}
            }
            return
        }
        AutoTierScreen(
            subscriptions = subscriptions,
            settings = loaded,
            onDismiss = onBackClick,
            onAction = { action -> viewModel.applyAutoTierAction(action) },
        )
        return
    }

    if (showManualCreate) {
        ManualCreateScreen(
            onSelectConfigType = onCreateServer,
            onBackClick = { showManualCreate = false },
            onCreateSubscription = {
                showManualCreate = false
                onCreateSubscription()
            },
        )
        return
    }

    val formatStrings = rememberSubscriptionFormatStrings()
    val locale = currentUiLocale()
    val nowMillis = remember(subscriptions) { System.currentTimeMillis() }
    val hasUrlSubscriptions = remember(subscriptions) {
        subscriptions.any { it.subscription.url.isNotBlank() }
    }
    val hasUpdatableSubscriptions = remember(subscriptions) {
        subscriptions.any { it.subscription.enabled && it.subscription.url.isNotBlank() }
    }
    val latestUpdatedSubtitle = remember(subscriptions, nowMillis, locale, formatStrings) {
        formatLatestLastUpdated(subscriptions, nowMillis, locale, formatStrings)
    }

    val lazyListState = rememberLazyListState()
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromId = from.key as? String ?: return@rememberReorderableLazyListState
        val toId = to.key as? String ?: return@rememberReorderableLazyListState
        viewModel.moveById(fromId, toId).join()
    }
    val moveUpLabel = stringResource(R.string.server_move_up)
    val moveDownLabel = stringResource(R.string.server_move_down)

    AdapteLazyPageScaffold(
        title = stringResource(R.string.settings_root_subs),
        note = if (subscriptions.isEmpty()) stringResource(R.string.subs_empty_note) else null,
        isLoading = isLoading,
        listState = lazyListState,
        onBackClick = onBackClick,
    ) {
        if (subscriptions.isNotEmpty()) {
            val count = subscriptions.size
            itemsIndexed(
                items = subscriptions,
                key = { _, item -> item.guid },
            ) { index, subCache ->
                ReorderableItem(reorderableState, key = subCache.guid) { isDragging ->
                    val subtitle = formatSubscriptionListSubtitle(
                        sub = subCache.subscription,
                        nowMillis = nowMillis,
                        locale = locale,
                        strings = formatStrings,
                    )
                    AdapteDraggableNavRow(
                        title = subCache.subscription.remarks,
                        subtitle = subtitle,
                        shape = groupRowShape(index, count),
                        shadowElevation = if (isDragging) 4.dp else 0.dp,
                        dragHandleModifier = Modifier.draggableHandle(),
                        modifier = Modifier.padding(bottom = if (index < count - 1) 3.dp else 0.dp),
                        onClick = { onEditSub(subCache.guid) },
                        moveUpAction = if (index > 0) {
                            moveUpLabel to {
                                viewModel.moveById(subCache.guid, subscriptions[index - 1].guid)
                                true
                            }
                        } else null,
                        moveDownAction = if (index < count - 1) {
                            moveDownLabel to {
                                viewModel.moveById(subCache.guid, subscriptions[index + 1].guid)
                                true
                            }
                        } else null,
                    )
                }
            }
        }

        item(key = SubsListItemKey.Actions) {
            AdapteSettingGroup {
                row { shape ->
                    AdapteActionRow(
                        title = stringResource(R.string.player_add_subscription),
                        shape = shape,
                        onClick = { showAddSheet = true },
                    )
                }
                if (hasUrlSubscriptions) {
                    row { shape ->
                        AdapteActionRow(
                            title = stringResource(R.string.subs_update_all),
                            subtitle = latestUpdatedSubtitle,
                            enabled = !isLoading,
                            shape = shape,
                            onClick = { onSubUpdate(null) },
                        )
                    }
                }
                if (hasUpdatableSubscriptions) {
                    row { shape ->
                        AdapteActionRow(
                            title = stringResource(R.string.subs_update_selective),
                            enabled = !isLoading,
                            shape = shape,
                            onClick = { showUpdateDialog = true },
                        )
                    }
                }
            }
        }
    }

    if (showAddSheet) {
        AdapteAddSheet(
            onPasteClipboard = onPasteClipboard,
            onScanQr = onScanQr,
            onChooseFile = onChooseFile,
            onCreateManually = { showManualCreate = true },
            onDismiss = { showAddSheet = false },
        )
    }

    if (showUpdateDialog) {
        SubscriptionUpdateDialog(
            onLoadingStateChanged = { loading -> viewModel.setLoading(loading) },
            onUpdated = { viewModel.reloadInBackground() },
            onDismiss = { showUpdateDialog = false },
        )
    }
}
