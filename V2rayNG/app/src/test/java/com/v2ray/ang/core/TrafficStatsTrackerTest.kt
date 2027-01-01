package com.v2ray.ang.core

import android.app.Service
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.handler.MmkvTestStorage
import com.v2ray.ang.util.LogUtil
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

class TrafficStatsTrackerTest {

    @Test
    fun `outbound tags map cleanly to proxy direct or ignored`() {
        assertEquals(TrafficBucket.DIRECT, TrafficStatsTracker.classifyTag(AppConfig.TAG_DIRECT))
        assertEquals(TrafficBucket.IGNORED, TrafficStatsTracker.classifyTag(AppConfig.TAG_BLOCKED))
        assertEquals(TrafficBucket.IGNORED, TrafficStatsTracker.classifyTag("dns-out"))
        assertEquals(TrafficBucket.IGNORED, TrafficStatsTracker.classifyTag("api"))
        assertEquals(TrafficBucket.IGNORED, TrafficStatsTracker.classifyTag(""))
        assertEquals(TrafficBucket.IGNORED, TrafficStatsTracker.classifyTag("   "))

        assertEquals(TrafficBucket.PROXY, TrafficStatsTracker.classifyTag(AppConfig.TAG_PROXY))
        assertEquals(TrafficBucket.PROXY, TrafficStatsTracker.classifyTag("proxy-proxy-0-Frankfurt"))
        assertEquals(TrafficBucket.PROXY, TrafficStatsTracker.classifyTag("custom-exit"))
    }

