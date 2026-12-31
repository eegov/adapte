package com.v2ray.ang.vm

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.moveItem
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierAction
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierActionOutcome
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierRememberedGroups
import com.v2ray.ang.ui.mobile.subscriptions.computeAutoTierAction
import com.v2ray.ang.ui.mobile.subscriptions.reorderSubscriptionIds
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.QRCodeDecoder
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class AppliedAutoTierAction(
    val outcome: AutoTierActionOutcome,
    val saved: AutoTierSettings? = null,
)

internal fun moveSubscriptionByIdInStorage(fromId: String, toId: String): Boolean {
    val reordered = reorderSubscriptionIds(MmkvManager.decodeSubsList(), fromId, toId) ?: return false
    MmkvManager.encodeSubsList(reordered.toMutableList())
    SettingsChangeManager.makeSetupGroupTab()
    return true
}

internal fun applyAutoTierActionInStorage(action: AutoTierAction): AppliedAutoTierAction {
    val current = AutoTierSettings.load()
    val freshSubs = MmkvManager.decodeSubscriptions()
    val remembered = AutoTierRememberedGroups.load()
    val outcome = computeAutoTierAction(action, current, freshSubs, remembered)
    if (outcome !is AutoTierActionOutcome.Update) {
        return AppliedAutoTierAction(outcome)
    }
    outcome.rememberedGroups?.let { AutoTierRememberedGroups.save(it) }
    var saved = AutoTierSettings.saveDraft(outcome.settings)
    if (outcome.unpauseIfEnabling && saved.groupIds.isNotEmpty() && saved.paused) {
        saved = AutoTierSettings.setPaused(false)
    }
    return AppliedAutoTierAction(outcome, saved)
}

class SubscriptionsViewModel private constructor(application: Application, loadImmediately: Boolean) : BaseViewModel(application) {
    constructor(application: Application) : this(application, true)

    companion object {
        internal val deferredLoadFactory = viewModelFactory {
            initializer { SubscriptionsViewModel(checkNotNull(this[APPLICATION_KEY]), loadImmediately = false) }
        }
    }

    private var qrCodeJob: Job? = null
    private val _qrCode = MutableStateFlow<Bitmap?>(null)
    internal val qrCode = _qrCode.asStateFlow()
    private val subscriptions: MutableList<SubscriptionCache> =
        if (loadImmediately) MmkvManager.decodeSubscriptions().toMutableList() else mutableListOf()

    private val _subsFlow = MutableStateFlow(subscriptions.toList())
    val subsFlow: StateFlow<List<SubscriptionCache>> = _subsFlow.asStateFlow()
    private val storage = Mutex()
    private val _autoTiers = MutableStateFlow<AutoTierSettings?>(null)
    internal val autoTiers = _autoTiers.asStateFlow()
    private val _serverCreatedEvents = Channel<Unit>(Channel.BUFFERED)
    internal val serverCreatedEvents = _serverCreatedEvents.receiveAsFlow()

    internal fun notifyServerCreated() {
        _serverCreatedEvents.trySend(Unit)
    }

    internal fun loadAutoTiers(onLoaded: () -> Unit = {}) = editStoredList("load auto tiers", onSuccess = onLoaded) {
        _autoTiers.value = AutoTierSettings.load()
    }

    internal fun applyAutoTierAction(
        action: AutoTierAction,
        onApplied: (AutoTierActionOutcome) -> Unit = {},
    ) = editStoredList("apply auto tier action") {
        val applied = applyAutoTierActionInStorage(action)
        when (applied.outcome) {
            AutoTierActionOutcome.NoChange -> Unit
            AutoTierActionOutcome.NoEligibleGroups -> {
                toast(R.string.auto_no_eligible_groups)
            }
            is AutoTierActionOutcome.Update -> {
                applied.saved?.let { _autoTiers.value = it }
                MessageHelper.sendMsg2Service(app, AppConfig.MSG_TIER_PAUSE, "")
            }
        }
        onApplied(applied.outcome)
    }

