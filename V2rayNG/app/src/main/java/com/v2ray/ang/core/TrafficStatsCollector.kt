package com.v2ray.ang.core

import android.app.Service
import android.os.PowerManager
import android.os.SystemClock
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.extension.delay
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

internal enum class TrafficBucket { PROXY, DIRECT, IGNORED }

/**
 * Pure deterministic state machine for split Proxy/Direct rates and cumulative session totals.
 *
 * Kept free of Android framework calls so every lifecycle edge case (session carry across switches,
 * pause/resume flush without rate spikes, zero/negative intervals, tag classification) is JVM-tested.
 */
internal class TrafficStatsTracker(
    private val uiLeaseMs: Long = UI_LEASE_MS,
    private val uiIntervalMs: Long = UI_POLL_INTERVAL_MS,
    private val notificationIntervalMs: Long = NOTIFICATION_POLL_INTERVAL_MS,
) {
    private var active: Boolean = false
    private var sessionId: Long = 0L
    private var lastSampleElapsedMs: Long = 0L
    private var uiWatchUntilElapsedMs: Long = 0L
    private var needsFlushFlag: Boolean = false

    private var proxyDownBps: Long = 0L
    private var proxyUpBps: Long = 0L
    private var directDownBps: Long = 0L
    private var directUpBps: Long = 0L

    private var sessionProxyDownBytes: Long = 0L
    private var sessionProxyUpBytes: Long = 0L
    private var sessionDirectDownBytes: Long = 0L
    private var sessionDirectUpBytes: Long = 0L
    private var sampledAtElapsedMs: Long = 0L
    private var hasSample: Boolean = false

    @get:Synchronized
    val needsFlush: Boolean
        get() = needsFlushFlag

    /**
     * Marks a core instance running for [sessionStartedAt].
     * A new [sessionStartedAt] starts fresh cumulative totals; an unchanged timestamp
     * (auto-switch, manual seamless switch, handover, or carried restart) keeps them.
     */
    @Synchronized
    fun onSessionStarted(sessionStartedAt: Long, nowElapsedMs: Long, pollingWillRun: Boolean) {
        if (sessionStartedAt <= 0L) {
            reset()
            return
        }
        val isNewSession = sessionStartedAt != sessionId
        active = true
        if (isNewSession) {
            sessionId = sessionStartedAt
            sessionProxyDownBytes = 0L
            sessionProxyUpBytes = 0L
            sessionDirectDownBytes = 0L
            sessionDirectUpBytes = 0L
            sampledAtElapsedMs = 0L
        }
        proxyDownBps = 0L
        proxyUpBps = 0L
        directDownBps = 0L
        directUpBps = 0L
        hasSample = false
        lastSampleElapsedMs = nowElapsedMs
        // If no loop runs yet, Xray counters will accumulate unpolled and must be flushed before computing a rate.
        needsFlushFlag = !pollingWillRun
    }

    /** Marks that polling stopped while the core remains up (screen off or idle background). */
    @Synchronized
    fun onPausePolling() {
        proxyDownBps = 0L
        proxyUpBps = 0L
        directDownBps = 0L
        directUpBps = 0L
        hasSample = false
        needsFlushFlag = true
    }

    /** Stops active sampling while preserving session totals in case a restart carries [sessionId]. */
    @Synchronized
    fun onSessionStopped() {
        active = false
        proxyDownBps = 0L
        proxyUpBps = 0L
        directDownBps = 0L
        directUpBps = 0L
        lastSampleElapsedMs = 0L
        uiWatchUntilElapsedMs = 0L
        hasSample = false
        needsFlushFlag = false
    }

    /** Drops all session totals and rates on explicit stop or start failure. */
    @Synchronized
    fun reset() {
        active = false
        sessionId = 0L
        lastSampleElapsedMs = 0L
        uiWatchUntilElapsedMs = 0L
        needsFlushFlag = false
        proxyDownBps = 0L
        proxyUpBps = 0L
        directDownBps = 0L
        directUpBps = 0L
        sessionProxyDownBytes = 0L
        sessionProxyUpBytes = 0L
        sessionDirectDownBytes = 0L
        sessionDirectUpBytes = 0L
        sampledAtElapsedMs = 0L
        hasSample = false
    }

    @Synchronized
    fun extendUiWatch(nowElapsedMs: Long) {
        uiWatchUntilElapsedMs = maxOf(uiWatchUntilElapsedMs, nowElapsedMs + uiLeaseMs)
    }

    @Synchronized
    fun isUiWatching(nowElapsedMs: Long): Boolean = active && nowElapsedMs < uiWatchUntilElapsedMs

    @Synchronized
    fun shouldPoll(
        nowElapsedMs: Long,
        screenInteractive: Boolean,
        notificationSpeedEnabled: Boolean,
    ): Boolean {
        if (!active || !screenInteractive) return false
        return notificationSpeedEnabled || nowElapsedMs < uiWatchUntilElapsedMs
    }

    @Synchronized
    fun pollIntervalMs(nowElapsedMs: Long): Long =
        if (nowElapsedMs < uiWatchUntilElapsedMs) uiIntervalMs else notificationIntervalMs

    /**
     * Folds accumulated deltas into session byte totals without computing an instantaneous rate.
     * Used before tearing down the core on switch/handover and on the first read after a polling pause.
     */
    @Synchronized
    fun flush(stats: List<OutboundTrafficStat>, nowElapsedMs: Long): TrafficStatsSnapshot {
        if (!active && sessionId <= 0L) return TrafficStatsSnapshot()
        addDeltas(stats)
        proxyDownBps = 0L
        proxyUpBps = 0L
        directDownBps = 0L
        directUpBps = 0L
        lastSampleElapsedMs = maxOf(lastSampleElapsedMs, nowElapsedMs)
        sampledAtElapsedMs = nowElapsedMs
        needsFlushFlag = false
        return if (active) currentSnapshotLocked() else TrafficStatsSnapshot()
    }

    /**
     * Processes one counter reset batch from Xray and computes split Proxy/Direct rates.
     */
    @Synchronized
    fun sample(stats: List<OutboundTrafficStat>, nowElapsedMs: Long): TrafficStatsSnapshot {
        if (!active) return TrafficStatsSnapshot()
        if (needsFlushFlag) {
            return flush(stats, nowElapsedMs)
        }
        val deltas = addDeltas(stats)
        val elapsedMs = if (lastSampleElapsedMs > 0L) nowElapsedMs - lastSampleElapsedMs else 0L
        if (elapsedMs > 0L) {
            proxyDownBps = ratePerSecond(deltas.proxyDown, elapsedMs)
            proxyUpBps = ratePerSecond(deltas.proxyUp, elapsedMs)
            directDownBps = ratePerSecond(deltas.directDown, elapsedMs)
            directUpBps = ratePerSecond(deltas.directUp, elapsedMs)
        } else {
            proxyDownBps = 0L
            proxyUpBps = 0L
            directDownBps = 0L
            directUpBps = 0L
        }
        lastSampleElapsedMs = maxOf(lastSampleElapsedMs, nowElapsedMs)
        sampledAtElapsedMs = nowElapsedMs
        hasSample = true
        return currentSnapshotLocked()
    }

    @Synchronized
    fun snapshot(): TrafficStatsSnapshot = if (active) currentSnapshotLocked() else TrafficStatsSnapshot()

    private fun currentSnapshotLocked(): TrafficStatsSnapshot = TrafficStatsSnapshot(
        sessionId = sessionId,
        proxyDownBps = proxyDownBps,
        proxyUpBps = proxyUpBps,
        directDownBps = directDownBps,
        directUpBps = directUpBps,
        sessionProxyDownBytes = sessionProxyDownBytes,
        sessionProxyUpBytes = sessionProxyUpBytes,
        sessionDirectDownBytes = sessionDirectDownBytes,
        sessionDirectUpBytes = sessionDirectUpBytes,
        sampledAtElapsedMs = sampledAtElapsedMs,
        hasSample = hasSample,
    )

    private data class Deltas(
        val proxyDown: Long,
        val proxyUp: Long,
        val directDown: Long,
        val directUp: Long,
    )

    private fun addDeltas(stats: List<OutboundTrafficStat>): Deltas {
        var proxyDown = 0L
        var proxyUp = 0L
        var directDown = 0L
        var directUp = 0L
        for (stat in stats) {
            val value = stat.value
            if (value <= 0L) continue
            when (classifyTag(stat.tag)) {
                TrafficBucket.PROXY -> when (stat.direction) {
                    AppConfig.DOWNLINK -> proxyDown += value
                    AppConfig.UPLINK -> proxyUp += value
                }
                TrafficBucket.DIRECT -> when (stat.direction) {
                    AppConfig.DOWNLINK -> directDown += value
                    AppConfig.UPLINK -> directUp += value
                }
                TrafficBucket.IGNORED -> Unit
            }
        }
        sessionProxyDownBytes += proxyDown
        sessionProxyUpBytes += proxyUp
        sessionDirectDownBytes += directDown
        sessionDirectUpBytes += directUp
        return Deltas(proxyDown, proxyUp, directDown, directUp)
    }

    companion object {
        internal const val UI_LEASE_MS = 5_000L
        internal const val UI_POLL_INTERVAL_MS = 1_500L
        internal const val NOTIFICATION_POLL_INTERVAL_MS = 3_000L

        private val IGNORED_TAGS = setOf(
            AppConfig.TAG_BLOCKED,
            "dns-out",
            "api",
        )

        internal fun classifyTag(tag: String): TrafficBucket = when {
            tag == AppConfig.TAG_DIRECT -> TrafficBucket.DIRECT
            tag in IGNORED_TAGS || tag.isBlank() -> TrafficBucket.IGNORED
            else -> TrafficBucket.PROXY
        }

        internal fun ratePerSecond(deltaBytes: Long, elapsedMs: Long): Long {
            if (deltaBytes <= 0L || elapsedMs <= 0L) return 0L
            return ((deltaBytes.toDouble() * 1000.0) / elapsedMs.toDouble()).toLong()
        }
    }
}

