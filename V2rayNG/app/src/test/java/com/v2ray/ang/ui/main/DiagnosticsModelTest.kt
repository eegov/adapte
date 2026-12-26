package com.v2ray.ang.ui.main

import com.v2ray.ang.R
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.service.TierJournal
import com.v2ray.ang.ui.mobile.main.component.keyTierEvents
import com.v2ray.ang.ui.mobile.main.component.presentTierChanges
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticsModelTest {
    private fun check(time: Long, guid: String, group: String, outcome: ProbeOutcome = ProbeOutcome.OK) =
        TierEvent(TierEventKind.CHECK, time = time, guid = guid, groupId = group, elapsed = 50, outcome = outcome)

    private val failover = TierEvent(
        TierEventKind.SWITCH, time = 10_000, guid = "b", groupId = "reserve", rank = 2,
        elapsed = 120, decision = TierDecision("a")
    )

    // Newest first, as the service sends it.
    private val journal = listOf(
        failover,
        TierEvent(TierEventKind.SEARCH, time = 9_000),
        check(8_000, "a", "main", ProbeOutcome.TIMEOUT),
        check(7_000, "a", "main", ProbeOutcome.ERROR),
        check(5_000, "a", "main")
    )

    @Test
    fun outageRunsFromTheFirstFailedCheckOfTheOldServer() {
        val change = presentTierChanges(journal).single()
        assertEquals(3_000L, change.outageMs)
        assertTrue(change.changedGroup)
        assertEquals(R.string.diag_latest_failover, change.presented.entry.title)
        assertEquals(journal.drop(1), change.before.map { it.presented.event })
    }

    @Test
    fun outageIsUnknownWithoutProofOfItsStart() {
        assertNull(presentTierChanges(journal.dropLast(1)).single().outageMs, "older entries are gone")
        assertNull(presentTierChanges(listOf(failover, check(5_000, "a", "main"))).single().outageMs, "no failure")
        val other = check(7_000, "c", "main", ProbeOutcome.ERROR)
        assertNull(presentTierChanges(listOf(failover, other, check(5_000, "a", "main"))).single().outageMs)
        val recovery = failover.copy(decision = TierDecision("a", recovery = true))
        assertNull(presentTierChanges(listOf(recovery) + journal.drop(1)).single().outageMs, "not a failure")
    }

    @Test
    fun fullJournalDoesNotShortenTheOutage() {
        val network = TierEvent(TierEventKind.NETWORK, time = 1_000)
        fun fill(entries: List<TierEvent>) = entries.dropLast(1) +
            List(TierJournal.MAX_EVENTS - entries.size) { check(4_000, "c", "reserve", ProbeOutcome.ERROR) } +
            entries.last()

        // The first failures of the old server may be gone, while the older network entry is still there.
        val failures = listOf(failover, check(8_000, "a", "main", ProbeOutcome.TIMEOUT), network)
        assertEquals(2_000L, presentTierChanges(failures).single().outageMs, "nothing was dropped yet")
        val full = fill(failures)
        assertEquals(TierJournal.MAX_EVENTS, full.size)
        assertNull(presentTierChanges(full).single().outageMs, "the start may be dropped")

        val older = check(500, "a", "main")
        val proven = full.take(2) + full.drop(3) + older
        assertEquals(TierJournal.MAX_EVENTS, proven.size)
        assertEquals(2_000L, presentTierChanges(proven).single().outageMs, "an older probe survived")
    }

    @Test
    fun outageGoesOnThroughFailedAttempts() {
        val attempt = failover.copy(kind = TierEventKind.SWITCH_FAILED, time = 7_500, outcome = ProbeOutcome.ERROR)
        val rollback = TierEvent(TierEventKind.ROLLBACK, time = 7_600, guid = "a", groupId = "main")
        val failed = listOf(journal[0], journal[1], journal[2], rollback, attempt, journal[3], journal[4])
        assertEquals(3_000L, presentTierChanges(failed).first().outageMs)

        val legacy = attempt.copy(kind = TierEventKind.SWITCH)
        assertEquals(3_000L, presentTierChanges(failed.map { if (it == attempt) legacy else it }).first().outageMs)

        assertNull(presentTierChanges(failed.dropLast(1)).first().outageMs, "a rollback is not the start")
    }

    @Test
    fun groupChangeIsReportedOnlyWhenTheOldGroupIsKnown() {
        assertFalse(presentTierChanges(listOf(failover)).single().changedGroup)
        val inside = failover.copy(groupId = "main")
        assertFalse(presentTierChanges(listOf(inside) + journal.drop(1)).single().changedGroup)
    }

    @Test
    fun everyChangeKeepsOnlyTheEntriesSinceThePreviousOne() {
        val back = failover.copy(time = 20_000, guid = "a", groupId = "main", decision = TierDecision("b", recovery = true))
        val check = TierEvent(TierEventKind.RECOVERY, time = 15_000)
        val changes = presentTierChanges(listOf(back, check) + journal)
        assertEquals(listOf(back, failover), changes.map { it.presented.event })
        assertEquals(listOf(check), changes.first().before.map { it.presented.event })
    }

    @Test
    fun keysAreUniqueAndSurviveNewEntries() {
        val repeated = listOf(failover, failover, journal[1])
        val keys = keyTierEvents(repeated).map { it.key }
        assertEquals(3, keys.distinct().size)
        assertEquals(keys, keyTierEvents(listOf(failover) + repeated).drop(1).map { it.key })
    }
}
