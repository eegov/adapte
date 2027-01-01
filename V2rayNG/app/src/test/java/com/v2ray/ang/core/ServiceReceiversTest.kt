package com.v2ray.ang.core

import android.app.Activity
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.dto.OutboundTrafficStat
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierHistoryReply
import com.v2ray.ang.dto.TrafficStatsSnapshot
import com.v2ray.ang.extension.serializable
import com.v2ray.ang.helper.MessageHelper
import com.v2ray.ang.service.CoreVpnService
import com.v2ray.ang.service.TierJournal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doNothing
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

class ServiceReceiversTest {
    private val service = mock<CoreVpnService>()
    private val publication = ServicePublication { error("No running core") }
    private val receivers = CoreServiceManager.ServiceReceivers(service, "VPN", publication)

    private fun register(owner: CoreServiceManager.ServiceReceivers = receivers): Pair<BroadcastReceiver, BroadcastReceiver> {
        val actions = mutableListOf<String>()
        mockConstruction(IntentFilter::class.java) { _, constructor ->
            actions.add(constructor.arguments().single() as String)
        }.use { filters ->
            mockStatic(ContextCompat::class.java).use { compat ->
                owner.register { service }
                assertEquals(listOf(AppConfig.BROADCAST_ACTION_SERVICE, Intent.ACTION_SCREEN_ON), actions)
                val (commandFilter, screenFilter) = filters.constructed()
                verify(screenFilter).addAction(Intent.ACTION_SCREEN_OFF)
                verify(screenFilter).addAction(Intent.ACTION_USER_PRESENT)
                verifyNoMoreInteractions(commandFilter, screenFilter)
                val commands = argumentCaptor<BroadcastReceiver>()
                val screen = argumentCaptor<BroadcastReceiver>()
                compat.verify {
                    ContextCompat.registerReceiver(
                        eq(service), commands.capture(), eq(commandFilter), eq(ContextCompat.RECEIVER_NOT_EXPORTED)
                    )
                }
                compat.verify {
                    ContextCompat.registerReceiver(
                        eq(service), screen.capture(), eq(screenFilter), eq(ContextCompat.RECEIVER_EXPORTED)
                    )
                }
                compat.verifyNoMoreInteractions()
                return commands.firstValue to screen.firstValue
            }
        }
    }

    @Test
    fun stopRemainsAvailableBetweenCoreLoopsOnTheSameTunnel() {
        publication.publish("previous")
        assertEquals(true, publication.isActiveForControls(reloadingTunnel = true) { false })
        assertEquals(false, publication.isActiveForControls(reloadingTunnel = false) { false })
    }

    @Test
    fun blockedRegistrationAfterReopenDoesNotClaimAProfileOrLoseStop() {
        val commands = register().first
        val request = mock<Intent>()
        whenever(service.getService()).thenReturn(service)
        whenever(service.manualSwitch).thenReturn(ManualSwitch())
        whenever(request.action).thenReturn(AppConfig.BROADCAST_ACTION_SERVICE)
        whenever(request.getIntExtra("key", 0)).thenReturn(AppConfig.MSG_REGISTER_CLIENT)
        mockConstruction(Intent::class.java).use { replies ->
            publication.publish("previous")
            publication.hold(service, { true }, { false }, { error("already stopped") }) { }
            assertEquals(true, publication.isActiveForControls { false })
            commands.onReceive(service, request)
            publication.publish(null)
            assertEquals(false, publication.isActiveForControls { false })
            assertEquals(true, publication.isActiveForControls { true })
            commands.onReceive(service, request)
            assertEquals(3, replies.constructed().size)
            replies.constructed().forEachIndexed { index, reply ->
                val expected = if (index < 2) AppConfig.MSG_STATE_VPN_BLOCKED else AppConfig.MSG_STATE_NOT_RUNNING
                verify(reply).putExtra("key", expected)
                verify(service).sendBroadcast(reply)
            }
        }
    }