/**
 * Sole owner of native outbound traffic stats polling inside the `:daemon` process.
 *
 * `CoreController.queryAllOutboundTrafficStats()` resets Xray's counters on every call, so both
 * the Android notification and the UI Traffic/Capsule views consume snapshots from this collector.
 */
internal object TrafficStatsCollector {
    internal interface Hooks {
        /** Fast JVM-only check safe for main-thread BroadcastReceiver entry points (no JNI mutex). */
        fun isSessionActive(): Boolean

        /** Native core liveness check, invoked only on IO worker threads inside [runLoop]. */
        fun isCoreLive(): Boolean

        fun queryStatsOrNull(): List<OutboundTrafficStat>?
        fun isNotificationSpeedEnabled(): Boolean
        fun isScreenInteractive(service: Service): Boolean
        fun elapsedRealtime(): Long
        fun onCoreRunning()
        fun setNotificationSpeedAllowed(allowed: Boolean): Long
        fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long)
        fun scopeFor(service: Service, fallback: () -> CoroutineScope): CoroutineScope =
            (service as? CoreVpnService)?.vpnScope ?: fallback()
        suspend fun sleep(millis: Long) = delay(millis)
    }

    internal val defaultHooks: Hooks = object : Hooks {
        override fun isSessionActive(): Boolean = CoreServiceManager.isSessionActive()
        override fun isCoreLive(): Boolean = CoreServiceManager.isSessionLive()
        override fun queryStatsOrNull(): List<OutboundTrafficStat>? = CoreServiceManager.queryAllOutboundTrafficStatsOrNull()
        override fun isNotificationSpeedEnabled(): Boolean =
            MmkvManager.decodeSettingsBool(AppConfig.PREF_SPEED_ENABLED) == true
        override fun isScreenInteractive(service: Service): Boolean =
            service.getSystemService(PowerManager::class.java)?.isInteractive != false
        override fun elapsedRealtime(): Long = SystemClock.elapsedRealtime()
        override fun onCoreRunning() = NotificationManager.onCoreRunning()
        override fun setNotificationSpeedAllowed(allowed: Boolean): Long = NotificationManager.setSpeedAllowed(allowed)
        override fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long) =
            NotificationManager.onTrafficSnapshot(snapshot, generation)
    }

    @Volatile
    internal var hooks: Hooks = defaultHooks

    private val tracker = TrafficStatsTracker()
    private var pollJob: Job? = null
    private var nonVpnScope: CoroutineScope? = null
    private var lastNotificationPublishMs: Long = 0L
    private var screenInteractiveCached: Boolean = true
    private var notificationSpeedCached: Boolean = false
    private var activeSpeedGeneration: Long = 0L

    private fun scopeForLocked(service: Service, currentHooks: Hooks): CoroutineScope =
        currentHooks.scopeFor(service) {
            nonVpnScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO).also { nonVpnScope = it }
        }

    fun onCoreStarted(service: Service, sessionStartedAt: Long, nowElapsedMs: Long = hooks.elapsedRealtime()) {
        val currentHooks = hooks
        val screenOn = currentHooks.isScreenInteractive(service)
        val notifSpeed = currentHooks.isNotificationSpeedEnabled()
        val speedGen = currentHooks.setNotificationSpeedAllowed(screenOn && notifSpeed)
        val started = synchronized(this) {
            if (!currentHooks.isSessionActive()) return@synchronized false
            screenInteractiveCached = screenOn
            notificationSpeedCached = notifSpeed
            activeSpeedGeneration = speedGen
            val willPoll = screenOn && (notifSpeed || tracker.isUiWatching(nowElapsedMs))
            tracker.onSessionStarted(sessionStartedAt, nowElapsedMs, pollingWillRun = willPoll)
            lastNotificationPublishMs = 0L
            // Always restart polling cleanly so post-switch samples span a full interval.
            pollJob?.cancel()
            pollJob = null
            reconcileLoopLocked(service, nowElapsedMs, currentHooks)
            true
        }
        if (started) {
            currentHooks.onCoreRunning()
        }
    }

    /**
     * Cancels polling and drains remaining counters right before `coreController.stopLoop()`
     * during an in-place switch or handover, preserving [active] and the UI watch lease.
     */
    @Synchronized
    fun pauseForReload(stats: List<OutboundTrafficStat>, nowElapsedMs: Long = hooks.elapsedRealtime()) {
        pollJob?.cancel()
        pollJob = null
        lastNotificationPublishMs = 0L
        if (stats.isNotEmpty()) {
            tracker.flush(stats, nowElapsedMs)
        }
    }

    /** Drains remaining counters into carried session totals during a full service restart. */
    @Synchronized
    fun flushBeforeCarriedRestart(stats: List<OutboundTrafficStat>, nowElapsedMs: Long = hooks.elapsedRealtime()) {
        if (stats.isNotEmpty()) {
            tracker.flush(stats, nowElapsedMs)
        }
    }

    fun onCoreStopped() {
        val currentHooks = hooks
        currentHooks.setNotificationSpeedAllowed(false)
        synchronized(this) {
            pollJob?.cancel()
            pollJob = null
            nonVpnScope?.cancel()
            nonVpnScope = null
            lastNotificationPublishMs = 0L
            tracker.onSessionStopped()
        }
    }

    fun onExplicitStop() {
        val currentHooks = hooks
        currentHooks.setNotificationSpeedAllowed(false)
        synchronized(this) {
            pollJob?.cancel()
            pollJob = null
            nonVpnScope?.cancel()
            nonVpnScope = null
            lastNotificationPublishMs = 0L
            tracker.reset()
        }
    }

    fun onStartFailed() {
        val currentHooks = hooks
        currentHooks.setNotificationSpeedAllowed(false)
        synchronized(this) {
            pollJob?.cancel()
            pollJob = null
            nonVpnScope?.cancel()
            nonVpnScope = null
            lastNotificationPublishMs = 0L
            tracker.reset()
        }
    }

    fun onScreenOff() {
        val currentHooks = hooks
        currentHooks.setNotificationSpeedAllowed(false)
        synchronized(this) {
            screenInteractiveCached = false
            pollJob?.cancel()
            pollJob = null
            lastNotificationPublishMs = 0L
            tracker.onPausePolling()
        }
    }

    fun onScreenOn(service: Service, nowElapsedMs: Long = hooks.elapsedRealtime()) {
        val currentHooks = hooks
        val notifSpeed = currentHooks.isNotificationSpeedEnabled()
        val speedGen = currentHooks.setNotificationSpeedAllowed(notifSpeed)
        synchronized(this) {
            screenInteractiveCached = true
            notificationSpeedCached = notifSpeed
            activeSpeedGeneration = speedGen
            lastNotificationPublishMs = 0L
            reconcileLoopLocked(service, nowElapsedMs, currentHooks)
        }
        currentHooks.onCoreRunning()
    }

    fun onNotificationSpeedSettingChanged(
        service: Service,
        enabled: Boolean,
        nowElapsedMs: Long = hooks.elapsedRealtime(),
    ) {
        val currentHooks = hooks
        val screenOn = currentHooks.isScreenInteractive(service)
        val speedGen = currentHooks.setNotificationSpeedAllowed(screenOn && enabled)
        synchronized(this) {
            screenInteractiveCached = screenOn
            notificationSpeedCached = enabled
            activeSpeedGeneration = speedGen
            lastNotificationPublishMs = 0L
            reconcileLoopLocked(service, nowElapsedMs, currentHooks)
        }
    }

    /**
     * Called from the daemon BroadcastReceiver when the UI requests a snapshot.
     * Uses only JVM memory checks and never acquires native core locks on the main thread.
     */
    @Synchronized
    fun onUiSnapshotRequested(service: Service, nowElapsedMs: Long = hooks.elapsedRealtime()): TrafficStatsSnapshot {
        val currentHooks = hooks
        screenInteractiveCached = currentHooks.isScreenInteractive(service)
        tracker.extendUiWatch(nowElapsedMs)
        reconcileLoopLocked(service, nowElapsedMs, currentHooks)
        return tracker.snapshot()
    }

    @Synchronized
    fun snapshot(): TrafficStatsSnapshot = tracker.snapshot()

    private fun reconcileLoopLocked(
        service: Service,
        nowElapsedMs: Long,
        currentHooks: Hooks,
    ) {
        val needLoop = currentHooks.isSessionActive() &&
            tracker.shouldPoll(nowElapsedMs, screenInteractiveCached, notificationSpeedCached)
        if (!needLoop) {
            if (pollJob != null) {
                pollJob?.cancel()
                pollJob = null
                tracker.onPausePolling()
            }
            return
        }
        if (pollJob?.isActive == true) return
        pollJob = scopeForLocked(service, currentHooks).launch {
            runLoop(service, coroutineContext[Job] ?: return@launch, currentHooks)
        }
    }

    private suspend fun runLoop(service: Service, job: Job, currentHooks: Hooks) {
        try {
            if (tracker.needsFlush) {
                val flushed = queryStatsSafely(currentHooks)
                if (flushed != null) {
                    val flushNow = currentHooks.elapsedRealtime()
                    synchronized(this) {
                        if (pollJob !== job) return
                        tracker.flush(flushed, flushNow)
                    }
                }
            }
            while (job.isActive) {
                val intervalMs = synchronized(this) {
                    if (pollJob !== job) return
                    val nowBefore = currentHooks.elapsedRealtime()
                    val sessionActive = currentHooks.isSessionActive()
                    if (!sessionActive || !tracker.shouldPoll(nowBefore, screenInteractiveCached, notificationSpeedCached)) {
                        pollJob = null
                        if (!sessionActive) {
                            tracker.onSessionStopped()
                        } else {
                            tracker.onPausePolling()
                        }
                        return
                    }
                    tracker.pollIntervalMs(nowBefore)
                }

                currentHooks.sleep(intervalMs)
                if (!job.isActive) return

                // Native liveness check runs on IO worker, never on the BroadcastReceiver main thread.
                if (!currentHooks.isCoreLive()) {
                    synchronized(this) {
                        if (pollJob !== job) return
                        if (!currentHooks.isSessionActive()) {
                            pollJob = null
                            tracker.onSessionStopped()
                            return
                        }
                    }
                    continue
                }

                val raw = queryStatsSafely(currentHooks) ?: continue
                val sampleNow = currentHooks.elapsedRealtime()
                val notifPayload = synchronized(this) {
                    if (pollJob !== job) return
                    val snapshot = tracker.sample(raw, sampleNow)
                    if (!notificationSpeedCached || !screenInteractiveCached || !snapshot.hasSample) {
                        null
                    } else {
                        val elapsedSinceNotif = sampleNow - lastNotificationPublishMs
                        if (lastNotificationPublishMs == 0L || elapsedSinceNotif >= TrafficStatsTracker.NOTIFICATION_POLL_INTERVAL_MS) {
                            lastNotificationPublishMs = sampleNow
                            snapshot to activeSpeedGeneration
                        } else {
                            null
                        }
                    }
                }
                if (notifPayload != null) {
                    currentHooks.onTrafficSnapshot(notifPayload.first, notifPayload.second)
                }
            }
        } catch (e: CancellationException) {
            throw e
        }
    }

    private fun queryStatsSafely(currentHooks: Hooks): List<OutboundTrafficStat>? = try {
        currentHooks.queryStatsOrNull()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        LogUtil.w(AppConfig.TAG, "TrafficStatsCollector: failed to query outbound counters", e)
        null
    }
}
