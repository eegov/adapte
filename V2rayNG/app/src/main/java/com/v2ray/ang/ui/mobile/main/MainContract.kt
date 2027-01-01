package com.v2ray.ang.ui.mobile.main

import android.graphics.Bitmap
import com.v2ray.ang.dto.ConnectionTestResult
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RealPingResult
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.ui.mobile.main.component.ServerTech
import java.util.UUID

/** Locale-neutral state formatted only when it reaches the main UI. */
sealed interface MainStatus {
    data object Disconnected : MainStatus
    data object Connected : MainStatus
    data object Testing : MainStatus
    data class TestProgress(val progress: String) : MainStatus
    data class ConnectionTest(val result: ConnectionTestResult) : MainStatus
}

data class ActiveProfile(
    val guid: String,
    val name: String = "",
    val groupId: String = "",
    val missing: Boolean = false,
    val exitCountry: String? = null,
    val groupName: String? = null,
    val tech: ServerTech? = null,
)

/** What the auto tier toggle shows. OFF means that no existing group is selected. */
enum class AutoTierMode { OFF, AUTO, PINNED, INACTIVE_FOR_SERVER, INACTIVE_IN_MODE }

/**
 * Main UI state
 */
data class MainUiState(
    val groups: List<GroupMapItem> = emptyList(),
    val selectedGroupId: String = "",
    val selectedGuid: String? = null,
    val activeProfile: ActiveProfile? = null,
    val isRunning: Boolean = false,
    val vpnBlocked: Boolean = false,
    /** The user asked for a start or a restart and the service has not confirmed it yet. */
    val isConnecting: Boolean = false,
    /** SystemClock.elapsedRealtime() of the VPN start, zero while unknown. */
    val startedAt: Long = 0,
    /** The last check of the running server. A group test replaces [status], but not this. */
    val lastTest: ConnectionTestResult? = null,
    /** Grows when servers are added, removed or edited. */
    val serversVersion: Long = 0,
    val isTesting: Boolean = false,
    /** Server GUIDs currently being latency-tested (group ping or single-server ping). */
    val testingGuids: Set<String> = emptySet(),
    val status: MainStatus = MainStatus.Disconnected,
    val searchQuery: String = "",
    val sortMode: ServerSortMode = ServerSortMode.DEFAULT,
    val sortReversed: Boolean = false,
    val byLatency: Boolean = false,
    val latencyRevision: Long = 0,
    val locateVersion: Long = 0,
    val locateTarget: LocateTarget? = null,
    val confirmRemove: Boolean = false,
    val doubleColumnDisplay: Boolean = false,
    val shareQRCodeBitmap: Bitmap? = null
)

/**
 * Whether choosing [guid] has to restart a running service. The server that already runs only becomes the chosen one:
 * after a failover the two may differ. While a restart is under way the running server is about to change.
 *
 * @param storedGuid the choice in the storage. The service writes it before a failover reaches this state, so when it is
 * not [guid], the service may already be leaving the server that is shown as running.
 */
internal fun MainUiState.needsRestartFor(guid: String, storedGuid: String?): Boolean =
    if (guid == selectedGuid) {
        isRunning && !isConnecting && storedGuid == guid && (vpnBlocked || activeProfile != null && activeProfile.guid != guid)
    } else {
        isConnecting || !isRunning || activeProfile?.guid != guid || storedGuid != guid
    }

/**
 * All possible user interaction intents
 */
sealed interface MainAction {
    data object Initialize : MainAction
    data object RefreshGroups : MainAction
    data object ToggleService : MainAction
    data object CancelConnecting : MainAction
    data object TestCurrentServer : MainAction
    data class TestSingleServer(val guid: String) : MainAction
    data object TestAllServers : MainAction
    data object TestRealAllServers : MainAction
    data class SetSortMode(val mode: ServerSortMode) : MainAction
    data object ToggleSortDirection : MainAction
    data object RemoveAllServers : MainAction
    data object RemoveDuplicateServers : MainAction
    data object RemoveInvalidServers : MainAction
    data object SortByTestResults : MainAction
    data object UpdateSubscriptions : MainAction
    data object ExportAll : MainAction

    data object ImportQRcode : MainAction
    data object ImportClipboard : MainAction
    data object ImportConfigLocal : MainAction
    data class ImportManually(val type: Int) : MainAction
    data object CreateSubscription : MainAction
    data object RestartService : MainAction
    data object LocateSelectedServer : MainAction
    data class SetAutoTiersPaused(val paused: Boolean) : MainAction
    data class EnableAutoTiers(val groupIds: List<String>) : MainAction
    data object RequestEnableAutoTiers : MainAction
    data object ConfigureAutoTiers : MainAction