    @Test
    fun rollbackInvalidatedAfterNativeStartStopsBeforeReportingBlocked() {
        var running = true
        var stopped = 0
        publication.publish("previous")
        mockConstruction(Intent::class.java).use { replies ->
            val held = publication.hold(service, { true }, { running }, {
                assertEquals(false, Thread.holdsLock(publication))
                assertEquals(false, publication.blocked)
                stopped++
                running = false
            }) {
                assertEquals(false, running)
                assertEquals(1, stopped)
            }
            assertEquals(true, held)
            verify(replies.constructed().single()).putExtra("key", AppConfig.MSG_STATE_VPN_BLOCKED)
        }
    }

    @Test
    fun unconfirmedStopAndLostOwnershipCannotAnnounceBlockedOrStopAnotherCore() {
        publication.publish("previous")
        var stops = 0
        fun attempt(owns: () -> Boolean, running: () -> Boolean) =
            publication.hold(service, owns, running, { stops++ }) { error("must not publish") }
        assertEquals(false, attempt({ true }, { true }))
        assertEquals(1, stops)
        assertEquals("previous", publication.guid)
        var current = true
        assertEquals(false, attempt({ current }, {
            current = false
            publication.publish("new")
            true
        }))
        assertEquals(1, stops)
        assertEquals(false, publication.hold(service, { current }, { true }, { error("stale") }) { error("stale") })
        current = true
        var running = true
        assertEquals(false, publication.hold(service, { current }, { running }, {
            running = false
            current = false
        }) { error("Stop won") })
        assertEquals("new", publication.guid)
        assertEquals(false, publication.blocked)
        verifyNoMoreInteractions(service)
    }

    private fun historyRequest(known: TierCursor, receive: (TierHistoryReply?) -> Unit): Pair<Intent, BroadcastReceiver> {
        val client = mock<Context>()
        val result = argumentCaptor<BroadcastReceiver>()
        mockConstruction(Intent::class.java) { _, constructor ->
            assertEquals(listOf(AppConfig.BROADCAST_ACTION_SERVICE), constructor.arguments())
        }.use { intents ->
            MessageHelper.requestTierHistory(client, known, receive)
            val request = intents.constructed().single()
            verify(request).setPackage(AppConfig.ANG_PACKAGE)
            verify(request).putExtra("key", AppConfig.MSG_TIER_HISTORY)
            verify(request).putExtra("content", known)
            verify(client).sendOrderedBroadcast(
                eq(request), isNull(), result.capture(), isNull(), eq(Activity.RESULT_CANCELED), isNull(), isNull()
            )
            whenever(request.action).thenReturn(AppConfig.BROADCAST_ACTION_SERVICE)
            whenever(request.getIntExtra("key", 0)).thenReturn(AppConfig.MSG_TIER_HISTORY)
            whenever(request.serializable<TierCursor>("content")).thenReturn(known)
            return request to spy(result.firstValue)
        }
    }

    @Test
    fun onlyInternalOrderedCommandsReturnTierHistory() {
        val (commands, screen) = register()
        val journal = TierJournal()
        val known = TierCursor()
        whenever(service.getService()).thenReturn(service)
        whenever(service.tierJournal).thenReturn(journal)
        var received: TierHistoryReply? = null
        val (request, completion) = historyRequest(known) { received = it }
        screen.onReceive(service, request)
        verify(request).action
        verifyNoMoreInteractions(request)

        val receiver = spy(commands)
        doReturn(false, true).whenever(receiver).isOrderedBroadcast
        doNothing().whenever(receiver).setResult(any(), isNull(), any())
        mockStatic(SystemClock::class.java).use {
            mockConstruction(Bundle::class.java).use { bundles ->
                receiver.onReceive(service, request)
                assertEquals(0, bundles.constructed().size)
                receiver.onReceive(service, request)
                val extras = bundles.constructed().single()
                val expected = journal.reply(known) { 0L }
                verify(extras).putSerializable("content", expected)
                verify(receiver).setResult(Activity.RESULT_OK, null, extras)
                whenever(extras.serializable<TierHistoryReply>("content")).thenReturn(expected)
                doReturn(Activity.RESULT_OK).whenever(completion).resultCode
                doReturn(extras).whenever(completion).getResultExtras(false)
                completion.onReceive(service, request)
                assertEquals(expected, received)
            }
        }
    }

