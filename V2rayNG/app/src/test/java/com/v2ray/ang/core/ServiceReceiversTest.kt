package com.v2ray.ang.core

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierHistoryReply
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
    private val receivers = CoreServiceManager.ServiceReceivers(service, "VPN")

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
        val next = CoreServiceManager.ServiceReceivers(service, "VPN")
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
}
