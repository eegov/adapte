package com.v2ray.ang.vm

import android.app.Application
import android.graphics.Bitmap
import android.text.TextUtils
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsChangeManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.QRCodeDecoder
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class SubscriptionEditError { Url, Interval }

internal fun SubscriptionItem.invalidSettings(): SubscriptionEditError? = when {
    url.isNotEmpty() && (!Utils.isValidUrl(url) || (!allowInsecureUrl && !Utils.isValidSubUrl(url))) -> SubscriptionEditError.Url
    autoUpdate && updateInterval < AppConfig.SUBSCRIPTION_MIN_INTERVAL_MINUTES -> SubscriptionEditError.Interval
    else -> null
}

internal fun SubscriptionItem.withSubscriptionMetadata(current: SubscriptionItem): SubscriptionItem =
    copy(addedTime = current.addedTime, lastUpdated = current.lastUpdated, usageInfo = current.usageInfo)

class SubEditViewModel(application: Application) : BaseViewModel(application) {

    sealed interface SubEditViewModelEvent : ViewModelEvent {
        object SaveSuccess : SubEditViewModelEvent
        object DeleteSuccess : SubEditViewModelEvent
    }

    private val saveMutex = Mutex()
    private var isDeleted = false
    private var editRevision = 0L
    private var qrCodeJob: Job? = null
    private val _qrCode = MutableStateFlow<Bitmap?>(null)
    internal val qrCode: StateFlow<Bitmap?> = _qrCode.asStateFlow()
    private val _editedItem = MutableStateFlow<SubscriptionItem?>(null)
    internal val editedItem: StateFlow<SubscriptionItem?> = _editedItem.asStateFlow()
    private val _profileSuggestions = MutableStateFlow<List<String>>(emptyList())
    internal val profileSuggestions: StateFlow<List<String>> = _profileSuggestions.asStateFlow()
    private val _serverCreatedEvents = Channel<Unit>(Channel.BUFFERED)
    internal val serverCreatedEvents = _serverCreatedEvents.receiveAsFlow()

    internal fun notifyServerCreated() {
        _serverCreatedEvents.trySend(Unit)
    }

    fun getProfileSuggestions(): List<String> {
        return SettingsManager.getProfileRemarks(
            excludeConfigTypes = setOf(
                EConfigType.CUSTOM,
                EConfigType.CUSTOM_OUTBOUND,
                EConfigType.POLICYGROUP,
                EConfigType.PROXYCHAIN,
            )
        )
    }

    fun loadSubscription(subId: String): SubscriptionItem {
        return MmkvManager.decodeSubscription(subId) ?: SubscriptionItem()
    }

    fun saveSubscription(editSubId: String, subItem: SubscriptionItem) {
        saveEditedSubscription(editSubId, subItem, preserveMetadata = false)
    }

    private fun persistSubscription(editSubId: String, subItem: SubscriptionItem) {
        if (TextUtils.isEmpty(subItem.remarks) || subItem.invalidSettings() != null) return

        MmkvManager.saveUserSubscription(editSubId, subItem)
        SubscriptionUpdater.syncOne(subId = editSubId)
        SettingsChangeManager.makeSetupGroupTab()
        toastSuccess(R.string.toast_success)
        viewModelScope.launch {
            _viewModelEvent.send(SubEditViewModelEvent.SaveSuccess)
        }
    }

    fun deleteSubscription(editSubId: String) {
        if (editSubId.isNotEmpty()) {
            viewModelScope.launch {
                saveMutex.withLock {
                    if (isDeleted) return@withLock
                    isDeleted = true
                    withContext(Dispatchers.IO) {
                        SettingsManager.removeSubscriptionWithDefault(editSubId)
                        SettingsChangeManager.makeSetupGroupTab()
                    }
                    _viewModelEvent.send(SubEditViewModelEvent.DeleteSuccess)
                }
            }
        }
    }

    internal fun saveSubscriptionWithCurrentMetadata(id: String, item: SubscriptionItem) {
        saveEditedSubscription(id, item, preserveMetadata = true)
    }

