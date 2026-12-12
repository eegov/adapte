package com.v2ray.ang.service

import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.ObjectOutputStream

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
}
