package com.v2ray.ang.service

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistory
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
        val snapshot = requireNotNull(journal.since(0))
        assertEquals(100, snapshot.events.size)
        assertEquals(119L, snapshot.events.first().time)
        assertEquals(20L, snapshot.events.last().time)
        assertNull(journal.since(snapshot.version))
        journal.recovery(123L, true)
        val changed = requireNotNull(journal.since(snapshot.version))
        assertTrue(changed.confirming)
        journal.recovery()
        assertFalse(requireNotNull(journal.since(changed.version)).confirming)
        val buffer = ByteArrayOutputStream()
        ObjectOutputStream(buffer).use { it.writeObject(changed) }
        assertTrue(buffer.size() < 32768)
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

        val snapshot = requireNotNull(journal.since(0))
        assertEquals(100, snapshot.events.size)
        val preservedSwitch = snapshot.events.firstOrNull { it.kind == TierEventKind.SWITCH }
        assertEquals(switchDecision, preservedSwitch?.decision)
        assertTrue(snapshot.events.any { it.kind == TierEventKind.NETWORK })

        val buffer = ByteArrayOutputStream()
        ObjectOutputStream(buffer).use { it.writeObject(snapshot) }
        assertTrue(buffer.size() < 32768, "Serialized snapshot too large: ${buffer.size()} bytes")
        val decoded = ObjectInputStream(ByteArrayInputStream(buffer.toByteArray())).use { it.readObject() as TierHistory }
        assertEquals(snapshot, decoded)
    }
}
