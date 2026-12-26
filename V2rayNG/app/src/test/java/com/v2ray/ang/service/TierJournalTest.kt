package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCheckKind
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistoryReply
import com.v2ray.ang.dto.TierNextCheck
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierProbeResult
import com.v2ray.ang.dto.TierWaitReason
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TierJournalTest {
    @Test
    fun boundedSnapshotOnlyChangesOnNewInformation() {
        val journal = TierJournal()
        repeat(120) {
            journal.add(TierEvent(TierEventKind.CHECK, time = it.toLong(), guid = "p$it", groupId = "g$it"))
        }
        val snapshot = journal.reply(TierCursor()) { 200L }
        val events = requireNotNull(snapshot.events)
        assertEquals(100, events.size)
        assertEquals(119L, events.first().time)
        assertEquals(20L, events.last().time)
        val known = snapshot.status.cursor
        val same = journal.reply(known) { 210L }
        assertNull(same.events)
        assertEquals(snapshot.status.copy(respondedAtElapsedMs = 210L), same.status)
        assertEquals(TierPhase.UNKNOWN, same.status.phase)
        assertNull(same.status.lastProbe)
        journal.recovery(123L, true)
        val changed = journal.reply(known) { 220L }
        assertNull(changed.events)
        assertTrue(changed.status.confirming)
        assertEquals(123L, changed.status.nextRecovery)
        journal.recovery()
        assertFalse(journal.reply(known) { 230L }.status.confirming)
        journal.add(TierEvent(TierEventKind.SEARCH, time = 240L))
        val next = journal.reply(known) { 250L }
        assertEquals(known.version + 1, next.status.cursor.version)
        assertEquals(TierEventKind.SEARCH, requireNotNull(next.events).first().kind)
    }

    @Test
    fun summaryOmitsAllHundredEventsAndRoundTrips() {
        val journal = TierJournal()
        repeat(100) {
            journal.add(TierEvent(TierEventKind.CHECK, time = 1000L + it, guid = "p$it", groupId = "g$it", elapsed = 120))
        }
        journal.phase(TierPhase.EVALUATING, 2)
        journal.coverage(DiscoveryWindow(600, 700L, List(400) { 0L..600_000L }, List(112) { 0L..180_000L }))
        journal.waiting(TierNextCheck(TierCheckKind.DISCOVERY, 2100L, TierWaitReason.INITIAL_PAUSE))
        journal.probeCompleted(900L, ProbeOutcome.TIMEOUT)
        journal.probeCompleted(800L, ProbeOutcome.OK)
        journal.recovery(5000L, true)
        val full = journal.reply(TierCursor()) { 1000L }
        val summary = journal.reply(full.status.cursor) { 1100L }
        assertEquals(100, requireNotNull(full.events).size)
        assertNull(summary.events)
        assertEquals(512, summary.status.discovery?.fresh)
        assertEquals(TierProbeResult(900L, ProbeOutcome.TIMEOUT), summary.status.lastProbe)
        assertEquals(full.status.copy(respondedAtElapsedMs = 1100L), summary.status)
        val fullSize = serializedSize(full)
        val summarySize = serializedSize(summary)
        println("ObjectOutputStream summary=$summarySize bytes, full=$fullSize bytes")
        assertTrue(summarySize * 4 < fullSize)
        assertTrue(fullSize < 32768)
    }

    private fun serializedSize(reply: TierHistoryReply): Int {
        val buffer = ByteArrayOutputStream()
        ObjectOutputStream(buffer).use { it.writeObject(reply) }
        ObjectInputStream(ByteArrayInputStream(buffer.toByteArray())).use { assertEquals(reply, it.readObject()) }
        return buffer.size()
    }

    @Test
    fun decisionEventsSurviveRoutineProbeEvictionAndSerializeCompactly() {
        val journal = TierJournal()
        val switchDecision = TierDecision(
            previousGuid = "b1",
            previousCheckMs = 180L,
            candidateCheckMs = 110L,
            candidateDownloadMs = 340L,
            recovery = true
        )
        journal.add(TierEvent(TierEventKind.NETWORK, time = 1L))
        journal.add(
            TierEvent(
                kind = TierEventKind.SWITCH,
                time = 2L,
                guid = "p1",
                groupId = "primary",
                rank = 1,
                elapsed = 450L,
                outcome = ProbeOutcome.OK,
                decision = switchDecision
            )
        )
        repeat(150) {
            journal.add(TierEvent(TierEventKind.CHECK, time = 10L + it, guid = "p1", groupId = "primary", elapsed = 120L))
        }

        val snapshot = journal.reply(TierCursor()) { 200L }
        val events = requireNotNull(snapshot.events)
        assertEquals(100, events.size)
        val preservedSwitch = events.firstOrNull { it.kind == TierEventKind.SWITCH }
        assertEquals(switchDecision, preservedSwitch?.decision)
        assertTrue(events.any { it.kind == TierEventKind.NETWORK })
        assertTrue(serializedSize(snapshot) < 32768)
    }
}