    /**
     * Loads the subscription first so the UI renders without flashing a manual-group placeholder,
     * then gathers profile suggestions in the background without blocking the initial display.
     */
    internal fun reloadForEdit(id: String) {
        viewModelScope.launch {
            try {
                if (id.isNotEmpty()) {
                    val revision = editRevision
                    val loaded = saveMutex.withLock {
                        if (isDeleted) return@launch
                        withContext(Dispatchers.IO) { MmkvManager.decodeSubscription(id) }
                    }
                    if (loaded != null) {
                        // An edit made while loading is newer than the loaded copy.
                        if (revision == editRevision) _editedItem.value = loaded
                    } else if (_editedItem.value == null) {
                        _viewModelEvent.send(SubEditViewModelEvent.DeleteSuccess)
                        return@launch
                    }
                }
                val loadedSuggestions = withContext(Dispatchers.IO) { getProfileSuggestions() }
                _profileSuggestions.value = loadedSuggestions
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription reload failed (group=$id)", e)
            }
        }
    }

    /**
     * Persists an edit to an existing subscription without closing the editor screen.
     * Serialized by [saveMutex] and revision-tracked so rapid edits never revert each other
     * and a pending write can never resurrect a deleted subscription.
     */
    internal fun saveSubscriptionInPlace(id: String, item: SubscriptionItem) {
        if (id.isEmpty()) return
        val error = when {
            TextUtils.isEmpty(item.remarks) -> R.string.acc_invalid_field_value
            item.invalidSettings() == SubscriptionEditError.Url -> R.string.toast_invalid_url
            item.invalidSettings() == SubscriptionEditError.Interval -> R.string.toast_invalid_update_interval
            else -> null
        }
        if (error != null) {
            toastError(error)
            return
        }
        val revision = ++editRevision
        _editedItem.value = item
        viewModelScope.launch {
            try {
                val persisted = saveMutex.withLock {
                    if (isDeleted) return@withLock null
                    withContext(Dispatchers.IO) {
                        val current = MmkvManager.decodeSubscription(id) ?: return@withContext null
                        val edited = item.withSubscriptionMetadata(current)
                        MmkvManager.saveUserSubscription(id, edited)
                        SubscriptionUpdater.syncOne(subId = id)
                        SettingsChangeManager.makeSetupGroupTab()
                        edited
                    }
                }
                if (persisted != null && revision == editRevision) {
                    _editedItem.value = persisted
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription in-place save failed (group=$id)", e)
                toastError(R.string.toast_failure)
                reloadForEdit(id)
            }
        }
    }

    internal fun refreshSubscription(id: String) {
        if (id.isEmpty()) return
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = id,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = { reloadForEdit(id) },
        )
    }

    internal fun shareQRCode(url: String) {
        dismissQRCode()
        qrCodeJob = viewModelScope.launch {
            val bitmap = withContext(Dispatchers.Default) { QRCodeDecoder.createQRCode(url) }
            if (bitmap == null) toastError(R.string.toast_failure)
            _qrCode.value = bitmap
        }
    }

    internal fun shareClipboard(url: String) {
        Utils.setClipboard(app, url)
        toastSuccess(R.string.toast_success)
    }

    internal fun dismissQRCode() {
        qrCodeJob?.cancel()
        qrCodeJob = null
        _qrCode.value = null
    }

    private fun saveEditedSubscription(id: String, item: SubscriptionItem, preserveMetadata: Boolean) {
        if (isLoading.value) return
        launchLoading {
            try {
                withContext(Dispatchers.IO) {
                    // A refresh can finish after the editor was opened.
                    val edited = if (preserveMetadata) item.withSubscriptionMetadata(loadSubscription(id)) else item
                    persistSubscription(if (preserveMetadata && id.isEmpty()) Utils.getUuid() else id, edited)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Subscription save failed (group=$id)", e)
                toastError(R.string.toast_failure)
            }
        }
    }
}
