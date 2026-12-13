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
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.extension.delay
import com.v2ray.ang.handler.AutoTierSettings
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.supervisorScope

internal class AutoTierMonitor(private val service: CoreVpnService, private val journal: TierJournal) {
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
            return@supervisorScope monitor(this)
        }
        try {
            combine(network, CoreServiceManager.handoverVersion) { net, ver -> net to ver }
                .collectLatest { (net, _) ->
                    journal.recovery()
                    journal.add(TierEvent(if (net.ready) TierEventKind.NETWORK else TierEventKind.OFFLINE))
                    monitor(this@supervisorScope)
                }
        } finally {
            try {
                connectivity.unregisterNetworkCallback(callback)
            } catch (e: RuntimeException) {
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: network unregistration failed", e)
            }
        }
    }

    private suspend fun monitor(workers: CoroutineScope) {
        var policy = AutoTierPolicy()
        var previous: Snapshot? = null
        var ranking = TierRanking()
        var pendingConfig: ProfileItem? = null
        var cooldownUntil = 0L
        while (currentCoroutineContext().isActive) {
            var activeGuid: String? = null
            try {
                val snapshot = readSnapshot()
                activeGuid = snapshot?.profile?.guid
                if (previous != snapshot) {
                    ranking = TierRanking()
                    journal.recovery()
                    policy = AutoTierPolicy(snapshot?.settings ?: AutoTierSettings()) {
                        if (it) journal.add(TierEvent(TierEventKind.SEARCH))
                        NotificationManager.setAutoTierSearching(it)
                    }
                    previous = snapshot
                }
                if (snapshot != null) {
                    val tested = ConcurrentHashMap<String, ProfileItem>()
                    val events = java.util.concurrent.ConcurrentLinkedQueue<TierEvent>()
                    val confirming = policy.confirming
                    var target = policy.evaluate(
                        snapshot.profile.guid, snapshot.groups, SystemClock.elapsedRealtime()
                    ) { guid, download ->
                        if (!stillCurrent(snapshot)) throw StaleProbe()
                        val item = eligible(guid) ?: return@evaluate false
                        if (!snapshot.contains(guid, item)) return@evaluate false
                        if (download && guid != snapshot.profile.guid && policy.nextRecovery > 0 &&
                            events.firstOrNull()?.outcome == ProbeOutcome.OK) {
                            val latency = measure(workers, snapshot, guid, false)
                            events.add(latency)
                            if (latency.elapsed !in 0L..1499L || eligible(guid) != item) return@evaluate false
                        }
                        val result = measure(workers, snapshot, guid, download)
                        events.add(result)
                        val passed = result.outcome == ProbeOutcome.OK
                        if (passed) tested[guid] = item
                        passed
                    }
                    if (!stillCurrent(snapshot)) throw StaleProbe()
                    val optimizing = target == null
                    val current = events.firstOrNull { it.guid == snapshot.profile.guid }
                    val now = SystemClock.elapsedRealtime()
                    if (current == null || (current.kind == TierEventKind.DOWNLOAD && current.outcome != ProbeOutcome.OK) || confirming || policy.confirming || target != null) {
                        ranking = TierRanking()
                    } else if (now >= cooldownUntil) {
                        val active = snapshot.profile.guid
                        val group = snapshot.groups.first { active in it.profiles }
                        val backups = snapshot.groups.dropWhile { it != group }.drop(1)
                        val pending = ranking.pending
                        if (pending != null && pendingConfig != eligible(pending)) ranking = TierRanking()
                        val checked = ConcurrentHashMap<String, ProfileItem>()
                        val delay = current.elapsed.takeIf { current.kind == TierEventKind.CHECK }
                        val limit = snapshot.settings.timeoutSeconds * 1000L
                        target = kotlinx.coroutines.withTimeoutOrNull(3 * limit + 1000L) {
                            ranking.choose(active, group.profiles, now, delay, backups) { id, download ->
                                if (!stillCurrent(snapshot)) throw StaleProbe()
                                val item = eligible(id) ?: return@choose -1L
                                if (!snapshot.contains(id, item)) return@choose -1L
                                if (id == pending && item != pendingConfig) return@choose -1L
                                if (download && checked[id] != item) return@choose -1L
                                val result = measure(workers, snapshot, id, download)
                                events.add(result)
                                if (result.outcome != ProbeOutcome.OK || eligible(id) != item) return@choose -1L
                                if (download) tested[id] = item else checked[id] = item
                                result.elapsed
                            }
                        }
                        pendingConfig = ranking.pending?.let { checked[it] }
                        if (!stillCurrent(snapshot)) throw StaleProbe()
                    }
                    events.forEach(journal::add)
                    journal.recovery(policy.nextRecovery, policy.confirming)
                    if (policy.confirming && !confirming) journal.add(TierEvent(TierEventKind.RECOVERY))
                    if (target != null) {
                        val job = currentCoroutineContext()
                        val candidate = checkNotNull(tested[target])
                        val started = SystemClock.elapsedRealtime()
                        var restored = false
                        val switched = CoreServiceManager.switchVpnProfile(snapshot.profile, target, candidate, { restored = true }) {
                            job.isActive && canCommitSwitch(snapshot, target, candidate)
                        }
                        if (switched || restored || stillCurrent(snapshot)) {
                            val kind = when {
                                !switched -> TierEventKind.SWITCH_FAILED
                                optimizing -> TierEventKind.FASTER
                                else -> TierEventKind.SWITCH
                            }
                            journal.add(snapshot.event(target, kind,
                                SystemClock.elapsedRealtime() - started, if (switched) ProbeOutcome.OK else ProbeOutcome.ERROR))
                            if (restored) journal.add(snapshot.event(snapshot.profile.guid, TierEventKind.ROLLBACK, -1, ProbeOutcome.OK))
                        }
                        job.ensureActive()
                        if (switched) {
                            cooldownUntil = SystemClock.elapsedRealtime() + 120_000L
                            ranking = TierRanking()
                            journal.recovery()
                            previous = null
                            policy = AutoTierPolicy(snapshot.settings) {
                                if (it) journal.add(TierEvent(TierEventKind.SEARCH))
                                NotificationManager.setAutoTierSearching(it)
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: StaleProbe) {
                journal.recovery()
                previous = null
                continue
            } catch (e: Exception) {
                journal.recovery()
                LogUtil.w(AppConfig.TAG, "VPN auto tiers: evaluation failed profile=$activeGuid type=${e.javaClass.simpleName}")
                previous = null
            }
            delay(if (ranking.needsConfirmation) minOf(policy.interval, 10_000L) else policy.interval)
        }
    }

    private class StaleProbe : Exception()

    private data class Snapshot(
        val profile: CoreServiceManager.RunningVpn,
        val network: Network,
        val settings: AutoTierSettings,
        val groups: List<TierGroup>
    ) {
        fun contains(guid: String, item: ProfileItem): Boolean {
            val group = item.subscriptionId.ifBlank { AppConfig.DEFAULT_SUBSCRIPTION_ID }
            return groups.any { it.id == group && guid in it.profiles }
        }
    }

    private suspend fun stillCurrent(expected: Snapshot): Boolean {
        currentCoroutineContext().ensureActive()
        return readSnapshot() == expected
    }

    private fun canCommitSwitch(snapshot: Snapshot, target: String, candidate: ProfileItem): Boolean {
        if (CoreServiceManager.runningVpn !== snapshot.profile) return false
        if (MmkvManager.getSelectServer() != snapshot.profile.guid) return false
        if (eligible(snapshot.profile.guid) != snapshot.profile.config) return false
        if (eligible(target) != candidate) return false
        if (connectivity.activeNetwork != snapshot.network || !isUsable(connectivity.getNetworkCapabilities(snapshot.network))) {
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

    private fun readSnapshot(): Snapshot? {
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
        return Snapshot(profile, network, settings, groups).takeIf { it.contains(profile.guid, profile.config) }
    }

    private fun eligible(guid: String): ProfileItem? =
        MmkvManager.decodeServerConfig(guid)?.takeIf(AutoTierPolicy::isEligibleProfile)

    private fun Snapshot.event(guid: String, kind: TierEventKind, ms: Long, outcome: ProbeOutcome): TierEvent {
        val rank = groups.indexOfFirst { guid in it.profiles }
        return TierEvent(kind, guid = guid, groupId = groups.getOrNull(rank)?.id.orEmpty(),
            rank = rank + 1, elapsed = ms, outcome = outcome)
    }

    private suspend fun measure(
        workers: CoroutineScope,
        snapshot: Snapshot,
        guid: String,
        download: Boolean
    ): TierEvent {
        var timedOut = false
        val settings = snapshot.settings
        val active = guid == snapshot.profile.guid
        val url = if (download) {
            "https://speed.cloudflare.com/__down?bytes=${AutoTierPolicy.SAMPLE_BYTES}"
        } else {
            SettingsManager.getDelayTestUrl()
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
        return snapshot.event(guid, if (download) TierEventKind.DOWNLOAD else TierEventKind.CHECK, ms, outcome)
    }

    private fun localProxyAvailable() = SettingsManager.isUsingHevTun() ||
        MmkvManager.decodeSettingsBool(AppConfig.PREF_ENABLE_LOCAL_PROXY, true)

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
