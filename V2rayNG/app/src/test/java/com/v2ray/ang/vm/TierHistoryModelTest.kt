package com.v2ray.ang.vm

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierDiscoveryCoverage
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistory
import com.v2ray.ang.dto.TierHistoryReply
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierProbeResult
import com.v2ray.ang.service.DiscoveryWindow
import com.v2ray.ang.service.TierJournal
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TierHistoryModelTest {
    private val model = TierHistoryModel()
    private val state get() = model.state.value
    private val journal = TierJournal().apply {
        add(TierEvent(TierEventKind.CHECK, time = 10_000L, guid = "old"))
        recovery(5000L, true)
    }

    private fun pending(): (TierHistoryReply?) -> Unit {
        lateinit var callback: (TierHistoryReply?) -> Unit
        model.request { _, receive -> callback = receive }
        return callback
    }

    private fun poll(source: TierJournal, at: Long) {
        model.request { cursor, receive -> receive(source.reply(cursor) { at }) }
    }

    @Test
    fun summaryRetainsEventsAndRecoveryWithoutInferringActivityFromCheck() {
        poll(journal, 100L)
        val original = state.history
        assertEquals(TierPhase.UNKNOWN, state.status?.phase)
        assertNull(state.status?.lastProbe)
        journal.phase(TierPhase.EVALUATING)
        poll(journal, 110L)
        assertEquals(TierPhase.EVALUATING, state.status?.phase)
        assertSame(original.events, state.history.events)
        assertEquals(original, state.history)
        assertTrue(state.history.confirming)
        assertEquals(5000L, state.history.nextRecovery)
        journal.probeCompleted(120L, ProbeOutcome.ERROR)
        journal.recovery()
        poll(journal, 130L)
        assertEquals(TierProbeResult(120L, ProbeOutcome.ERROR), state.status?.lastProbe)
        assertEquals(130L, state.status?.respondedAtElapsedMs)
        assertFalse(state.history.confirming)
        assertSame(original.events, state.history.events)
        assertEquals(original.version, state.history.version)
    }

    @Test
    fun coverageAloneReusesHistoryAndDoesNotCarryIntoAnotherSession() {
        journal.phase(TierPhase.DISCOVERING, 1)
        poll(journal, 100L)
        val original = state.history
        val cursor = requireNotNull(state.status).cursor
        journal.coverage(DiscoveryWindow(3, 5L, listOf(100L..200L), listOf(100L..150L)))
        poll(journal, 150L)
        assertEquals(TierDiscoveryCoverage(3, 2, 5, 1, 1), state.status?.discovery)
        poll(journal, 151L)
        assertEquals(TierDiscoveryCoverage(3, 2, 5, 1, 0), state.status?.discovery)
        assertEquals(cursor, state.status?.cursor)
        assertSame(original.events, state.history.events)
        assertEquals(original, state.history)
        poll(TierJournal(), 160L)
        assertNull(state.status?.currentTier)
        assertNull(state.status?.discovery)
        assertNull(state.status?.nextCheck)
        assertTrue(state.history.events.isEmpty())
    }

    @Test
    fun sameVersionInNewSessionReplacesEventsAndRejectsLateSuccessAndCancellation() {
        val next = TierJournal().apply { add(TierEvent(TierEventKind.NETWORK, time = 1L)) }
        poll(journal, 100L)
        val old = requireNotNull(state.status).cursor
        val lateSuccess = pending()
        val lateCancellation = pending()
        poll(next, 100L)
        val accepted = state
        assertEquals(old.version, accepted.history.version)
        assertNotEquals(old.sessionId, accepted.status?.cursor?.sessionId)
        assertEquals(TierEventKind.NETWORK, accepted.history.events.single().kind)
        assertFalse(accepted.history.confirming)
        lateSuccess(journal.reply(TierCursor()) { 100L })
        lateCancellation(null)
        assertSame(accepted, state)
        poll(TierJournal(), 110L)
        assertTrue(state.history.events.isEmpty())
        assertFalse(state.noResponse)
    }

    @Test
    fun overlappingPollsAcceptSlowRepliesInOrderWithoutReusingAnObsoleteList() {
        val first = pending()
        val second = pending()
        first(journal.reply(TierCursor()) { 100L })
        assertEquals(100L, state.status?.respondedAtElapsedMs)
        second(journal.reply(TierCursor()) { 110L })
        assertEquals(110L, state.status?.respondedAtElapsedMs)
        val old = requireNotNull(state.status).cursor
        val full = pending()
        val summary = pending()
        val next = TierJournal()
        full(next.reply(old) { 120L })
        val accepted = state
        assertTrue(accepted.history.events.isEmpty())
        summary(journal.reply(old) { 120L })
        assertSame(accepted, state)
        pending()(journal.reply(TierCursor()) { 115L })
        assertSame(accepted, state)
    }

    @Test
    fun noReceiverAndVpnStopInvalidateOutstandingResponses() {
        poll(journal, 100L)
        val late = pending()
        pending()(null)
        assertTrue(state.noResponse)
        assertNull(state.status)
        assertEquals(TierHistory(), state.history)
        late(journal.reply(TierCursor()) { 110L })
        assertTrue(state.noResponse)
        poll(journal, 120L)
        assertFalse(state.noResponse)
        assertEquals(1, state.history.events.size)
        val stopped = pending()
        model.reset()
        stopped(journal.reply(TierCursor()) { 130L })
        assertEquals(TierHistoryState(), state)
    }
}