    internal fun importClipboard() {
        try {
            val text = Utils.getClipboard(app)
            importBatchConfig(text)
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Subscription list: clipboard import failed", e)
            toastError(R.string.toast_failure)
        }
    }

    internal fun importBatchConfig(configText: String) {
        importBatchConfig { configText }
    }

    internal fun importConfigFile(uri: Uri) {
        importBatchConfig { app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }
    }

    private fun importBatchConfig(readText: () -> String?) {
        launchLoading {
            withContext(Dispatchers.IO) {
                try {
                    val configText = readText()
                    ensureActive()
                    // The import downloads subscriptions, so the list must stay usable meanwhile.
                    // Reordering reads the stored order and keeps the imported ones.
                    val result = AngConfigManager.importBatchWithStatus(configText, "", true)
                    if (result.saved) {
                        SettingsChangeManager.makeSetupGroupTab()
                        storage.withLock { reload() }
                    }
                    showBatchImportResult(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    LogUtil.e(AppConfig.TAG, "Subscription list: import batch config failed type=${e.javaClass.simpleName}")
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    internal fun reloadInBackground() = editStoredList("reload") { reload() }

    internal fun setEnabled(subId: String, enabled: Boolean) = editStoredList("set enabled", subId) {
        val current = MmkvManager.decodeSubscription(subId) ?: return@editStoredList
        update(subId, current.copy(enabled = enabled))
    }

    internal fun moveById(fromId: String, toId: String) = editStoredList("move", fromId) {
        if (moveSubscriptionByIdInStorage(fromId, toId)) {
            reload()
        }
    }

    internal fun removeInBackground(subId: String) = editStoredList("remove", subId) {
        // Deleting the last group can create a replacement Default group.
        if (remove(subId)) reload()
    }

    private fun editStoredList(
        operation: String,
        id: String? = null,
        onSuccess: () -> Unit = {},
        edit: () -> Unit
    ) =
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // An edit queued before an onResume reload must be visible to that reload.
                storage.withLock { withContext(Dispatchers.IO) { edit() } }
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription list: $operation failed (group=$id)", e)
                toastError(R.string.toast_failure)
            }
        }

    fun getAll(): List<SubscriptionCache> = subscriptions.toList()

    fun reload() {
        subscriptions.clear()
        subscriptions.addAll(MmkvManager.decodeSubscriptions())
        _subsFlow.value = subscriptions.toList()
    }

    fun remove(subId: String): Boolean {
        val changed = subscriptions.removeAll { it.guid == subId }
        if (changed) {
            SettingsManager.removeSubscriptionWithDefault(subId)
            SettingsChangeManager.makeSetupGroupTab()
        }
        _subsFlow.value = subscriptions.toList()
        return changed
    }

    fun update(subId: String, item: SubscriptionItem) {
        val idx = subscriptions.indexOfFirst { it.guid == subId }
        if (idx >= 0) {
            subscriptions[idx] = SubscriptionCache(subId, item)
            MmkvManager.encodeSubscription(subId, item)
        }
        _subsFlow.value = subscriptions.toList()
    }

    internal fun shareQRCode(url: String) {
        dismissQRCode()
        qrCodeJob = viewModelScope.launch {
            val bitmap = withContext(Dispatchers.Default) { QRCodeDecoder.createQRCode(url) }
            if (bitmap == null) toastError(R.string.toast_failure)
            _qrCode.value = bitmap
        }
    }

    fun shareClipboard(url: String) {
        Utils.setClipboard(app, url)
        toastSuccess(R.string.toast_success)
    }

    internal fun dismissQRCode() {
        qrCodeJob?.cancel()
        qrCodeJob = null
        _qrCode.value = null
    }

    fun move(fromPosition: Int, toPosition: Int) {
        if (subscriptions.moveItem(fromPosition, toPosition)) {
            MmkvManager.encodeSubsList(subscriptions.mapTo(mutableListOf()) { it.guid })
            SettingsChangeManager.makeSetupGroupTab()
            _subsFlow.value = subscriptions.toList()
        }
    }

    fun updateSubscriptionsOnly(subId: String? = null) {
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = subId,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = { reloadInBackground() }
        )
    }
}