    @Test
    fun pauseCommandWakesTheVpnMonitor() {
        val (commands, _) = register()
        whenever(service.getService()).thenReturn(service)
        val request = mock<Intent>()
        whenever(request.action).thenReturn(AppConfig.BROADCAST_ACTION_SERVICE)
        whenever(request.getIntExtra("key", 0)).thenReturn(AppConfig.MSG_TIER_PAUSE)
        commands.onReceive(service, request)
        verify(service).onAutoTierPauseChanged()
    }

    @Test
    fun screenEventsNeverReadCommandExtras() {
        val (commands, screen) = register()
        assertNotSame(commands, screen)
        val event = mock<Intent>()
        whenever(event.action).thenReturn(Intent.ACTION_USER_PRESENT)
        whenever(event.getIntExtra("key", 0)).thenReturn(AppConfig.MSG_TIER_HISTORY)
        screen.onReceive(service, event)
        verify(event).action
        verifyNoMoreInteractions(event)
    }

    @Test
    fun repeatedStopCannotUnregisterTheNextStart() {
        val (commands, screen) = register()
        receivers.unregister()
        val next = CoreServiceManager.ServiceReceivers(service, "VPN", publication)
        val (newCommands, newScreen) = register(next)
        assertNotSame(commands, newCommands)
        assertNotSame(screen, newScreen)
        receivers.unregister()
        verify(service).unregisterReceiver(commands)
        verify(service).unregisterReceiver(screen)
        verifyNoMoreInteractions(service)
        next.unregister()
        verify(service).unregisterReceiver(newCommands)
        verify(service).unregisterReceiver(newScreen)
        verifyNoMoreInteractions(service)
    }

    @Test
    fun failedScreenRegistrationOnlyLeavesTheInternalReceiverToRelease() {
        mockConstruction(IntentFilter::class.java).use {
            mockStatic(ContextCompat::class.java).use { compat ->
                compat.`when`<Intent?> {
                    ContextCompat.registerReceiver(eq(service), any(), any(), eq(ContextCompat.RECEIVER_EXPORTED))
                }.thenThrow(SecurityException())
                assertThrows(SecurityException::class.java) { receivers.register { service } }
                val commands = argumentCaptor<BroadcastReceiver>()
                compat.verify {
                    ContextCompat.registerReceiver(eq(service), commands.capture(), any(), eq(ContextCompat.RECEIVER_NOT_EXPORTED))
                }
                receivers.unregister()
                verify(service).unregisterReceiver(commands.firstValue)
                verifyNoMoreInteractions(service)
            }
        }
    }

