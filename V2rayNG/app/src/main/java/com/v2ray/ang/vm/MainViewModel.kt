package com.v2ray.ang.vm

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.DelayRequest
import com.v2ray.ang.dto.ExitCountryUpdate
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.dto.TestServiceMessage
import com.v2ray.ang.dto.TierHistory
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.dto.entities.SubscriptionCache
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.extension.isComplexType
import com.v2ray.ang.extension.matchesPattern
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.fmt.OutboundSummary
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.ExitCountryBatchResolver
import com.v2ray.ang.handler.ExitCountryStore
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.DelayTimeout
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.SubscriptionUpdater
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.ui.mobile.main.ActiveProfile
import com.v2ray.ang.ui.mobile.main.MainAction
import com.v2ray.ang.ui.mobile.main.MainServiceEvent
import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainTestRequests
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.PlayerProfile
import com.v2ray.ang.ui.mobile.main.ServerSortMode
import com.v2ray.ang.ui.mobile.main.sortServerRows
import java.util.Locale
import com.v2ray.ang.ui.mobile.main.component.ServerGroupUiState
import com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel
import com.v2ray.ang.ui.mobile.main.component.ServerTech
import com.v2ray.ang.ui.mobile.main.component.buildServerRowUiModel
import com.v2ray.ang.ui.mobile.subscriptions.AutoTierRememberedGroups
import com.v2ray.ang.util.CountryFlag
import com.v2ray.ang.util.LogUtil
import com.v2ray.ang.util.Utils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.PatternSyntaxException

internal fun MainUiState.showsTarget(target: LocateTarget): Boolean =
    locateTarget === target && selectedGroupId == target.groupId &&
        (!target.automatic || activeProfile?.guid == target.serverGuid)

/** One-shot reveal of the active server when the main screen opens from cold start or background. */
internal class ActiveServerReveal {
    private enum class Phase { IDLE, AWAITING_SNAPSHOT, READY }

    private var phase = Phase.IDLE

    fun onAppOpened() {
        phase = Phase.AWAITING_SNAPSHOT
    }

    fun onServiceRunning(started: Boolean, autoSwitch: Boolean): Boolean {
        if (phase != Phase.AWAITING_SNAPSHOT || started || autoSwitch) return false
        phase = Phase.READY
        return true
    }

    fun onServiceStopped() {
        phase = Phase.IDLE
    }

    fun cancel() {
        phase = Phase.IDLE
    }

    fun consumeTarget(state: MainUiState, screenVisible: Boolean): LocateTarget? {
        if (phase != Phase.READY || !screenVisible) return null
        if (state.searchQuery.isNotEmpty()) {
            phase = Phase.IDLE
            return null
        }
        if (!state.isRunning) return null
        val active = state.activeProfile ?: return null
        if (active.missing) {
            phase = Phase.IDLE
            return null
        }
        if (active.groupId.isEmpty() || state.groups.isEmpty()) return null
        phase = Phase.IDLE
        val groupId = locateProfileGroupId(active.groupId, state.groups) ?: return null
        return LocateTarget(groupId, active.guid, automatic = true)
    }
}

internal fun locateProfileGroupId(subscriptionId: String, groups: List<GroupMapItem>): String? {
    // A blank ID in an imported profile means Default; a blank UI group ID means All.
    val groupId = subscriptionId.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
    return groupId.takeIf { id -> groups.any { it.id == id } }
}

private fun applyTestDelayResults(
    servers: List<ServersCache>,
    updates: Map<String, Long>,
): List<ServersCache> = servers.map { server ->
    val delayMillis = updates[server.guid]
    if (delayMillis == null || delayMillis == server.testDelayMillis) {
        server
    } else {
        server.copy(testDelayMillis = delayMillis)
    }
}

private fun applyTestDelayResultsToRows(
    rows: List<ServerRowUiModel>,
    updates: Map<String, Long>,
): List<ServerRowUiModel> = rows.map { row ->
    val delayMillis = updates[row.guid]
    if (delayMillis == null || delayMillis == row.testDelayMillis) {
        row
    } else {
        row.copy(testDelayMillis = delayMillis)
    }
}

private fun applyExitCountries(
    servers: List<ServersCache>,
    updates: Map<String, String>,
): List<ServersCache> {
    if (updates.isEmpty()) return servers
    if (servers.none { server -> updates[server.guid]?.let { it != server.exitCountry } == true }) return servers
    return servers.map { server ->
        val code = updates[server.guid]
        if (code != null && code != server.exitCountry) server.copy(exitCountry = code)
        else server
    }
}

private fun applyExitCountry(
    servers: List<ServersCache>,
    guid: String,
    countryCode: String,
): List<ServersCache> = applyExitCountries(servers, mapOf(guid to countryCode))

/**
 * Tracks live exit-country broadcasts received during in-flight storage loads so a slower read
 * cannot overwrite a newer broadcast with an older or null snapshot.
 */
internal class LiveExitCountryTracker {
    private var revision = 0L
    private val updates = LinkedHashMap<String, Pair<Long, String>>()

    @Synchronized
    fun snapshotRevision(): Long = revision

    @Synchronized
    fun record(guid: String, countryCode: String): Long {
        val rev = ++revision
        updates[guid] = rev to countryCode
        if (updates.size > 64) {
            val oldest = updates.keys.first()
            updates.remove(oldest)
        }
        return rev
    }

    @Synchronized
    fun mergeSingle(guid: String, loaded: String?, sinceRevision: Long): String? {
        val entry = updates[guid]
        return if (entry != null && entry.first > sinceRevision) entry.second else loaded
    }

    @Synchronized
    fun updatesSince(sinceRevision: Long): Map<String, String> {
        if (revision <= sinceRevision) return emptyMap()
        val result = HashMap<String, String>()
        for ((guid, pair) in updates) {
            if (pair.first > sinceRevision) result[guid] = pair.second
        }
        return result
    }
}

private fun applyExitCountryToRows(
    rows: List<ServerRowUiModel>,
    guid: String,
    countryCode: String,
): List<ServerRowUiModel> {
    if (rows.none { it.guid == guid }) return rows
    var changed = false
    val mapped = rows.map { row ->
        if (row.guid == guid) {
            val nextFlag = ExitCountryStore.resolveFlagCode(row.remarks, countryCode)
            if (nextFlag != row.flagCode) {
                changed = true
                row.copy(flagCode = nextFlag)
            } else {
                row
            }
        } else {
            row
        }
    }
    return if (changed) mapped else rows
}