    @Test
    fun `sample separates proxy and direct rates and accumulates session totals`() {
        val tracker = TrafficStatsTracker()
        tracker.onSessionStarted(sessionStartedAt = 10_000L, nowElapsedMs = 10_000L, pollingWillRun = true)

        val first = tracker.sample(
            stats = listOf(
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 200_000L),
                OutboundTrafficStat("proxy-alt", AppConfig.DOWNLINK, 100_000L),
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.UPLINK, 60_000L),
                OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.DOWNLINK, 40_000L),
                OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.UPLINK, 10_000L),
                OutboundTrafficStat(AppConfig.TAG_BLOCKED, AppConfig.DOWNLINK, 999_999L),
                OutboundTrafficStat("dns-out", AppConfig.UPLINK, 8_000L),
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, -500L),
            ),
            nowElapsedMs = 12_000L,
        )

        assertTrue(first.hasSample)
        assertFalse(first.isIdle)
        assertEquals(10_000L, first.sessionId)
        assertEquals(150_000L, first.proxyDownBps)
        assertEquals(30_000L, first.proxyUpBps)
        assertEquals(20_000L, first.directDownBps)
        assertEquals(5_000L, first.directUpBps)
        assertEquals(300_000L, first.sessionProxyDownBytes)
        assertEquals(60_000L, first.sessionProxyUpBytes)
        assertEquals(40_000L, first.sessionDirectDownBytes)
        assertEquals(10_000L, first.sessionDirectUpBytes)
        assertEquals(360_000L, first.sessionProxyTotalBytes)
        assertEquals(50_000L, first.sessionDirectTotalBytes)

        val second = tracker.sample(
            stats = listOf(
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 150_000L),
                OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.DOWNLINK, 0L),
            ),
            nowElapsedMs = 15_000L,
        )

        assertEquals(50_000L, second.proxyDownBps)
        assertEquals(0L, second.proxyUpBps)
        assertEquals(0L, second.directDownBps)
        assertEquals(450_000L, second.sessionProxyDownBytes)
        assertEquals(60_000L, second.sessionProxyUpBytes)
        assertEquals(40_000L, second.sessionDirectDownBytes)
        assertEquals(10_000L, second.sessionDirectUpBytes)
    }

    @Test
    fun `zero or negative elapsed interval yields zero speed without losing session bytes`() {
        val tracker = TrafficStatsTracker()
        tracker.onSessionStarted(sessionStartedAt = 5_000L, nowElapsedMs = 5_000L, pollingWillRun = true)

        val zeroInterval = tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 12_345L)),
            nowElapsedMs = 5_000L,
        )
        assertEquals(0L, zeroInterval.proxyDownBps)
        assertEquals(12_345L, zeroInterval.sessionProxyDownBytes)
        assertTrue(zeroInterval.hasSample)
        assertTrue(zeroInterval.isIdle)

        val negativeInterval = tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.UPLINK, 5_000L)),
            nowElapsedMs = 4_000L,
        )
        assertEquals(0L, negativeInterval.directUpBps)
        assertEquals(5_000L, negativeInterval.sessionDirectUpBytes)
    }

    @Test
    fun `server switches preserve session totals while a new VPN start resets them`() {
        val tracker = TrafficStatsTracker()
        tracker.onSessionStarted(sessionStartedAt = 1_000L, nowElapsedMs = 1_000L, pollingWillRun = true)
        tracker.sample(
            stats = listOf(
                OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 100_000L),
                OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.DOWNLINK, 25_000L),
            ),
            nowElapsedMs = 2_000L,
        )

        // Pre-reload flush drains final bytes from the old core before stopping it.
        val flushed = tracker.flush(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 20_000L)),
            nowElapsedMs = 2_500L,
        )
        assertEquals(120_000L, flushed.sessionProxyDownBytes)
        assertEquals(0L, flushed.proxyDownBps)

        // Same sessionStartedAt: seamless manual switch or auto-failover keeps cumulative totals.
        tracker.onSessionStarted(sessionStartedAt = 1_000L, nowElapsedMs = 3_000L, pollingWillRun = true)
        val afterSwitch = tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 30_000L)),
            nowElapsedMs = 4_000L,
        )
        assertEquals(30_000L, afterSwitch.proxyDownBps)
        assertEquals(150_000L, afterSwitch.sessionProxyDownBytes)
        assertEquals(25_000L, afterSwitch.sessionDirectDownBytes)

        // New sessionStartedAt: fresh VPN start resets cumulative totals.
        tracker.onSessionStarted(sessionStartedAt = 9_000L, nowElapsedMs = 9_000L, pollingWillRun = true)
        val fresh = tracker.snapshot()
        assertEquals(9_000L, fresh.sessionId)
        assertEquals(0L, fresh.sessionProxyDownBytes)
        assertEquals(0L, fresh.sessionDirectDownBytes)
        assertFalse(fresh.hasSample)
    }

    @Test
    fun `resuming after pause flushes background traffic without fabricating a speed spike`() {
        val tracker = TrafficStatsTracker()
        tracker.onSessionStarted(sessionStartedAt = 1_000L, nowElapsedMs = 1_000L, pollingWillRun = false)
        assertTrue(tracker.needsFlush)

        // Background download accumulated 50 MB while polling was asleep.
        val wakeFlush = tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 50_000_000L)),
            nowElapsedMs = 60_000L,
        )
        assertFalse(tracker.needsFlush)
        assertEquals(0L, wakeFlush.proxyDownBps)
        assertEquals(50_000_000L, wakeFlush.sessionProxyDownBytes)

        // Next regular tick computes real instantaneous speed cleanly.
        val live = tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 150_000L)),
            nowElapsedMs = 61_500L,
        )
        assertEquals(100_000L, live.proxyDownBps)
        assertEquals(50_150_000L, live.sessionProxyDownBytes)

        // Screen off pauses polling, clears hasSample so fallback flush never emits synthetic 0 B/s.
        tracker.onPausePolling()
        assertTrue(tracker.needsFlush)
        assertFalse(tracker.snapshot().hasSample)
        assertEquals(0L, tracker.snapshot().proxyDownBps)
        assertEquals(50_150_000L, tracker.snapshot().sessionProxyDownBytes)

        // Fallback flush inside sample() preserves hasSample = false until a real interval elapses.
        val fallbackFlush = tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 5_000L)),
            nowElapsedMs = 70_000L,
        )
        assertFalse(fallbackFlush.hasSample)
        assertEquals(50_155_000L, fallbackFlush.sessionProxyDownBytes)
    }

    @Test
    fun `stop hides snapshot while explicit reset drops carried totals`() {
        val tracker = TrafficStatsTracker()
        tracker.onSessionStarted(sessionStartedAt = 2_000L, nowElapsedMs = 2_000L, pollingWillRun = true)
        tracker.sample(
            stats = listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 40_000L)),
            nowElapsedMs = 3_000L,
        )

        tracker.onSessionStopped()
        assertEquals(TrafficStatsSnapshot(), tracker.snapshot())

        // Carried restart with the same sessionStartedAt restores totals.
        tracker.onSessionStarted(sessionStartedAt = 2_000L, nowElapsedMs = 3_500L, pollingWillRun = true)
        assertEquals(40_000L, tracker.snapshot().sessionProxyDownBytes)

        // Explicit reset wipes everything even if the same timestamp is passed again.
        tracker.reset()
        assertEquals(TrafficStatsSnapshot(), tracker.snapshot())
        tracker.onSessionStarted(sessionStartedAt = 2_000L, nowElapsedMs = 4_000L, pollingWillRun = true)
        assertEquals(0L, tracker.snapshot().sessionProxyDownBytes)
    }

    @Test
    fun `polling policy respects screen state notification setting and UI lease`() {
        val tracker = TrafficStatsTracker(uiLeaseMs = 5_000L, uiIntervalMs = 1_500L, notificationIntervalMs = 3_000L)
        assertFalse(tracker.shouldPoll(nowElapsedMs = 1_000L, screenInteractive = true, notificationSpeedEnabled = true))

        tracker.onSessionStarted(sessionStartedAt = 1_000L, nowElapsedMs = 1_000L, pollingWillRun = false)
        assertFalse(tracker.shouldPoll(nowElapsedMs = 1_000L, screenInteractive = false, notificationSpeedEnabled = true))
        assertFalse(tracker.shouldPoll(nowElapsedMs = 1_000L, screenInteractive = true, notificationSpeedEnabled = false))
        assertTrue(tracker.shouldPoll(nowElapsedMs = 1_000L, screenInteractive = true, notificationSpeedEnabled = true))
        assertEquals(3_000L, tracker.pollIntervalMs(1_000L))

        tracker.extendUiWatch(nowElapsedMs = 2_000L)
        assertTrue(tracker.shouldPoll(nowElapsedMs = 2_500L, screenInteractive = true, notificationSpeedEnabled = false))
        assertFalse(tracker.shouldPoll(nowElapsedMs = 2_500L, screenInteractive = false, notificationSpeedEnabled = false))
        assertEquals(1_500L, tracker.pollIntervalMs(2_500L))

        // Once the 5s UI lease expires, polling stops if notification speed is off, or slows to 3s if on.
        assertFalse(tracker.shouldPoll(nowElapsedMs = 7_000L, screenInteractive = true, notificationSpeedEnabled = false))
        assertTrue(tracker.shouldPoll(nowElapsedMs = 7_000L, screenInteractive = true, notificationSpeedEnabled = true))
        assertEquals(3_000L, tracker.pollIntervalMs(7_000L))
    }

    @Test
    fun `rate calculation handles large byte bursts without long overflow`() {
        val tenGigabytes = 10L * 1024L * 1024L * 1024L
        assertEquals(tenGigabytes, TrafficStatsTracker.ratePerSecond(tenGigabytes, 1_000L))
        assertEquals(0L, TrafficStatsTracker.ratePerSecond(tenGigabytes, 0L))
        assertEquals(0L, TrafficStatsTracker.ratePerSecond(0L, 1_000L))
    }

    @Test
    fun `collector survives initial flush exception and publishes subsequent valid snapshot`() {
        val service = mock<Service>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // The injected exception logs on Dispatchers.IO, outside thread-local Android mocks.
        MmkvTestStorage.resetAndBind(settingsValues = mutableMapOf(AppConfig.PREF_LOGLEVEL to "off"))
        LogUtil.refreshLogLevel()
        val published = CountDownLatch(1)
        val snapshots = mutableListOf<Pair<TrafficStatsSnapshot, Long>>()
        var now = 1_000L
        var call = 0
        val fakeHooks = object : TrafficStatsCollector.Hooks {
            override fun isSessionActive(): Boolean = true
            override fun isCoreLive(): Boolean = true
            override fun queryStatsOrNull(): List<OutboundTrafficStat>? {
                call++
                if (call == 1) throw IllegalStateException("transient native error")
                return listOf(
                    OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 6_000L),
                    OutboundTrafficStat(AppConfig.TAG_DIRECT, AppConfig.DOWNLINK, 3_000L),
                )
            }
            override fun isNotificationSpeedEnabled(): Boolean = true
            override fun isScreenInteractive(service: Service): Boolean = true
            override fun elapsedRealtime(): Long = now
            override fun onCoreRunning() = Unit
            override fun setNotificationSpeedAllowed(allowed: Boolean): Long = 7L
            override fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long) {
                snapshots.add(snapshot to generation)
                published.countDown()
            }
            override fun scopeFor(service: Service, fallback: () -> CoroutineScope): CoroutineScope = scope
            override suspend fun sleep(millis: Long) {
                now += millis
            }
        }
        val previousHooks = TrafficStatsCollector.hooks
        TrafficStatsCollector.hooks = fakeHooks
        try {
            TrafficStatsCollector.onCoreStarted(service, sessionStartedAt = 1_000L, nowElapsedMs = 1_000L)
            // Arm needsFlush via screen off/on so initial flush runs inside runLoop and throws once.
            TrafficStatsCollector.onScreenOff()
            TrafficStatsCollector.onScreenOn(service, nowElapsedMs = 2_000L)
            assertTrue(published.await(3, TimeUnit.SECONDS))
            assertEquals(7L, snapshots.first().second)
            assertTrue(snapshots.first().first.hasSample)
            assertEquals(2_000L, snapshots.first().first.proxyDownBps)
            assertEquals(1_000L, snapshots.first().first.directDownBps)
        } finally {
            TrafficStatsCollector.onExplicitStop()
            scope.cancel()
            TrafficStatsCollector.hooks = previousHooks
            MmkvTestStorage.resetAndBind()
            LogUtil.refreshLogLevel()
        }
    }

    @Test
    fun `collector ignores late onCoreStarted after session stops and preserves totals on pauseForReload`() {
        val service = mock<Service>()
        var sessionActive = false
        val fakeHooks = object : TrafficStatsCollector.Hooks {
            override fun isSessionActive(): Boolean = sessionActive
            override fun isCoreLive(): Boolean = sessionActive
            override fun queryStatsOrNull(): List<OutboundTrafficStat>? = null
            override fun isNotificationSpeedEnabled(): Boolean = false
            override fun isScreenInteractive(service: Service): Boolean = true
            override fun elapsedRealtime(): Long = 5_000L
            override fun onCoreRunning() = Unit
            override fun setNotificationSpeedAllowed(allowed: Boolean): Long = 1L
            override fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long) = Unit
        }
        val previousHooks = TrafficStatsCollector.hooks
        TrafficStatsCollector.hooks = fakeHooks
        try {
            // Stop raced ahead of onCoreStarted: sessionActive is false, so tracker stays stopped.
            TrafficStatsCollector.onCoreStarted(service, sessionStartedAt = 5_000L, nowElapsedMs = 5_000L)
            assertEquals(TrafficStatsSnapshot(), TrafficStatsCollector.snapshot())

            // Active session flushes counters on reload while preserving active state and cumulative totals.
            sessionActive = true
            TrafficStatsCollector.onCoreStarted(service, sessionStartedAt = 5_000L, nowElapsedMs = 5_000L)
            TrafficStatsCollector.pauseForReload(
                listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 42_000L)),
                nowElapsedMs = 6_000L,
            )
            assertEquals(42_000L, TrafficStatsCollector.snapshot().sessionProxyDownBytes)
            // Both a committed switch and a rollback reopen polling within the same VPN session.
            TrafficStatsCollector.onCoreStarted(service, sessionStartedAt = 5_000L, nowElapsedMs = 7_000L)
            TrafficStatsCollector.pauseForReload(
                listOf(OutboundTrafficStat(AppConfig.TAG_PROXY, AppConfig.DOWNLINK, 8_000L)),
                nowElapsedMs = 8_000L,
            )
            TrafficStatsCollector.onCoreStarted(service, sessionStartedAt = 5_000L, nowElapsedMs = 9_000L)
            assertEquals(50_000L, TrafficStatsCollector.snapshot().sessionProxyDownBytes)
            assertEquals(5_000L, TrafficStatsCollector.snapshot().sessionId)
        } finally {
            TrafficStatsCollector.onExplicitStop()
            TrafficStatsCollector.hooks = previousHooks
        }
    }
}