    @Test
    fun orderedTrafficStatsRequestRepliesInNonVpnModeWithoutStartingNativeCore() {
        val proxyService = mock<Service>()
        val proxyControl = mock<ServiceControl>()
        whenever(proxyControl.getService()).thenReturn(proxyService)
        val proxyReceivers = CoreServiceManager.ServiceReceivers(proxyService, "Proxy", publication)
        val commands = mockConstruction(IntentFilter::class.java).use {
            mockStatic(ContextCompat::class.java).use { compat ->
                proxyReceivers.register { proxyControl }
                val captor = argumentCaptor<BroadcastReceiver>()
                compat.verify {
                    ContextCompat.registerReceiver(
                        eq(proxyService), captor.capture(), any(), eq(ContextCompat.RECEIVER_NOT_EXPORTED)
                    )
                }
                captor.firstValue
            }
        }

        var nativeCoreChecks = 0
        val fakeHooks = object : TrafficStatsCollector.Hooks {
            override fun isSessionActive(): Boolean = true
            override fun isCoreLive(): Boolean {
                nativeCoreChecks++
                error("BroadcastReceiver main thread must never call native isCoreLive()")
            }
            override fun queryStatsOrNull(): List<OutboundTrafficStat>? = null
            override fun isNotificationSpeedEnabled(): Boolean = false
            override fun isScreenInteractive(service: Service): Boolean = false
            override fun elapsedRealtime(): Long = 1_000L
            override fun onCoreRunning() = Unit
            override fun setNotificationSpeedAllowed(allowed: Boolean): Long = 1L
            override fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long) = Unit
        }
        val previousHooks = TrafficStatsCollector.hooks
        TrafficStatsCollector.hooks = fakeHooks
        try {
            TrafficStatsCollector.onCoreStarted(proxyService, sessionStartedAt = 1_000L, nowElapsedMs = 1_000L)
            val client = mock<Context>()
            var received: TrafficStatsSnapshot? = null
            val resultCaptor = argumentCaptor<BroadcastReceiver>()
            val request = mockConstruction(Intent::class.java).use { intents ->
                MessageHelper.requestTrafficStats(client) { received = it }
                intents.constructed().single().also { req ->
                    verify(req).setPackage(AppConfig.ANG_PACKAGE)
                    verify(req).putExtra("key", AppConfig.MSG_TRAFFIC_STATS)
                    verify(client).sendOrderedBroadcast(
                        eq(req), isNull(), resultCaptor.capture(), isNull(), eq(Activity.RESULT_CANCELED), isNull(), isNull()
                    )
                    whenever(req.action).thenReturn(AppConfig.BROADCAST_ACTION_SERVICE)
                    whenever(req.getIntExtra("key", 0)).thenReturn(AppConfig.MSG_TRAFFIC_STATS)
                }
            }
            val completion = spy(resultCaptor.firstValue)
            val receiver = spy(commands)
            doReturn(false, true).whenever(receiver).isOrderedBroadcast
            doNothing().whenever(receiver).setResult(any(), isNull(), any())
            mockConstruction(Bundle::class.java).use { bundles ->
                receiver.onReceive(proxyService, request)
                assertEquals(0, bundles.constructed().size)

                receiver.onReceive(proxyService, request)
                val extras = bundles.constructed().single()
                val expected = TrafficStatsCollector.snapshot()
                verify(extras).putSerializable("content", expected)
                verify(receiver).setResult(Activity.RESULT_OK, null, extras)

                whenever(extras.serializable<TrafficStatsSnapshot>("content")).thenReturn(expected)
                doReturn(Activity.RESULT_OK).whenever(completion).resultCode
                doReturn(extras).whenever(completion).getResultExtras(false)
                completion.onReceive(proxyService, request)
                assertEquals(expected, received)
                assertEquals(1_000L, received?.sessionId)
                assertEquals(0, nativeCoreChecks)
            }
        } finally {
            TrafficStatsCollector.onExplicitStop()
            TrafficStatsCollector.hooks = previousHooks
        }
    }

    @Test
    fun speedSettingCommandClearsNotificationSpeedWhenDisabled() {
        val (commands, _) = register()
        whenever(service.getService()).thenReturn(service)
        val allowedCalls = mutableListOf<Boolean>()
        val fakeHooks = object : TrafficStatsCollector.Hooks {
            override fun isSessionActive(): Boolean = false
            override fun isCoreLive(): Boolean = error("Main thread must not call native isCoreLive()")
            override fun queryStatsOrNull(): List<OutboundTrafficStat>? = null
            override fun isNotificationSpeedEnabled(): Boolean = false
            override fun isScreenInteractive(service: Service): Boolean = true
            override fun elapsedRealtime(): Long = 2_000L
            override fun onCoreRunning() = Unit
            override fun setNotificationSpeedAllowed(allowed: Boolean): Long {
                allowedCalls.add(allowed)
                return allowedCalls.size.toLong()
            }
            override fun onTrafficSnapshot(snapshot: TrafficStatsSnapshot, generation: Long) = Unit
        }
        val previousHooks = TrafficStatsCollector.hooks
        TrafficStatsCollector.hooks = fakeHooks
        try {
            val request = mock<Intent>()
            whenever(request.action).thenReturn(AppConfig.BROADCAST_ACTION_SERVICE)
            whenever(request.getIntExtra("key", 0)).thenReturn(AppConfig.MSG_SPEED_SETTING_CHANGED)
            whenever(request.serializable<Boolean>("content")).thenReturn(false)

            commands.onReceive(service, request)
            assertEquals(listOf(false), allowedCalls)
        } finally {
            TrafficStatsCollector.onExplicitStop()
            TrafficStatsCollector.hooks = previousHooks
        }
    }
}