class MainViewModel(
    application: Application,
    private val savedStateHandle: SavedStateHandle
) : BaseViewModel(application) {

    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    private val preloadDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

    // Probe results are finite and must remain lossless until the ViewModel coalesces them.
    private val mainServiceEventChannel = Channel<MainServiceEvent>(Channel.UNLIMITED)

    private val serviceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val safeIntent = intent ?: return
            val requestId = safeIntent.getStringExtra(MessageHelper.EXTRA_REQUEST_ID).orEmpty()
            val event = when (safeIntent.getIntExtra("key", 0)) {
                AppConfig.MSG_STATE_RUNNING, AppConfig.MSG_STATE_START_SUCCESS -> safeIntent
                    .serializable<RunningProfile>("content")
                    ?.let { MainServiceEvent.StateRunning(it, safeIntent.getIntExtra("key", 0) == AppConfig.MSG_STATE_START_SUCCESS) }
                AppConfig.MSG_STATE_VPN_BLOCKED -> MainServiceEvent.StateVpnBlocked
                AppConfig.MSG_STATE_NOT_RUNNING -> MainServiceEvent.StateNotRunning
                AppConfig.MSG_STATE_START_FAILURE -> MainServiceEvent.StateStartFailure(
                    safeIntent.getStringExtra("content")
                )

                AppConfig.MSG_STATE_STOP_SUCCESS -> MainServiceEvent.StateStopSuccess
                AppConfig.MSG_MEASURE_DELAY_RESULT -> safeIntent
                    .serializable<ConnectionTestResult>("content")
                    ?.let { MainServiceEvent.MeasureDelayResult(it, requestId) }

                AppConfig.MSG_MEASURE_DELAY_CANCEL -> MainServiceEvent.MeasureDelayCancelled(requestId)

                AppConfig.MSG_MEASURE_CONFIG_SUCCESS -> safeIntent
                    .serializable<RealPingResult>("content")
                    ?.let { MainServiceEvent.MeasureConfigSuccess(it, requestId) }

                AppConfig.MSG_MEASURE_CONFIG_NOTIFY -> MainServiceEvent.MeasureConfigNotify(
                    safeIntent.getStringExtra("content").orEmpty(), requestId
                )

                AppConfig.MSG_MEASURE_CONFIG_FINISH -> MainServiceEvent.MeasureConfigFinish(
                    requestId
                )

                AppConfig.MSG_MEASURE_CONFIG_CANCEL -> MainServiceEvent.MeasureConfigCancelled(requestId)

                AppConfig.MSG_EXIT_COUNTRY_UPDATED -> safeIntent
                    .serializable<ExitCountryUpdate>("content")
                    ?.let { MainServiceEvent.ExitCountryUpdated(it.guid, it.countryCode) }

                AppConfig.MSG_SUB_UPDATE_FINISH -> MainServiceEvent.SubUpdateFinish

                else -> null
            }
            event?.let { mainServiceEventChannel.trySend(it) }
        }
    }

    private fun registerServiceReceiver() {
        runCatching {
            ContextCompat.registerReceiver(
                app,
                serviceReceiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_REGISTER_CLIENT, "")
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to register main service receiver", it)
        }
    }

    private fun unregisterServiceReceiver() {
        runCatching {
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_UNREGISTER_CLIENT, "")
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to unregister service client", it)
        }
        runCatching {
            app.unregisterReceiver(serviceReceiver)
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "Failed to unregister main service receiver", it)
        }
        mainServiceEventChannel.close()
    }

    // ---------- UI state ----------
    private val _uiState = MutableStateFlow(
        MainUiState(
            selectedGroupId = getSelectedSubscriptionId(),
            selectedGuid = getSelectServer(),
            confirmRemove = getConfirmRemove(),
            doubleColumnDisplay = getDoubleColumnDisplay(),
            searchQuery = savedStateHandle[SEARCH_QUERY_KEY] ?: ""
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // ---------- Keyword filtering ----------
    private var filterJob: Job? = null

    // ---------- Groups & cache ----------
    private val cacheMutex = Mutex()
    private val groupDataCache = mutableMapOf<String, List<ServersCache>>()
    private val groupUiFlows = ConcurrentHashMap<String, MutableStateFlow<ServerGroupUiState>>()
    private val groupServerFlows = ConcurrentHashMap<String, StateFlow<List<ServersCache>>>()
    private val groupLoadMutexes = ConcurrentHashMap<String, Mutex>()
    private val serverOrderPersistenceJobs = mutableMapOf<String, Job>()

    private var setupGroupJob: Job? = null
    private var preloadJob: Job? = null
    private var selectedGroupLoadJob: Job? = null
    private var reloadJob: Job? = null
    private var testResultFlushJob: Job? = null
    private val pendingTestResults = linkedMapOf<String, Long>()

    private val tierModel = TierHistoryModel()
    internal val tierState = tierModel.state
    internal val tierHistory = tierState.map { it.history }
        .stateIn(viewModelScope, SharingStarted.Eagerly, TierHistory())

    internal fun requestHistory() {
        if (!uiState.value.isRunning) return
        tierModel.request { known, receive -> MessageHelper.requestTierHistory(app, known, receive) }
    }

    private val _trafficStats = MutableStateFlow(TrafficStatsSnapshot())
    internal val trafficStats: StateFlow<TrafficStatsSnapshot> = _trafficStats.asStateFlow()
    private var trafficStatsRequestSeq = 0L

    internal fun requestTrafficStats() {
        if (!uiState.value.isRunning || uiState.value.vpnBlocked) return
        val seq = ++trafficStatsRequestSeq
        MessageHelper.requestTrafficStats(app) { snapshot ->
            if (seq < trafficStatsRequestSeq || !uiState.value.isRunning) return@requestTrafficStats
            if (snapshot != null) {
                _trafficStats.value = snapshot
            }
        }
    }

    private fun clearTrafficStats() {
        trafficStatsRequestSeq++
        _trafficStats.value = TrafficStatsSnapshot()
    }

    private val autoTierModel = AutoTierModeModel(
        viewModelScope, ioDispatcher,
        store = {
            AutoTierSettings.setPaused(it)
            MessageHelper.sendMsg2Service(app, AppConfig.MSG_TIER_PAUSE, "")
        },
        onFailure = {
            LogUtil.e(AppConfig.TAG, "Main screen: auto tier pause failed", it)
            toastError(R.string.toast_failure)
        }
    )
    internal val autoTierMode = autoTierModel.mode
    internal val canReplacePinned = autoTierModel.canReplacePinned

    private val testRequests = MainTestRequests()
    private var bulkTestJob: Job? = null

    private val initialPageReady = CompletableDeferred<Unit>()

    internal suspend fun awaitInitialProfilePage() = initialPageReady.await()

    // ---------- Service events ----------
    init {
        registerServiceReceiver()
        collectServiceEvents()
        setupGroupTab()
    }

    private fun collectServiceEvents() {
        viewModelScope.launch {
            mainServiceEventChannel.receiveAsFlow().collect { event ->
                handleServiceEvent(event)
            }
        }
    }

    private suspend fun handleServiceEvent(event: MainServiceEvent) {
        when (event) {
            is MainServiceEvent.StateRunning -> {
                if (stopWhenStarted) {
                    setConnecting(false)
                    LauncherManager.stopService(app)
                    return
                }
                val guid = event.profile.guid
                val changed = uiState.value.activeProfile?.guid != guid
                if (event.started) tierModel.reset()
                if (openReveal.onServiceRunning(started = event.started, autoSwitch = event.profile.autoSwitch)) {
                    snapshotTimeoutJob?.cancel()
                    snapshotTimeoutJob = null
                }
                if (changed && uiState.value.locateTarget?.automatic == true) clearLocateTarget()
                updateRunningState(true, event.started || changed, guid)
                setConnecting(false)
                _uiState.update { it.copy(startedAt = event.profile.startedAt) }
                requestTrafficStats()
                autoTierModel.runningChanged(event.profile)
                event.profile.switchErrorRes?.let { toastError(it) }
                if (event.profile.switchErrorRes != null || changed || profileJob?.isActive != true) {
                    resolveActiveProfile(event.profile)
                } else {
                    tryRevealActiveProfile()
                }
            }
            MainServiceEvent.StateVpnBlocked -> {
                setConnecting(false)
                updateRunningState(true, blocked = true)
            }
            MainServiceEvent.StateNotRunning -> updateRunningState(false, clearTestingText = false)

            is MainServiceEvent.StateStartFailure -> {
                if (!event.message.isNullOrBlank()) {
                    toastError(event.message)
                } else {
                    toastError(R.string.toast_services_failure)
                }
                setConnecting(false)
                updateRunningState(false)
            }

            MainServiceEvent.StateStopSuccess -> updateRunningState(false)
            is MainServiceEvent.MeasureDelayResult -> {
                if (!uiState.value.isRunning || !testRequests.acceptResult(event.requestId)) return
                _uiState.update { it.copy(isTesting = testRequests.isTesting, status = MainStatus.ConnectionTest(event.result), lastTest = event.result) }
            }

            is MainServiceEvent.MeasureConfigSuccess -> {
                val request = activeBulk(event.requestId) ?: return
                val result = event.result
                if (!request.reportOnly) {
                    if (result.guid !in uiState.value.testingGuids) return
                    _uiState.update { it.copy(testingGuids = it.testingGuids - result.guid) }
                }
                if (result.reportMethod != null) {
                    if (lastReport.value == request && MmkvManager.acceptsTest(request.groupId, request.revision)) {
                        reportResults[result.guid] = ServerAffiliationInfo(
                            result.delayMillis, System.currentTimeMillis(), result.reportMethod, result.resultCode, request.id
                        )
                    }
                } else if (testRequests.partial && uiState.value.testingGuids.isEmpty()) {
                    testRequests.completeBulk(request.id)?.let(::retireBulk)
                } else queueTestResult(result, request)
            }

            is MainServiceEvent.MeasureConfigNotify -> {
                if (activeBulk(event.requestId) != null && testRequests.acceptsProgress(event.requestId)) {
                    _uiState.update { it.copy(status = MainStatus.TestProgress(event.progress)) }
                }
            }

            is MainServiceEvent.MeasureConfigFinish -> {
                val request = activeBulk(event.requestId) ?: return
                val scheduledFlush = testResultFlushJob
                testResultFlushJob = viewModelScope.launch {
                    scheduledFlush?.cancelAndJoin()
                    if (testRequests.bulk?.id != request.id) return@launch
                    flushPendingTestResults(request)
                    onTestsFinished(request.id)
                }
            }

            is MainServiceEvent.MeasureDelayCancelled -> {
                if (testRequests.completeCurrent(event.requestId)) resetTestStatus()
            }

            is MainServiceEvent.MeasureConfigCancelled -> onTestsFinished(event.requestId, cancelled = true)

            is MainServiceEvent.ExitCountryUpdated -> onExitCountryUpdated(event.guid, event.countryCode)

            MainServiceEvent.SubUpdateFinish -> {
                setupGroupTab(forceRefresh = true)
            }
        }
    }

    private suspend fun activeBulk(id: String): MainTestRequests.Bulk? {
        val request = testRequests.bulk?.takeIf { it.id == id } ?: return null
        val revision = MmkvManager.testRevision()
        if (revision == testRequests.checkedRevision) return request
        val pending = uiState.value.testingGuids
        if (request.groupId.isEmpty() && pending.isEmpty()) return request
        val valid = withContext(ioDispatcher) {
            MmkvManager.remainingTestGuids(request.groupId, pending, request.revision)
        }
        when (testRequests.recheckBulk(request, revision, uiState.value.testingGuids, valid)) {
            MainTestRequests.ScopeChange.SUPERSEDED -> return null
            MainTestRequests.ScopeChange.EXPIRED -> {
                retireBulk(request)
                return null
            }
            MainTestRequests.ScopeChange.REDUCED -> _uiState.update {
                it.copy(testingGuids = it.testingGuids.intersect(requireNotNull(valid)), status = MainStatus.Testing)
            }
            MainTestRequests.ScopeChange.UNCHANGED -> Unit
        }
        return request
    }

    private fun retireBulk(request: MainTestRequests.Bulk) {
        bulkTestJob?.cancel()
        bulkTestJob = null
        if (lastReport.value == request && request.groupId.isNotEmpty()) {
            lastReport.value = null
            reportResults.clear()
        }
        finishBulkUi(request, cancelled = true)
        cancelAllPingService()
    }

    private fun queueTestResult(result: RealPingResult, request: MainTestRequests.Bulk) {
        pendingTestResults[result.guid] = result.delayMillis
        if (testResultFlushJob?.isActive == true) return

        testResultFlushJob = viewModelScope.launch {
            while (pendingTestResults.isNotEmpty()) {
                delay(TEST_RESULT_FLUSH_INTERVAL_MS)
                flushPendingTestResults(request)
            }
        }
    }

    private suspend fun flushPendingTestResults(request: MainTestRequests.Bulk) {
        if (pendingTestResults.isEmpty()) return
        if (testRequests.bulk?.id != request.id) return

        val updates = cacheMutex.withLock {
            // A broadcast sent before a refresh may reach the UI after the new list is loaded.
            val drained = if (request.revision == MmkvManager.testRevision()) pendingTestResults.toMap()
                else pendingTestResults.filterKeys { decodeAffiliationInfo(it)?.runId == request.id }
            pendingTestResults.clear()
            groupDataCache.entries.forEach { (gid, cached) ->
                val updated = applyTestDelayResults(cached, drained)
                if (updated !== cached) groupDataCache[gid] = updated
            }
            drained
        }
        if (updates.isEmpty()) return
        if (testRequests.bulk?.id != request.id) return
        groupUiFlows.values.forEach { flow ->
            flow.update { current ->
                val nextServers = applyTestDelayResults(current.servers, updates)
                val nextRows = applyTestDelayResultsToRows(current.rows, updates)
                if (nextServers === current.servers && nextRows === current.rows) current
                else current.copy(servers = nextServers, rows = nextRows)
            }
        }
    }

    internal fun formatStatus(status: MainStatus): String = when (status) {
        MainStatus.Disconnected -> getString(R.string.connection_not_connected)
        MainStatus.Connected -> getString(R.string.connection_connected)
        MainStatus.Testing -> getString(R.string.connection_test_testing)
        is MainStatus.TestProgress -> getString(
            R.string.connection_running_task_left,
            status.progress
        )

        is MainStatus.ConnectionTest -> formatConnectionTestResult(status.result)
    }

    private fun formatConnectionTestResult(result: ConnectionTestResult): String {
        val status = if (result.delayMillis >= 0) {
            val delay = getString(R.string.server_test_delay_value, result.delayMillis)
            getString(R.string.connection_test_available, delay)
        } else {
            val detail = result.errorMessage.ifBlank {
                getString(R.string.connection_test_empty_message)
            }
            getString(R.string.connection_test_error, detail)
        }

        if (result.delayMillis < 0 || (result.country == null && result.ipAddress == null)) {
            return status
        }

        val unknown = getString(R.string.value_unknown)
        return "$status\n(${result.country ?: unknown}) ${result.ipAddress ?: unknown}"
    }

    // ---------- Public state accessors ----------
    fun serversForGroup(groupId: String): StateFlow<List<ServersCache>> =
        groupServerFlows.computeIfAbsent(groupId) {
            val groupState = mutableServerGroupState(groupId)
            groupState
                .map { it.servers }
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(stopTimeoutMillis = 5_000),
                    initialValue = groupState.value.servers,
                )
        }

    internal fun serverGroupState(groupId: String): StateFlow<ServerGroupUiState> =
        mutableServerGroupState(groupId).asStateFlow()

    private fun mutableServerGroupState(groupId: String): MutableStateFlow<ServerGroupUiState> =
        groupUiFlows.computeIfAbsent(groupId) { MutableStateFlow(ServerGroupUiState()) }

    private fun currentServers(): List<ServersCache> =
        mutableServerGroupState(uiState.value.selectedGroupId).value.servers

    // ---------- Action handler ----------
    fun onAction(action: MainAction) {
        when (action) {
            MainAction.Initialize -> initialize()
            MainAction.RefreshGroups -> setupGroupTab(forceRefresh = true)
            MainAction.TestAllServers -> testAllRealPing(true)
            MainAction.TestRealAllServers -> testAllRealPing()
            is MainAction.TestSingleServer -> testSingleServer(action.guid)
            is MainAction.SetSortMode -> setSortMode(action.mode)
            MainAction.ToggleSortDirection -> toggleSortDirection()
            MainAction.RemoveAllServers -> removeAllServerAsync()
            MainAction.RemoveDuplicateServers -> removeDuplicateServerAsync()
            MainAction.RemoveInvalidServers -> removeInvalidServerAsync()
            MainAction.SortByTestResults -> sortByTestResultsAsync()
            MainAction.UpdateSubscriptions -> updateSubscriptionsOnly(uiState.value.selectedGroupId.ifEmpty { null })
            MainAction.ExportAll -> exportAllAsync()
            is MainAction.SelectGroup -> subscriptionIdChanged(action.groupId)
            is MainAction.SelectServer -> updateSelectedGuid(action.guid)
            is MainAction.RemoveServer -> removeServerAndRefresh(action.guid)
            is MainAction.Search -> filterConfig(action.query)
            is MainAction.ImportBatchConfig -> importBatchConfig { action.configText }
            MainAction.ImportClipboard -> importClipboardAsync()
            is MainAction.ShareClipboard -> {
                AngConfigManager.share2Clipboard(app, action.guid)
            }

            is MainAction.ShareFullContent -> shareFullContentAsync(action.guid)
            is MainAction.LocateHandled -> consumeLocateTarget(action.target)
            is MainAction.MoveServer -> moveServer(action)
            is MainAction.SetAutoTiersPaused -> autoTierModel.setPaused(action.paused)
            is MainAction.EnableAutoTiers -> enableAutoTiersAsync(action.groupIds)
            is MainAction.ShareQRCode -> {
                val bitmap = share2QRCode(action.guid)
                _uiState.update { it.copy(shareQRCodeBitmap = bitmap) }
            }

            MainAction.DismissQRCodeDialog -> {
                _uiState.update { it.copy(shareQRCodeBitmap = null) }
            }

            MainAction.Exit,
            MainAction.ToggleService,
            MainAction.CancelConnecting,
            MainAction.TestCurrentServer,
            MainAction.ImportQRcode,
            MainAction.ImportConfigLocal,
            is MainAction.ImportManually,
            MainAction.CreateSubscription,
            MainAction.RestartService,
            MainAction.LocateSelectedServer,
            MainAction.RequestEnableAutoTiers,
            MainAction.ConfigureAutoTiers,
            is MainAction.EditGroup,
            is MainAction.EditServer -> {
                // Handled by Activity via its onAction lambda
            }
        }
    }

    // ---------- Initialization ----------
    fun initialize() {
        viewModelScope.launch(preloadDispatcher) {
            try {
                initialPageReady.await()
                delay(32)
                initAssets()
                syncSubscriptions()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Main background initialization failed", error)
            }
        }
    }

    fun refreshUiSettings() {
        _uiState.update {
            it.copy(
                confirmRemove = getConfirmRemove(),
                doubleColumnDisplay = getDoubleColumnDisplay()
            )
        }
    }

    // ---------- Group & server loading ----------
    private suspend fun buildServersCache(guids: List<String>): List<ServersCache> {
        val resolver = ExitCountryBatchResolver(
            decodeSub = { subId -> decodeSubscription(subId)?.nextProfile },
        )
        return guids.mapNotNull { guid ->
            currentCoroutineContext().ensureActive()
            val profile = decodeServerConfig(guid) ?: return@mapNotNull null
            val affiliation = decodeAffiliationInfo(guid)
            val exitCountry = if (CountryFlag.countryCode(profile.remarks) == null) {
                ExitCountryStore.loadCountry(guid, profile, resolver)
            } else {
                null
            }
            ServersCache(
                guid = guid,
                profile = profile.copy(),
                testDelayMillis = affiliation?.testDelayMillis ?: 0L,
                exitCountry = exitCountry,
                outbound = OutboundSummary.load(guid, profile.configType),
            )
        }
    }

    private val exitCountryTracker = LiveExitCountryTracker()

    private fun onExitCountryUpdated(guid: String, countryCode: String) {
        val normalized = ExitCountryStore.normalizeCountryCode(countryCode) ?: return
        exitCountryTracker.record(guid, normalized)
        _uiState.update { state ->
            val active = state.activeProfile
            if (active == null || active.guid != guid || active.exitCountry == normalized) {
                state
            } else {
                state.copy(activeProfile = active.copy(exitCountry = normalized))
            }
        }
        if (uiState.value.selectedGuid == guid) {
            _playerProfile.update { current ->
                if (current == null || current.exitCountry == normalized) current
                else current.copy(exitCountry = normalized)
            }
        }
        viewModelScope.launch(ioDispatcher) {
            cacheMutex.withLock {
                groupDataCache.entries.forEach { (groupId, servers) ->
                    val updated = applyExitCountry(servers, guid, normalized)
                    if (updated !== servers) groupDataCache[groupId] = updated
                }
                groupUiFlows.values.forEach { flow ->
                    flow.update { current ->
                        val nextServers = applyExitCountry(current.servers, guid, normalized)
                        val nextRows = applyExitCountryToRows(current.rows, guid, normalized)
                        if (nextServers === current.servers && nextRows === current.rows) current
                        else current.copy(servers = nextServers, rows = nextRows)
                    }
                }
            }
        }
    }

    private suspend fun loadGroup(
        groupId: String,
        forceRefresh: Boolean = false
    ): List<ServersCache> {
        val loadMutex = groupLoadMutexes.computeIfAbsent(groupId) { Mutex() }
        return loadMutex.withLock {
            if (!forceRefresh) {
                val cached = cacheMutex.withLock { groupDataCache[groupId] }
                if (cached != null) return@withLock cached
            }
            val revBeforeLoad = exitCountryTracker.snapshotRevision()
            val servers = buildServersCache(getServerGuidList(groupId))
            currentCoroutineContext().ensureActive()
            cacheMutex.withLock {
                val merged = applyExitCountries(servers, exitCountryTracker.updatesSince(revBeforeLoad))
                groupDataCache[groupId] = merged
                merged
            }
        }
    }

    private fun applyKeywordFilter(servers: List<ServersCache>, keyword: String): List<ServersCache> {
        if (keyword.isEmpty()) return servers
        val regex = try {
            Regex(keyword, RegexOption.IGNORE_CASE)
        } catch (_: PatternSyntaxException) {
            return servers
        }
        return servers.filter { cache ->
            val profile = cache.profile
            profile.remarks.matchesPattern(regex, keyword) ||
                    profile.description.orEmpty().matchesPattern(regex, keyword) ||
                    profile.server.orEmpty().matchesPattern(regex, keyword) ||
                    profile.configType.name.matchesPattern(regex, keyword)
        }
    }

    private suspend fun updateGroupUi(groupId: String, servers: List<ServersCache>) {
        val keyword = uiState.value.searchQuery.trim()
        cacheMutex.withLock {
            val current = groupDataCache[groupId] ?: servers
            val filteredServers = applyKeywordFilter(current, keyword)
            mutableServerGroupState(groupId).value = ServerGroupUiState(
                servers = filteredServers,
                rows = buildServerRows(groupId, filteredServers),
                isFiltered = keyword.isNotEmpty()
            )
        }
    }

    private fun buildServerRows(groupId: String, servers: List<ServersCache>): List<ServerRowUiModel> {
        val subscriptionRemarks = if (groupId.isEmpty()) {
            servers.asSequence()
                .map { it.profile.subscriptionId }
                .filter { it.isNotEmpty() }
                .distinct()
                .associateWith { subscriptionId ->
                    decodeSubscription(subscriptionId)?.remarks.orEmpty()
                }
        } else {
            emptyMap()
        }
        return servers.map { server ->
            buildServerRowUiModel(
                server = server,
                subscriptionRemarks = subscriptionRemarks[server.profile.subscriptionId].orEmpty()
            )
        }
    }

    private fun resolveSelectedGroup(groups: List<GroupMapItem>): String {
        val current = uiState.value.selectedGroupId
        val resolved = when {
            groups.isEmpty() -> ""
            groups.any { it.id == current } -> current
            else -> groups.first().id
        }
        if (resolved != current) {
            setSelectedSubscriptionId(resolved)
        }
        return resolved
    }

    private fun radialPreloadOrder(groups: List<GroupMapItem>, selectedIndex: Int): List<String> {
        if (groups.isEmpty()) return emptyList()
        val result = ArrayList<String>((groups.size - 1).coerceAtLeast(0))
        for (distance in 1 until groups.size) {
            val right = selectedIndex + distance
            val left = selectedIndex - distance
            if (right in groups.indices) result += groups[right].id
            if (left in groups.indices) result += groups[left].id
        }
        return result
    }

    fun setupGroupTab(forceRefresh: Boolean = false): Job {
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()

        return viewModelScope.launch(ioDispatcher) {
            try {
                if (forceRefresh) {
                    cacheMutex.withLock { groupDataCache.clear() }
                }
                val groups = getSubscriptions().map {
                    GroupMapItem(
                        id = it.guid,
                        remarks = it.subscription.remarks,
                        usageInfo = it.subscription.usageInfo,
                        serverCount = getServerGuidList(it.guid).size,
                    )
                }
                val selectedGroup = resolveSelectedGroup(groups)
                val validIds = groups.mapTo(HashSet()) { it.id }
                groupUiFlows.keys.removeAll { it !in validIds }
                groupServerFlows.keys.removeAll { it !in validIds }
                groupLoadMutexes.keys.removeAll { it !in validIds }

                val selectedGuid = getSelectServer()
                ensureActive()
                _uiState.update {
                    // A gesture or a confirmed switch may have selected another valid tab during reload.
                    it.copy(
                        groups = groups,
                        selectedGroupId = it.selectedGroupId.takeIf(validIds::contains) ?: selectedGroup,
                        selectedGuid = selectedGuid,
                        serversVersion = it.serversVersion + 1,
                    )
                }
                groups.forEach { mutableServerGroupState(it.id) }
                // Added, removed and updated servers all reload the groups.
                withContext(Dispatchers.Main) {
                    if (forceRefresh) testRequests.bulk?.let { activeBulk(it.id) }
                    autoTierModel.refresh()
                    tryRevealActiveProfile()
                }

                if (groups.isEmpty()) {
                    cacheMutex.withLock { groupDataCache.clear() }
                    return@launch
                }

                val selectedServers = loadGroup(selectedGroup, forceRefresh)
                updateGroupUi(selectedGroup, selectedServers)

                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }

                val selectedIndex =
                    groups.indexOfFirst { it.id == selectedGroup }.coerceAtLeast(0)
                val preloadOrder = radialPreloadOrder(groups, selectedIndex)
                preloadJob = viewModelScope.launch(preloadDispatcher) {
                    preloadOrder.forEach { groupId ->
                        ensureActive()
                        delay(32)
                        val servers = loadGroup(groupId, forceRefresh)
                        updateGroupUi(groupId, servers)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to set up group tabs", error)
            } finally {
                if (!initialPageReady.isCompleted) {
                    initialPageReady.complete(Unit)
                }
            }
        }.also { setupGroupJob = it }
    }

    // ---------- Business actions (coroutine-based) ----------
    internal suspend fun loadProposedAutoTierGroups(): List<Pair<String, String>> = withContext(ioDispatcher) {
        val subs = MmkvManager.decodeSubscriptions()
        val byId = subs.associateBy { it.guid }
        AutoTierRememberedGroups.resolveGroupsToEnable(subs).mapNotNull { id ->
            val name = byId[id]?.subscription?.remarks?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            id to name
        }
    }

    private fun enableAutoTiersAsync(groupIds: List<String>) {
        if (groupIds.isEmpty()) return
        viewModelScope.launch(ioDispatcher) {
            try {
                val current = AutoTierSettings.load()
                val validIds = MmkvManager.decodeSubsList().toSet()
                val filtered = groupIds.distinct().filter { id ->
                    if (id !in validIds) return@filter false
                    val sub = MmkvManager.decodeSubscription(id) ?: return@filter false
                    sub.prevProfile.isNullOrBlank() && sub.nextProfile.isNullOrBlank()
                }
                if (filtered.isEmpty()) return@launch
                AutoTierRememberedGroups.save(filtered)
                AutoTierSettings.saveDraft(current.copy(groupIds = filtered))
                AutoTierSettings.setPaused(false)
                MessageHelper.sendMsg2Service(app, AppConfig.MSG_TIER_PAUSE, "")
                withContext(Dispatchers.Main) { autoTierModel.refresh() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                LogUtil.e(AppConfig.TAG, "Main screen: enable auto tiers failed", e)
                toastError(R.string.toast_failure)
            }
        }
    }

    private fun importClipboardAsync() {
        try {
            val text = Utils.getClipboard(app)
            importBatchConfig { text }
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "Failed to import config from clipboard", e)
            toastError(R.string.toast_failure)
        }
    }

    private fun shareFullContentAsync(guid: String) {
        launchLoading {
            val result = withContext(ioDispatcher) {
                AngConfigManager.shareFullContent2Clipboard(app, guid)
            }
            if (result == 0) toastSuccess(R.string.toast_success)
            else toastError(R.string.toast_failure)
        }
    }

    internal fun importConfigFile(uri: Uri) {
        importBatchConfig { app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }
    }

    private fun importBatchConfig(readText: () -> String?) {
        val groupId = uiState.value.selectedGroupId
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val configText = readText()
                    ensureActive()
                    val result = AngConfigManager.importBatchWithStatus(configText, groupId, append = true)
                    if (result.saved) setupGroupTab(forceRefresh = true)
                    showBatchImportResult(result)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    ensureActive()
                    LogUtil.e(AppConfig.TAG, "Failed to import batch config type=${e.javaClass.simpleName}")
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    fun updateSubscriptionsOnly(subId: String? = null) {
        SubscriptionUpdateViewModel(app).updateSubscriptionsOnly(
            subId = subId,
            onLoadingStateChanged = { loading -> setLoading(loading) },
            onUpdated = {
                onAction(MainAction.RefreshGroups)
                refreshSelectedGuid()
            }
        )
    }

    private fun exportAllAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val groupId = uiState.value.selectedGroupId
                    val list = if (groupId.isEmpty() && uiState.value.searchQuery.isEmpty()) {
                        getServerGuidList("")
                    } else {
                        currentServers().map { it.guid }
                    }
                    val ret = shareNonCustomConfigsToClipboard(list)
                    if (ret > 0) {
                        toast(getString(R.string.title_export_config_count, ret))
                    } else {
                        toastError(R.string.toast_failure)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Export failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeAllServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val count =
                        if (uiState.value.selectedGroupId.isEmpty() && uiState.value.searchQuery.isEmpty()) {
                            removeAllServer()
                        } else {
                            val guids = currentServers().map { it.guid }
                            guids.forEach { removeServer(it) }
                            guids.size
                        }
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                    }
                    setupGroupTab(forceRefresh = true)
                    toast(getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete all failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeDuplicateServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val seen = HashSet<ProfileItem>()
                    val duplicates = ArrayList<String>()
                    currentServers().forEach { server ->
                        val profile = server.profile
                        if (!profile.configType.isComplexType()) {
                            val identity = profile.duplicateIdentity()
                            if (!seen.add(identity)) duplicates += server.guid
                        }
                    }
                    duplicates.forEach { removeServer(it) }
                    setupGroupTab(forceRefresh = true)
                    toast(getString(R.string.title_del_duplicate_config_count, duplicates.size))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete duplicate failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerAsync() {
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    val count = removeInvalidServerInternal()
                    viewModelScope.launch(ioDispatcher) {
                        cacheMutex.withLock { groupDataCache.clear() }
                        setupGroupTab(forceRefresh = true)
                    }
                    toast(getString(R.string.title_del_config_count, count))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Delete invalid failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun removeInvalidServerInternal(): Int {
        val visibleServersOnly =
            uiState.value.selectedGroupId.isNotEmpty() || uiState.value.searchQuery.isNotBlank()
        return if (visibleServersOnly) {
            currentServers().sumOf { server ->
                removeInvalidServer(server.guid)
            }
        } else {
            removeInvalidServersInGroup("")
        }
    }

    private fun sortByTestResultsAsync() {
        cancelPendingLocate()
        val version = navigationVersion
        launchLoading {
            withContext(ioDispatcher) {
                try {
                    sortByTestResultsInternal()
                    cacheMutex.withLock { groupDataCache.clear() }
                    setupGroupTab(forceRefresh = true).join()
                    val selectedGroup = uiState.value.selectedGroupId
                    val firstServer = loadGroup(selectedGroup).firstOrNull()?.guid
                    if (firstServer != null) {
                        val target = LocateTarget(selectedGroup, firstServer)
                        withContext(Dispatchers.Main) {
                            if (version == navigationVersion && uiState.value.locateTarget == null) {
                                locateJob = viewModelScope.launch {
                                    _uiState.update { it.copy(locateTarget = target) }
                                    expireTarget(target)
                                }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    LogUtil.e(AppConfig.TAG, "Sort by test results failed", e)
                    toastError(R.string.toast_failure)
                }
            }
        }
    }

    private fun sortByTestResultsInternal() {
        val subs = if (uiState.value.selectedGroupId.isEmpty()) {
            getSubsList()
        } else {
            listOf(uiState.value.selectedGroupId)
        }
        subs.forEach { sortByTestResultsForSub(it) }
    }

    fun subscriptionIdChanged(id: String) {
        if (_uiState.value.groups.none { it.id == id }) return
        mutableServerGroupState(id)
        if (uiState.value.selectedGroupId != id) {
            setSelectedSubscriptionId(id)
            _uiState.update { it.copy(selectedGroupId = id) }
        }
        selectedGroupLoadJob?.cancel()
        selectedGroupLoadJob = viewModelScope.launch(ioDispatcher) {
            try {
                updateGroupUi(id, loadGroup(id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                LogUtil.e(AppConfig.TAG, "Failed to load selected group: $id", error)
            }
        }
    }

    fun reloadAllGroups(groupIds: List<String>) {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch(preloadDispatcher) {
            val selected = uiState.value.selectedGroupId
            val order = buildList {
                if (selected in groupIds) add(selected)
                addAll(groupIds.filter { it != selected })
            }
            order.forEachIndexed { index, groupId ->
                ensureActive()
                if (index > 0) delay(32)
                updateGroupUi(groupId, loadGroup(groupId, forceRefresh = true))
            }
        }
    }

    fun filterConfig(keyword: String) {
        if (keyword.isNotEmpty()) cancelPendingLocate()
        if (keyword == uiState.value.searchQuery) return
        savedStateHandle[SEARCH_QUERY_KEY] = keyword
        _uiState.update { it.copy(searchQuery = keyword) }
        filterJob?.cancel()
        filterJob = viewModelScope.launch(defaultDispatcher) {
            delay(300)
            val snapshot = cacheMutex.withLock { groupDataCache.toMap() }
            ensureActive()
            snapshot.forEach { (groupId, servers) ->
                ensureActive()
                updateGroupUi(groupId, servers)
            }
        }
    }

    fun updateSelectedGuid(guid: String) {
        setSelectServer(guid)
        _uiState.update { it.copy(selectedGuid = guid) }
        autoTierModel.refresh()
    }

    fun refreshSelectedGuid() {
        _uiState.update { it.copy(selectedGuid = getSelectServer()) }
        autoTierModel.refresh()
    }

    fun removeServerAndRefresh(guid: String) {
        if (guid == uiState.value.selectedGuid) {
            toast(R.string.toast_action_not_allowed)
            return
        }
        viewModelScope.launch(ioDispatcher) {
            removeServer(guid)
            cacheMutex.withLock { groupDataCache.clear() }
            setupGroupTab(forceRefresh = true).join()
        }
    }

    private fun moveServer(action: MainAction.MoveServer) {
        val groupId = action.groupId
        val groupFlow = groupUiFlows[groupId] ?: return
        val current = groupFlow.value
        if (uiState.value.sortMode != ServerSortMode.DEFAULT || uiState.value.byLatency || !current.canReorder(groupId, uiState.value.searchQuery)) return
        groupFlow.value = current.moveServer(action.fromGuid, action.toGuid) ?: return
        // Keep immediate D-pad feedback, but apply queued moves by GUID to the stored index.
        val previousPersistenceJob = serverOrderPersistenceJobs[groupId]
        serverOrderPersistenceJobs[groupId] = viewModelScope.launch {
            previousPersistenceJob?.join()
            val saved = withContext(ioDispatcher) {
                try {
                    val order = moveServerInGroup(groupId, action.fromGuid, action.toGuid)
                    cacheMutex.withLock {
                        val cached = groupDataCache.remove(groupId)?.associateBy { it.guid }
                        if (order != null && cached != null && order.size == cached.size && order.all(cached::containsKey)) {
                            groupDataCache[groupId] = order.map(cached::getValue)
                        }
                    }
                    // Let an in-flight All preload finish before invalidating its old order.
                    groupLoadMutexes[""]?.withLock {
                        cacheMutex.withLock { groupDataCache.remove("") }
                    }
                    order != null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    LogUtil.e(AppConfig.TAG, "Failed to save profile order for group: $groupId", error)
                    false
                }
            }
            if (serverOrderPersistenceJobs[groupId] == coroutineContext[Job]) {
                serverOrderPersistenceJobs.remove(groupId)
                if (!saved) setupGroupTab(forceRefresh = true)
            }
        }
    }

    // ---------- Testing ----------
    fun stopPingFromList() {
        testRequests.bulk?.let { onTestsFinished(it.id, cancelled = true) }
        cancelAllPing()
    }

    fun cancelAllPing() {
        bulkTestJob?.cancel()
        bulkTestJob = null
        testRequests.cancelBulk()
        testRequests.invalidateCurrent()
        cancelPendingTestResults()
        _uiState.update { it.copy(testingGuids = emptySet()) }
        resetTestStatus()
        cancelAllPingService()
    }

    private fun resetTestStatus() {
        _uiState.update(testRequests::resetStatus)
    }

    private val reportResults = ConcurrentHashMap<String, ServerAffiliationInfo>()
    private val lastReport = MutableStateFlow<MainTestRequests.Bulk?>(null)
    internal val reportRun = lastReport.asStateFlow()

    fun toggleLatencyOrder() {
        _uiState.update { state ->
            val nextByLatency = !state.byLatency
            state.copy(
                byLatency = nextByLatency,
                sortMode = if (nextByLatency) ServerSortMode.LATENCY else ServerSortMode.DEFAULT,
                sortReversed = false,
            )
        }
    }

    fun setSortMode(mode: ServerSortMode) {
        _uiState.update { state ->
            state.copy(
                sortMode = mode,
                sortReversed = if (mode == ServerSortMode.DEFAULT) false else state.sortReversed,
                byLatency = mode == ServerSortMode.LATENCY,
            )
        }
    }

    fun toggleSortDirection() {
        _uiState.update { state ->
            if (state.sortMode == ServerSortMode.DEFAULT) state
            else state.copy(sortReversed = !state.sortReversed)
        }
    }

    /** Zero-MMKV display sorting computed off the main thread strictly from loaded rows. */
    internal suspend fun sortedOrder(
        rows: List<ServerRowUiModel>,
        mode: ServerSortMode,
        reversed: Boolean,
        locale: Locale,
    ): List<String> = withContext(defaultDispatcher) {
        if (mode == ServerSortMode.DEFAULT) emptyList()
        else sortServerRows(rows, mode, reversed, locale).map { it.guid }
    }

    internal suspend fun latencyOrder(rows: List<ServerRowUiModel>) =
        sortedOrder(rows, ServerSortMode.LATENCY, reversed = false, locale = Locale.getDefault())

    internal fun reportForGroup(group: String, run: MainTestRequests.Bulk?) =
        run?.takeIf { it.covers(group) && MmkvManager.acceptsTest(group, it.revision) }

    internal suspend fun readReport(group: String, run: MainTestRequests.Bulk?): ServerReport = withContext(ioDispatcher) {
        val current = reportForGroup(group, run)
        ServerReport(getServerGuidList(group).distinct().map { id ->
            val test = if (current?.reportOnly == true) reportResults[id] else decodeAffiliationInfo(id)
            ReportRow(id, decodeServerConfig(id)?.remarks.orEmpty(), test ?: ServerAffiliationInfo())
        }).forRun(current?.id)
    }

    internal suspend fun eventNames(ids: Set<String>) = withContext(ioDispatcher) {
        ids.associateWith { decodeServerConfig(it)?.remarks.orEmpty() }
    }

    internal fun testReport(group: String, tcp: Boolean) {
        if (testRequests.isTesting || group.isEmpty()) return
        val request = testRequests.beginBulk(group, reportOnly = true, revision = MmkvManager.testRevision())
        reportResults.clear()
        lastReport.value = request
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        sendMsg2TestService(TestServiceMessage(
            key = AppConfig.MSG_MEASURE_CONFIG_START, subscriptionId = group,
            serverGuids = emptyList(), onlyTcp = tcp, reportOnly = true, revision = request.revision
        ), request.id)
    }

    fun testAllRealPing(onlyTcp: Boolean = false) {
        cancelAllPing()
        val groupId = uiState.value.selectedGroupId
        val query = uiState.value.searchQuery.trim()
        val request = testRequests.beginBulk(groupId, filtered = query.isNotEmpty(), revision = MmkvManager.testRevision())
        reportResults.clear()
        lastReport.value = request
        _uiState.update { it.copy(isTesting = true, status = MainStatus.Testing) }
        bulkTestJob = viewModelScope.launch {
            // Search rendering is debounced. Use the submitted query even before the rows catch up.
            val serverGuids = withContext(ioDispatcher) {
                val ids = applyKeywordFilter(loadGroup(groupId), query).map { it.guid }
                MmkvManager.currentTestGuids(ids, request.revision)
            }
            if (serverGuids.isEmpty()) {
                onTestsFinished(request.id)
                return@launch
            }
            val resetGuids = serverGuids.toHashSet()
            _uiState.update { it.copy(testingGuids = resetGuids) }
            mutableServerGroupState(groupId).update { current ->
                val reset = resetGuids.associateWith { 0L }
                current.copy(
                    servers = applyTestDelayResults(current.servers, reset),
                    rows = applyTestDelayResultsToRows(current.rows, reset)
                )
            }
            val message = TestServiceMessage(
                key = AppConfig.MSG_MEASURE_CONFIG_START,
                subscriptionId = groupId,
                serverGuids = if (request.filtered) serverGuids else emptyList(),
                revision = request.revision,
                onlyTcp = onlyTcp
            )
            withContext(ioDispatcher) {
                MmkvManager.clearAllTestDelayResults(serverGuids, request.revision)
                cacheMutex.withLock {
                    groupDataCache[groupId]?.let { cached ->
                        groupDataCache[groupId] = cached.map { server ->
                            if (server.guid !in resetGuids || server.testDelayMillis == 0L) server
                            else server.copy(testDelayMillis = 0L)
                        }
                    }
                }
            }
            if (activeBulk(request.id) != null) sendMsg2TestService(message, request.id)
        }
    }

    /**
     * Tests latency for a single server without triggering subscription-wide auto-remove or auto-sort.
     */
    fun testSingleServer(guid: String) {
        if (guid.isBlank()) return
        cancelAllPing()
        val groupId = uiState.value.selectedGroupId
        val request = testRequests.beginBulk(groupId, filtered = true, singleServer = true, revision = MmkvManager.testRevision())
        _uiState.update {
            it.copy(
                isTesting = true,
                testingGuids = setOf(guid),
                status = MainStatus.Testing,
            )
        }
        val message = TestServiceMessage(
            key = AppConfig.MSG_MEASURE_CONFIG_START,
            // Blank subscriptionId ensures CoreTestService persists this server's delay without
            // running auto-remove or auto-sort on the whole subscription.
            subscriptionId = "",
            serverGuids = listOf(guid),
            revision = request.revision,
            onlyTcp = false,
        )
        sendMsg2TestService(message, request.id)
    }

    private fun cancelPendingTestResults() {
        testResultFlushJob?.cancel()
        testResultFlushJob = null
        pendingTestResults.clear()
    }

    private var delayDeadline: Job? = null

    fun testCurrentServerRealPing(automatic: Boolean = false) {
        val state = uiState.value
        val active = state.activeProfile ?: return
        if (!state.isRunning || (automatic && (!screenVisible || testRequests.isTesting))) return
        val request = DelayRequest(testRequests.beginCurrent(automatic), active.guid, automatic)
        _uiState.update {
            it.copy(isTesting = true, status = if (automatic && it.status is MainStatus.ConnectionTest) it.status else MainStatus.Testing)
        }
        delayDeadline?.cancel()
        delayDeadline = viewModelScope.launch {
            kotlinx.coroutines.delay(DelayTimeout.currentDeadlineMs(SettingsManager.getRealPingTimeout()))
            if (testRequests.completeCurrent(request.id)) {
                val result = ConnectionTestResult(-1)
                _uiState.update { it.copy(isTesting = testRequests.isTesting, status = MainStatus.ConnectionTest(result), lastTest = result) }
            }
        }
        testCurrentServerRealPingService(request)
    }

    private fun onTestsFinished(requestId: String, cancelled: Boolean = false) {
        val completed = testRequests.completeBulk(requestId) ?: return
        finishBulkUi(completed, cancelled)
    }

    private fun finishBulkUi(completed: MainTestRequests.Bulk, cancelled: Boolean) {
        if (cancelled) cancelPendingTestResults()
        _uiState.update { testRequests.afterBulk(it, completed) }
        if (!completed.singleServer) {
            viewModelScope.launch(ioDispatcher) {
                cacheMutex.withLock { groupDataCache.clear() }
                reloadAllGroups(_uiState.value.groups.map { it.id })
            }
        }
    }

    fun triggerLocateSelectedServer() {
        cancelPendingLocate()
        filterConfig("")
        val state = uiState.value
        val active = state.activeProfile
        locateJob = viewModelScope.launch(ioDispatcher) {
            val selected = (if (state.isRunning) active?.guid else getSelectServer()) ?: return@launch
            val profile = decodeServerConfig(selected)
            val groupId = profile?.let { locateProfileGroupId(it.subscriptionId, uiState.value.groups) }
            if (groupId == null) {
                withContext(Dispatchers.Main) {
                    toast(R.string.toast_server_not_found_in_group)
                }
                return@launch
            }
            val servers = loadGroup(groupId, forceRefresh = true)
            ensureActive()
            if (state.isRunning && uiState.value.activeProfile?.guid != selected) return@launch
            updateGroupUi(groupId, servers)
            if (_uiState.value.selectedGroupId != groupId) {
                setSelectedSubscriptionId(groupId)
            }
            val target = LocateTarget(groupId, selected)
            withContext(Dispatchers.Main) {
                _uiState.update { it.copy(selectedGroupId = groupId, locateTarget = target) }
                expireTarget(target)
            }
        }
    }

    private fun consumeLocateTarget(target: LocateTarget) {
        _uiState.update { state ->
            if (state.showsTarget(target)) state.copy(locateTarget = null) else state
        }
    }

    // ---------- Running state ----------
    private var connectingTimeout: Job? = null
    private var stopWhenStarted = false

    /** A restart reports a stop before the start, so a stop alone does not end the waiting. */
    fun setConnecting(connecting: Boolean) {
        connectingTimeout?.cancel()
        stopWhenStarted = false
        if (uiState.value.isConnecting != connecting) _uiState.update { it.copy(isConnecting = connecting) }
        if (!connecting) return
        // A launch may fail without any service event.
        connectingTimeout = viewModelScope.launch {
            delay(CONNECTING_TIMEOUT_MS)
            _uiState.update { it.copy(isConnecting = false) }
        }
    }

    /** A service that is still starting does not hear the stop, so the stop is repeated once it reports itself. */
    fun cancelConnecting() {
        setConnecting(false)
        LauncherManager.stopService(app)
        stopWhenStarted = true
        connectingTimeout = viewModelScope.launch {
            delay(CONNECTING_TIMEOUT_MS)
            stopWhenStarted = false
        }
    }

    private val _playerProfile = MutableStateFlow<PlayerProfile?>(null)

    /** Kept here, so a rotation does not show an empty screen first. */
    internal val playerProfile = _playerProfile.asStateFlow()

    internal suspend fun loadPlayerProfile(guid: String?) {
        val revBeforeRead = exitCountryTracker.snapshotRevision()
        val loaded = withContext(ioDispatcher) {
            val config = guid?.let(::decodeServerConfig)
            val groupName = config?.subscriptionId?.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }
                ?.let { decodeSubscription(it)?.remarks }
            val tech = if (guid != null && config != null) {
                ServerTech.of(config, OutboundSummary.load(guid, config.configType))
            } else {
                null
            }
            PlayerProfile(
                name = config?.remarks,
                hasServers = getServerGuidList("").isNotEmpty(),
                exitCountry = if (guid != null && config != null) ExitCountryStore.loadCountry(guid, config) else null,
                guid = guid,
                groupName = groupName,
                tech = tech,
            )
        }
        val mergedExit = if (guid != null && loaded.name != null) {
            exitCountryTracker.mergeSingle(guid, loaded.exitCountry, revBeforeRead)
        } else {
            loaded.exitCountry
        }
        _playerProfile.value = if (mergedExit == loaded.exitCountry) loaded else loaded.copy(exitCountry = mergedExit)
    }

    private var profileJob: Job? = null

    // A missing/deleted row never acknowledges a locate. Bound its lifetime independently of composition.
    private suspend fun expireTarget(target: LocateTarget) {
        withTimeoutOrNull(10_000) { uiState.first { it.locateTarget !== target } }
        if (uiState.value.locateTarget === target) clearLocateTarget()
    }

    private var navigationVersion = 0L
    private var screenVisible = false
    private var locateJob: Job? = null
    private var snapshotTimeoutJob: Job? = null
    private val openReveal = ActiveServerReveal()

    fun onAppOpened() {
        openReveal.onAppOpened()
        snapshotTimeoutJob?.cancel()
        snapshotTimeoutJob = viewModelScope.launch {
            kotlinx.coroutines.delay(OPEN_REVEAL_SNAPSHOT_TIMEOUT_MS)
            openReveal.cancel()
        }
        MessageHelper.sendMsg2Service(app, AppConfig.MSG_REGISTER_CLIENT, "")
    }

    fun setMainVisible(visible: Boolean) {
        if (screenVisible == visible) return
        screenVisible = visible
        if (visible) {
            autoTierModel.refresh()
            tryRevealActiveProfile()
        } else {
            if (testRequests.cancelAutomatic()) {
                delayDeadline?.cancel()
                resetTestStatus()
            }
            cancelPendingLocate()
        }
    }

    fun cancelAutoReveal() {
        openReveal.cancel()
        snapshotTimeoutJob?.cancel()
        snapshotTimeoutJob = null
        if (uiState.value.locateTarget?.automatic == true) clearLocateTarget()
    }

    fun cancelPendingLocate() {
        openReveal.cancel()
        snapshotTimeoutJob?.cancel()
        snapshotTimeoutJob = null
        clearLocateTarget()
    }

    private fun clearLocateTarget() {
        navigationVersion++
        locateJob?.cancel()
        locateJob = null
        if (uiState.value.locateTarget != null) {
            _uiState.update { it.copy(locateTarget = null, locateVersion = navigationVersion) }
        }
    }

    private fun tryRevealActiveProfile() {
        val target = openReveal.consumeTarget(uiState.value, screenVisible) ?: return
        locateJob?.cancel()
        locateJob = viewModelScope.launch {
            val exists = withContext(ioDispatcher) {
                val servers = loadGroup(target.groupId, forceRefresh = true)
                ensureActive()
                updateGroupUi(target.groupId, servers)
                servers.any { it.guid == target.serverGuid }
            }
            if (!exists || uiState.value.activeProfile?.guid != target.serverGuid) return@launch
            _uiState.update { it.copy(locateTarget = target) }
            expireTarget(target)
        }
    }

    private fun resolveActiveProfile(running: RunningProfile) {
        val guid = running.guid
        profileJob?.cancel()
        profileJob = viewModelScope.launch {
            val selectionBeforeRead = uiState.value.selectedGuid
            val exitRevBeforeRead = exitCountryTracker.snapshotRevision()
            val loaded = withContext(ioDispatcher) {
                val decoded = decodeServerConfig(guid)
                val groupId = (decoded?.subscriptionId ?: running.subscriptionId)?.ifEmpty { AppConfig.DEFAULT_SUBSCRIPTION_ID }.orEmpty()
                val groupName = groupId.takeIf { it.isNotEmpty() }?.let { decodeSubscription(it)?.remarks }
                val tech = decoded?.let { ServerTech.of(it, OutboundSummary.load(guid, it.configType)) }
                val exitCountry = decoded?.let { ExitCountryStore.loadCountry(guid, it) }
                ResolvedActiveProfile(decoded, getSelectServer(), exitCountry, groupId, groupName, tech)
            }
            _uiState.update { state ->
                if (state.activeProfile?.guid != guid) state
                else {
                    val resolvedExit = if (loaded.profile == null) null else {
                        exitCountryTracker.mergeSingle(guid, loaded.exitCountry, exitRevBeforeRead)
                    }
                    state.copy(
                        activeProfile = ActiveProfile(
                            guid = guid,
                            name = running.displayName ?: loaded.profile?.remarks.orEmpty(),
                            groupId = loaded.groupId,
                            missing = loaded.profile == null,
                            exitCountry = resolvedExit,
                            groupName = loaded.groupName,
                            tech = loaded.tech,
                        ),
                        selectedGuid = if (selectionBeforeRead == state.selectedGuid) loaded.selected else state.selectedGuid
                    )
                }
            }
            tryRevealActiveProfile()
        }
    }

    private fun updateRunningState(running: Boolean, clearTestingText: Boolean = true, guid: String? = null, blocked: Boolean = false) {
        if (!running || blocked) {
            openReveal.onServiceStopped()
            snapshotTimeoutJob?.cancel()
            snapshotTimeoutJob = null
            tierModel.reset()
            clearTrafficStats()
            autoTierModel.runningChanged(null)
            profileJob?.cancel()
            clearLocateTarget()
        }
        if (!running || clearTestingText) testRequests.invalidateCurrent()
        _uiState.update { state ->
            state.copy(
                isRunning = running,
                vpnBlocked = blocked,
                startedAt = if (running && !blocked) state.startedAt else 0,
                lastTest = state.lastTest.takeIf { running && !clearTestingText },
                activeProfile = guid?.let { state.activeProfile?.takeIf { it.guid == guid } ?: ActiveProfile(guid) },
                isTesting = testRequests.isTesting,
                status = if (!clearTestingText && state.isRunning == running) state.status
                else if (running && !blocked) MainStatus.Connected else MainStatus.Disconnected
            )
        }
    }

    override fun onCleared() {
        tierModel.reset()
        setupGroupJob?.cancel()
        preloadJob?.cancel()
        selectedGroupLoadJob?.cancel()
        reloadJob?.cancel()
        filterJob?.cancel()
        cancelAllPing()
        unregisterServiceReceiver()
        super.onCleared()
    }

    private data class ResolvedActiveProfile(
        val profile: ProfileItem?,
        val selected: String?,
        val exitCountry: String?,
        val groupId: String,
        val groupName: String?,
        val tech: ServerTech?,
    )

    // ---------- Encapsulated Storage Helpers ----------
    private fun getSelectedSubscriptionId(): String =
        MmkvManager.decodeSettingsString(AppConfig.CACHE_SUBSCRIPTION_ID, "").orEmpty()

    private fun setSelectedSubscriptionId(id: String) {
        MmkvManager.encodeSettings(AppConfig.CACHE_SUBSCRIPTION_ID, id)
    }

    private fun getSelectServer(): String? =
        MmkvManager.getSelectServer()

    private fun setSelectServer(guid: String) {
        MmkvManager.setSelectServer(guid)
    }

    private fun getConfirmRemove(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_CONFIRM_REMOVE, false)

    private fun getDoubleColumnDisplay(): Boolean =
        MmkvManager.decodeSettingsBool(AppConfig.PREF_DOUBLE_COLUMN_DISPLAY, false)

    private fun decodeServerConfig(guid: String): ProfileItem? =
        MmkvManager.decodeServerConfig(guid)

    private fun decodeAffiliationInfo(guid: String): ServerAffiliationInfo? =
        MmkvManager.decodeServerAffiliationInfo(guid)

    private fun decodeSubscription(id: String) =
        MmkvManager.decodeSubscription(id)

    private fun removeServer(guid: String) =
        MmkvManager.removeServer(guid)

    private fun removeAllServer(): Int =
        MmkvManager.removeAllServer()

    private fun removeInvalidServer(guid: String): Int =
        MmkvManager.removeInvalidServer(guid)

    private fun moveServerInGroup(groupId: String, fromGuid: String, toGuid: String) =
        MmkvManager.moveServerInGroup(groupId, fromGuid, toGuid)

    private fun getSubsList(): List<String> =
        MmkvManager.decodeSubsList()

    private fun initAssets() {
        SettingsManager.initAssets(app, app.assets)
    }

    private fun syncSubscriptions() {
        SubscriptionUpdater.sync(app)
    }

    private fun getSubscriptions(): List<SubscriptionCache> {
        val result = mutableListOf<SubscriptionCache>()
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_GROUP_ALL_DISPLAY)) {
            result += SubscriptionCache(
                guid = "",
                subscription = SubscriptionItem().apply {
                    remarks = getString(R.string.filter_config_all)
                }
            )
        }
        result += MmkvManager.decodeSubscriptions()
        return result
    }

    private fun getServerGuidList(groupId: String): List<String> =
        if (groupId.isEmpty()) {
            MmkvManager.decodeAllServerList()
        } else {
            MmkvManager.decodeServerList(groupId)
        }

    private fun removeInvalidServersInGroup(groupId: String): Int =
        if (groupId.isEmpty()) {
            MmkvManager.removeInvalidServer("")
        } else {
            getServerGuidList(groupId).sumOf { MmkvManager.removeInvalidServer(it) }
        }

    private fun sortByTestResultsForSub(subId: String) {
        AngConfigManager.sortByTestResultsForSub(subId)
    }

    private fun shareNonCustomConfigsToClipboard(guids: List<String>): Int =
        AngConfigManager.shareNonCustomConfigsToClipboard(app, guids)

    private fun share2QRCode(guid: String): Bitmap? =
        AngConfigManager.share2QRCode(guid)

    private fun sendMsg2TestService(msg: TestServiceMessage, requestId: String? = null) {
        MessageHelper.sendMsg2TestService(app, msg, requestId)
    }

    private fun cancelAllPingService() {
        sendMsg2TestService(
            TestServiceMessage(key = AppConfig.MSG_MEASURE_CONFIG_CANCEL)
        )
    }

    private fun testCurrentServerRealPingService(request: DelayRequest) {
        val requestId = request.id
        MessageHelper.sendMsg2ServiceForResult(app, AppConfig.MSG_MEASURE_DELAY, request) { handled ->
            if (!handled) {
                viewModelScope.launch {
                    if (testRequests.completeCurrent(requestId)) resetTestStatus()
                }
            }
        }
    }

    // ---------- Factory ----------
    class Factory(private val application: Application) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
            if (modelClass.isAssignableFrom(MainViewModel::class.java)) {
                return MainViewModel(application, extras.createSavedStateHandle()) as T
            }
            throw IllegalArgumentException("Unknown ViewModel class")
        }
    }

    private companion object {
        const val SEARCH_QUERY_KEY = "main_search_query"
        const val TEST_RESULT_FLUSH_INTERVAL_MS = 500L
        const val OPEN_REVEAL_SNAPSHOT_TIMEOUT_MS = 3_000L
        const val CONNECTING_TIMEOUT_MS = 30_000L
    }
}
