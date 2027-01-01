package com.v2ray.ang.vm

import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.service.AutoTierScope
import com.v2ray.ang.ui.mobile.main.AutoTierMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * @property unpaused What the toggle shows without the pause.
 * @property switching The stored selection or profile differs from the running one, as it does during every switch.
 */
internal data class AutoTierView(val unpaused: AutoTierMode, val paused: Boolean, val switching: Boolean = false) {
    val mode: AutoTierMode get() = if (paused && unpaused != AutoTierMode.OFF) AutoTierMode.PINNED else unpaused
}

/** Reads storage, so call it off the main thread. [running] is null while the service is stopped. */
internal fun readAutoTierView(running: RunningProfile?): AutoTierView {
    val settings = AutoTierSettings.load()
    val groups = MmkvManager.decodeSubsList()
    if (settings.groupIds.none { it in groups }) return AutoTierView(AutoTierMode.OFF, settings.paused)
    val vpn = if (running != null) running.vpnFingerprint != null
    else SettingsManager.isVpnMode() && !SettingsManager.isRootMode()
    if (!vpn) return AutoTierView(AutoTierMode.INACTIVE_IN_MODE, settings.paused)
    val guid = running?.guid ?: MmkvManager.getSelectServer().orEmpty()
    val unchanged = { config: ProfileItem ->
        running == null || AutoTierScope.fingerprint(config) == running.vpnFingerprint
    }
    if (AutoTierScope.groupsFor(settings, guid, unchanged) != null) return AutoTierView(AutoTierMode.AUTO, settings.paused)
    val refresh = running?.let { MmkvManager.refreshFor(guid, it.vpnFingerprint) }
    if (refresh != null && refresh.target == null &&
        AutoTierScope.groupsForReplacement(settings, refresh.group, guid, refresh.rejected) != null
    ) return AutoTierView(AutoTierMode.AUTO, settings.paused)
    val switching = running != null &&
        (MmkvManager.getSelectServer() != guid || MmkvManager.decodeServerConfig(guid)?.let(unchanged) != true)
    return AutoTierView(AutoTierMode.INACTIVE_FOR_SERVER, settings.paused, switching)
}

/** Main-thread owner of the auto tier toggle. Edits run in request order and only the newest request publishes. */
internal class AutoTierModeModel(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val read: (RunningProfile?) -> AutoTierView = ::readAutoTierView,
    private val store: (Boolean) -> Unit,
    private val onFailure: (Exception) -> Unit
) {
    private val current = MutableStateFlow<AutoTierMode?>(null)
    val mode = current.asStateFlow()
    private val replaceable = MutableStateFlow(false)

    /** Auto failover would act for the running server without the pause. */
    val canReplacePinned = replaceable.asStateFlow()
    private var view: AutoTierView? = null
    // A view read before the service reported itself says nothing about the running profile.
    private var viewWhileRunning = false
    private var running: RunningProfile? = null
    private val editing = Mutex()
    private var newest = 0L

    fun runningChanged(profile: RunningProfile?) {
        running = profile
        refresh()
    }

    fun refresh() = update(null)

    fun setPaused(paused: Boolean) {
        // Show the choice at once, so that a quick second tap asks for the opposite state.
        view?.let {
            view = it.copy(paused = paused)
            current.value = view?.mode
        }
        update(paused)
    }

    private fun update(paused: Boolean?) {
        val request = ++newest
        scope.launch {
            var next = editing.withLock {
                if (paused != null) {
                    try {
                        withContext(io) { store(paused) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        onFailure(e)
                    }
                }
                readView()
            }
            // A switch stores its choice before the service reports it. Its report replaces this request.
            if (next.switching && viewWhileRunning && request == newest) {
                delay(SETTLE_MS)
                if (request == newest) next = readView()
            }
            if (request == newest) publish(next)
        }
    }

    private suspend fun readView(): AutoTierView {
        val profile = running
        return withContext(io) { read(profile) }
    }

    private fun publish(next: AutoTierView) {
        view = next
        viewWhileRunning = running != null
        current.value = next.mode
        replaceable.value = next.unpaused == AutoTierMode.AUTO
    }

    companion object {
        const val SETTLE_MS = 3_000L
    }
}
