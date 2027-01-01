package com.v2ray.ang.service

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.ActiveProbe
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.DelayTimeout
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.RefreshBinding
import com.v2ray.ang.util.LogUtil
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.supervisorScope

internal class TierUpstream<T : Any> {
    val current = MutableStateFlow<T?>(null)

    fun available(network: T) {
        current.value = network
    }

    fun lost(network: T) {
        current.compareAndSet(network, null)
    }
}

internal fun tierSignals(network: Flow<Any?>, handover: Flow<Long>, pause: Flow<Long>): Flow<TierSignal> =
    combine(network, handover, pause) { net, ver, paused -> TierSignal(net, net != null, ver, paused) }

internal class AutoTierMonitor(private val service: CoreVpnService, private val journal: TierJournal) : AutoTierEnv {
    private val connectivity = service.getSystemService(ConnectivityManager::class.java)

    private val upstream = TierUpstream<Network>()
    private var polling = false

    private fun currentNetwork(): Network? {
        val network = (if (polling) connectivity.activeNetwork else upstream.current.value) ?: return null
        val caps = connectivity.getNetworkCapabilities(network) ?: return null
        return network.takeIf {
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        }
    }

    suspend fun run() = supervisorScope {
        val engine = AutoTierEngine(
            env = this@AutoTierMonitor,
            journal = journal,
            clock = SystemClock::elapsedRealtime,
            wallClock = System::currentTimeMillis,
            sleep = { delay(it) }
        )
        // Android can report our own VPN as the default. Match the tunnel's physical
        // upstream until NetworkMonitor exposes it on every supported Android version.
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(current: Network) = upstream.available(current)
            override fun onLost(lost: Network) = upstream.lost(lost)
        }
        try {
            connectivity.requestNetwork(request, callback)
        } catch (e: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "VPN auto tiers: network registration failed", e)
            polling = true
            return@supervisorScope service.autoTierPauseVersion.collectLatest { engine.run(this, null) }
        }
        try {
            engine.run(this, tierSignals(upstream.current, CoreServiceManager.handoverVersion, service.autoTierPauseVersion))
        } finally {
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (e: RuntimeException) {
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: network unregistration failed", e)
            }
        }
    }

    override fun searching(active: Boolean) = NotificationManager.setAutoTierSearching(active)

    override fun isTransientlyUnavailable(): Boolean = CoreServiceManager.isCoreReloading

    override fun delayTestUrl(): String = SettingsManager.getDelayTestUrl()

    override fun inFlightNativeProbes(): Int = AutoTierNativeProbes.inFlight

    override fun failed(guid: String?, e: Exception) {
        LogUtil.w(AppConfig.TAG, "VPN auto tiers: evaluation failed profile=$guid type=${e.javaClass.simpleName}")
    }

    override fun switch(
        snapshot: TierSnapshot,
        target: String,
        candidate: ProfileItem,
        onRestored: () -> Unit,
        valid: () -> Boolean
    ): Boolean {
        val running = snapshot.run as? CoreServiceManager.RunningVpn ?: return false
        return CoreServiceManager.switchVpnProfile(running, target, candidate, onRestored, valid, snapshot.refresh)
    }

    override fun canCommit(snapshot: TierSnapshot, target: String, candidate: ProfileItem): Boolean {
        if (CoreServiceManager.runningVpn !== snapshot.run) return false
        val refresh = snapshot.refresh
        if (refresh == null) {
            if (MmkvManager.getSelectServer() != snapshot.active || eligible(snapshot.active) != snapshot.config) return false
        } else {
            if (refresh != MmkvManager.refreshFor(snapshot.active, refresh.fingerprint)) return false
            if (!refresh.accepts(target, candidate)) return false
        }
        if (eligible(target) != candidate) return false
        val network = snapshot.network as? Network ?: return false
        if (currentNetwork() != network) return false
        if (AutoTierSettings.load() != snapshot.settings) return false
        val targetGroup = candidate.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        if (refresh?.target == null) {
            if (!snapshot.settings.enabled || targetGroup !in snapshot.settings.groupIds) return false
            if (refresh != null &&
                AutoTierScope.groupsForReplacement(snapshot.settings, refresh.group, snapshot.active, refresh.rejected) != snapshot.groups
            ) return false
        }
        val sub = MmkvManager.decodeSubscription(targetGroup) ?: return false
        if (!AutoTierPolicy.isEligibleGroup(sub.prevProfile, sub.nextProfile)) return false
        return target in MmkvManager.decodeServerList(targetGroup)
    }

    override fun rejectRefresh(refresh: RefreshBinding): Boolean {
        if (!MmkvManager.rejectRefresh(refresh)) return false
        CoreServiceManager.reportRestoredProfile(service, refresh.source)
        return true
    }

    override fun snapshot(): TierSnapshot? {
        if (CoreServiceManager.isCoreReloading) return null
        val settings = AutoTierSettings.load()
        val profile = CoreServiceManager.runningVpn ?: return null
        val network = currentNetwork() ?: return null
        val refresh = MmkvManager.refreshFor(profile.guid, profile.fingerprint)
        val groups = when {
            refresh?.target != null -> emptyList()
            !settings.enabled -> return null
            refresh != null -> AutoTierScope.groupsForReplacement(settings, refresh.group, profile.guid, refresh.rejected)
            else -> AutoTierScope.groupsFor(settings, profile.guid) { it == profile.config }
        } ?: return null
        return TierSnapshot(
            profile, profile.guid, profile.config, network, settings, groups, delayTestUrl(),
            manualSelection = service.manualSwitch.lastSuccess,
            refresh = refresh,
        )
    }

    override fun eligible(guid: String): ProfileItem? = AutoTierScope.eligible(guid)

    override suspend fun measure(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        download: TierDownload?,
        onData: () -> Unit
    ): TierSample {
        var timedOut = false
        val settings = snapshot.settings
        val active = guid == snapshot.active
        val url = download?.url ?: snapshot.checkUrl
        currentCoroutineContext().ensureActive()
        val method = snapshot.probeMethod(guid, download != null)
        val ms = if (method == ProbeMethod.DOWNLOAD_LOCAL_PROXY) {
            measureActiveDownload(workers, url, guid, settings.timeoutSeconds, checkNotNull(snapshot.activeProbe), onData)
        } else {
            AutoTierNativeProbes.measure(workers, settings.timeoutSeconds * 1000L, { timedOut = true }) {
                val config = CoreConfigManager.getV2rayConfig4Speedtest(service, guid)
                currentCoroutineContext().ensureActive()
                if (!config.status) -1L else CoreNativeManager.measureOutboundDelay(
                    config.content, url, DelayTimeout.candidateSeconds(SettingsManager.getRealPingTimeout(), settings.timeoutSeconds)
                )
            }
        }
        currentCoroutineContext().ensureActive()
        LogUtil.i(AppConfig.TAG, "VPN auto tiers: profile=$guid active=$active download=$download method=$method elapsedMs=$ms")
        val outcome = when {
            timedOut || ms == -2L -> ProbeOutcome.TIMEOUT
            ms == -3L -> ProbeOutcome.TLS
            ms < 0L -> ProbeOutcome.ERROR
            download != null && !AutoTierPolicy.downloadPassed(ms, settings.minKibPerSecond) -> ProbeOutcome.SLOW
            else -> ProbeOutcome.OK
        }
        return TierSample(ms, outcome, download)
    }

    private suspend fun measureActiveDownload(
        workers: CoroutineScope,
        url: String,
        guid: String,
        timeout: Int,
        probe: ActiveProbe,
        onData: () -> Unit
    ): Long {
        val client = probe.client(timeout)
        val request = okhttp3.Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        val call = client.newCall(request)
        call.timeout().timeout(timeout.toLong(), TimeUnit.SECONDS)
        val start = SystemClock.elapsedRealtime()
        val task = workers.async {
            call.execute().use { response ->
                if (response.code != 200 || !AutoTierPolicy.fullSample(response.body.byteStream(), onData)) return@async -1L
                SystemClock.elapsedRealtime() - start
            }
        }
        return try {
            task.await()
        } catch (e: IOException) {
            LogUtil.w(AppConfig.TAG, "VPN auto tiers: download failed profile=$guid type=${e.javaClass.simpleName}")
            when (e) {
                is javax.net.ssl.SSLException -> -3L
                is java.io.InterruptedIOException -> -2L
                else -> -1L
            }
        } finally {
            call.cancel()
            task.cancel()
            client.connectionPool.evictAll()
        }
    }
}
