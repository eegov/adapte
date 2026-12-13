package com.v2ray.ang.service

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.core.CoreServiceManager
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.supervisorScope

internal class AutoTierMonitor(private val service: CoreVpnService, private val journal: TierJournal) : AutoTierEnv {
    private val connectivity = service.getSystemService(ConnectivityManager::class.java)

    private data class NetworkSignal(val network: Network?, val ready: Boolean)

    private fun isUsable(caps: NetworkCapabilities?): Boolean = caps != null &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    private fun currentSignal(): NetworkSignal {
        val current = connectivity.activeNetwork ?: return NetworkSignal(null, false)
        return NetworkSignal(current, isUsable(connectivity.getNetworkCapabilities(current)))
    }

    suspend fun run() = supervisorScope {
        val engine = AutoTierEngine(
            env = this@AutoTierMonitor,
            journal = journal,
            clock = SystemClock::elapsedRealtime,
            wallClock = System::currentTimeMillis,
            sleep = { delay(it) }
        )
        val network = MutableStateFlow(currentSignal())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(current: Network) {
                val ready = isUsable(connectivity.getNetworkCapabilities(current))
                network.value = NetworkSignal(current, ready)
            }

            override fun onCapabilitiesChanged(current: Network, capabilities: NetworkCapabilities) {
                val tracked = network.value.network
                if (current == tracked || current == connectivity.activeNetwork) {
                    network.value = NetworkSignal(current, isUsable(capabilities))
                }
            }

            override fun onLost(lost: Network) {
                val current = network.value
                if (current.network == lost) {
                    network.compareAndSet(current, NetworkSignal(null, false))
                }
            }
        }
        try {
            connectivity.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            LogUtil.w(AppConfig.TAG, "VPN auto tiers: network registration failed", e)
            return@supervisorScope engine.run(this, null)
        }
        try {
            engine.run(this, combine(network, CoreServiceManager.handoverVersion) { net, ver ->
                TierSignal(net.network, net.ready, ver)
            })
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

    override fun localProxyAvailable(): Boolean = SettingsManager.isUsingHevTun() ||
        MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)

    override fun inFlightNativeProbes(): Int = AutoTierNativeProbes.inFlight

    override fun failed(snapshot: TierSnapshot?, e: Exception) {
        LogUtil.w(AppConfig.TAG, "VPN auto tiers: evaluation failed profile=${snapshot?.active} type=${e.javaClass.simpleName}")
    }

    override fun switch(
        snapshot: TierSnapshot,
        target: String,
        candidate: ProfileItem,
        onRestored: () -> Unit,
        valid: () -> Boolean
    ): Boolean {
        val running = snapshot.run as? CoreServiceManager.RunningVpn ?: return false
        return CoreServiceManager.switchVpnProfile(running, target, candidate, onRestored, valid)
    }

    override fun canCommit(snapshot: TierSnapshot, target: String, candidate: ProfileItem): Boolean {
        if (CoreServiceManager.runningVpn !== snapshot.run) return false
        if (MmkvManager.getSelectServer() != snapshot.active) return false
        if (eligible(snapshot.active) != snapshot.config) return false
        if (eligible(target) != candidate) return false
        val network = snapshot.network as? Network ?: return false
        if (connectivity.activeNetwork != network || !isUsable(connectivity.getNetworkCapabilities(network))) {
            return false
        }
        if (AutoTierSettings.load() != snapshot.settings) return false
        val selected = snapshot.settings.groupIds
        if (selected.isEmpty()) return false
        val targetGroup = candidate.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
        if (targetGroup !in selected) return false
        val sub = MmkvManager.decodeSubscription(targetGroup) ?: return false
        if (!AutoTierPolicy.isEligibleGroup(sub.prevProfile, sub.nextProfile)) return false
        return target in MmkvManager.decodeServerList(targetGroup)
    }

    override fun snapshot(): TierSnapshot? {
        if (CoreServiceManager.isCoreReloading) return null
        val settings = AutoTierSettings.load()
        val selected = settings.groupIds
        if (selected.isEmpty()) return null
        val profile = CoreServiceManager.runningVpn ?: return null
        if (MmkvManager.getSelectServer() != profile.guid || eligible(profile.guid) != profile.config) return null
        val network = connectivity.activeNetwork ?: return null
        if (!isUsable(connectivity.getNetworkCapabilities(network))) return null
        val currentIds = MmkvManager.decodeSubsList().toSet()
        val groups = selected.filter { it in currentIds }.mapNotNull { id ->
            val sub = MmkvManager.decodeSubscription(id) ?: return@mapNotNull null
            if (!AutoTierPolicy.isEligibleGroup(sub.prevProfile, sub.nextProfile)) return@mapNotNull null
            TierGroup(id, MmkvManager.decodeServerList(id))
        }
        if (groups.none { group -> group.profiles.any { it != profile.guid } }) return null
        return TierSnapshot(profile, profile.guid, profile.config, network, settings, groups, delayTestUrl())
            .takeIf { it.contains(profile.guid, profile.config) }
    }

    override fun eligible(guid: String): ProfileItem? =
        MmkvManager.decodeServerConfig(guid)?.takeIf(AutoTierPolicy::isEligibleProfile)

    override suspend fun measure(
        workers: CoroutineScope,
        snapshot: TierSnapshot,
        guid: String,
        download: Boolean
    ): TierSample {
        var timedOut = false
        val settings = snapshot.settings
        val active = guid == snapshot.active
        val url = if (download) {
            "https://speed.cloudflare.com/__down?bytes=${AutoTierPolicy.SAMPLE_BYTES}"
        } else {
            snapshot.checkUrl
        }
        currentCoroutineContext().ensureActive()
        val ms = if (download && active && localProxyAvailable()) {
            measureActiveDownload(workers, url, guid, settings.timeoutSeconds)
        } else {
            AutoTierNativeProbes.measure(workers, settings.timeoutSeconds * 1000L, { timedOut = true }) {
                val config = CoreConfigManager.getV2rayConfig4Speedtest(service, guid)
                currentCoroutineContext().ensureActive()
                if (!config.status) -1L else CoreNativeManager.measureOutboundDelay(config.content, url)
            }
        }
        currentCoroutineContext().ensureActive()
        LogUtil.i(AppConfig.TAG, "VPN auto tiers: profile=$guid active=$active download=$download elapsedMs=$ms")
        val outcome = when {
            timedOut || ms == -2L -> ProbeOutcome.TIMEOUT
            ms == -3L -> ProbeOutcome.TLS
            ms < 0L -> ProbeOutcome.ERROR
            download && !AutoTierPolicy.downloadPassed(ms, settings.minKibPerSecond) -> ProbeOutcome.SLOW
            else -> ProbeOutcome.OK
        }
        return TierSample(ms, outcome)
    }

    private suspend fun measureActiveDownload(workers: CoroutineScope, url: String, guid: String, timeout: Int): Long {
        val port = SettingsManager.getHttpPort()
        if (port !in 1..65535) return -1
        val client = HttpUtil.buildOkHttpClient(
            timeout * 1000, port, SettingsManager.getSocksUsername(), SettingsManager.getSocksPassword(), false
        )
        val request = okhttp3.Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        val call = client.newCall(request)
        call.timeout().timeout(timeout.toLong(), TimeUnit.SECONDS)
        val start = SystemClock.elapsedRealtime()
        val task = workers.async {
            call.execute().use { response ->
                if (response.code != 200 || !AutoTierPolicy.fullSample(response.body.byteStream())) return@async -1L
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