    data class SelectGroup(val groupId: String) : MainAction
    data class EditGroup(val groupId: String) : MainAction
    data class SelectServer(val guid: String) : MainAction
    data class RemoveServer(val guid: String) : MainAction
    data class EditServer(val guid: String, val profile: ProfileItem) : MainAction
    data class Search(val query: String) : MainAction
    data class ShareQRCode(val guid: String) : MainAction
    data class ShareClipboard(val guid: String) : MainAction
    data class ShareFullContent(val guid: String) : MainAction
    data object DismissQRCodeDialog : MainAction

    data class ImportBatchConfig(val configText: String) : MainAction

    data class LocateHandled(val target: LocateTarget) : MainAction
    data class MoveServer(val groupId: String, val fromGuid: String, val toGuid: String) : MainAction
    data object Exit : MainAction
}

/**
 * Events received from background V2Ray Core and Test services
 */
sealed class MainServiceEvent {
    data class StateRunning(val profile: RunningProfile, val started: Boolean) : MainServiceEvent()
    data object StateVpnBlocked : MainServiceEvent()
    data object StateNotRunning : MainServiceEvent()
    data class StateStartFailure(val message: String? = null) : MainServiceEvent()
    data object StateStopSuccess : MainServiceEvent()
    data class MeasureDelayResult(val result: ConnectionTestResult, val requestId: String) : MainServiceEvent()
    data class MeasureDelayCancelled(val requestId: String) : MainServiceEvent()
    data class MeasureConfigSuccess(val result: RealPingResult, val requestId: String) : MainServiceEvent()
    data class MeasureConfigNotify(val progress: String, val requestId: String) : MainServiceEvent()
    data class MeasureConfigFinish(val requestId: String) : MainServiceEvent()
    data class MeasureConfigCancelled(val requestId: String) : MainServiceEvent()
    data class ExitCountryUpdated(val guid: String, val countryCode: String) : MainServiceEvent()
    data object SubUpdateFinish : MainServiceEvent()
}

/** Main-thread request ownership; a late reply must not complete a newer test. */
internal class MainTestRequests {
    data class Bulk(
        val id: String,
        val groupId: String,
        val reportOnly: Boolean,
        val filtered: Boolean,
        val singleServer: Boolean = false,
        val revision: Long = 0L,
    ) {
        fun covers(group: String) = groupId.isEmpty() || groupId == group
    }

    private var current: String? = null
    private var automaticId: String? = null
    private var lastResult: String? = null
    var bulk: Bulk? = null
        private set
    val isTesting: Boolean get() = current != null || bulk != null

    fun beginCurrent(automatic: Boolean = false): String = UUID.randomUUID().toString().also {
        automaticId = it.takeIf { automatic }
        lastResult = null
        current = it
    }

    fun cancelAutomatic(): Boolean {
        val id = automaticId ?: return false
        automaticId = null
        return completeCurrent(id)
    }

    fun acceptResult(id: String): Boolean {
        if (id == lastResult) return true
        if (!completeCurrent(id)) return false
        lastResult = id
        return true
    }

    fun completeCurrent(id: String): Boolean {
        if (id != current) return false
        current = null
        return true
    }

    fun invalidateCurrent() {
        automaticId = null
        lastResult = null
        current = null
    }

    var checkedRevision: Long = 0L
        private set
    var partial: Boolean = false
        private set

    fun beginBulk(
        groupId: String,
        reportOnly: Boolean = false,
        filtered: Boolean = false,
        singleServer: Boolean = false,
        revision: Long = 0L,
    ): Bulk =
        Bulk(UUID.randomUUID().toString(), groupId, reportOnly, filtered, singleServer, revision).also {
            lastResult = null
            checkedRevision = revision
            partial = false
            bulk = it
        }

    enum class ScopeChange { UNCHANGED, REDUCED, EXPIRED, SUPERSEDED }

    fun recheckBulk(
        request: Bulk,
        revision: Long,
        pending: Set<String>,
        valid: Set<String>?,
    ): ScopeChange {
        if (bulk != request || revision < checkedRevision) return ScopeChange.SUPERSEDED
        if (valid == null || (pending.isNotEmpty() && pending.none(valid::contains))) {
            completeBulk(request.id)
            return ScopeChange.EXPIRED
        }
        checkedRevision = revision
        if (valid.containsAll(pending)) return ScopeChange.UNCHANGED
        partial = true
        return ScopeChange.REDUCED
    }

    fun completeBulk(id: String): Bulk? {
        val request = bulk?.takeIf { it.id == id } ?: return null
        bulk = null
        return request
    }

    fun acceptsProgress(id: String): Boolean = bulk?.id == id && !partial

    fun afterBulk(state: MainUiState, completed: Bulk): MainUiState = resetStatus(state).copy(
        testingGuids = emptySet(),
        latencyRevision = if (completed.reportOnly) state.latencyRevision else state.latencyRevision + 1,
    )

    fun resetStatus(state: MainUiState): MainUiState = state.copy(
        isTesting = isTesting,
        status = when {
            isTesting -> MainStatus.Testing
            state.isRunning -> MainStatus.Connected
            else -> MainStatus.Disconnected
        },
    )

    fun cancelBulk() {
        bulk = null
    }
}
