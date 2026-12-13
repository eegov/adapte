package com.v2ray.ang.ui.main

import com.v2ray.ang.R
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.ui.mobile.main.component.HistoryLine
import com.v2ray.ang.ui.mobile.main.component.presentTierEvent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TierPresentationTest {
    @Test
    fun decisionUsesOnlyAttachedMeasurements() {
        val event = TierEvent(TierEventKind.FASTER, guid = "b", elapsed = 310)
        val entry = presentTierEvent(event.copy(decision = TierDecision("a", 840, 190, 620)))
        assertEquals(R.string.tier_faster, entry.title)
        assertEquals("a", entry.previous)
        assertEquals(listOf(
            HistoryLine(R.string.diag_http, 190, 840),
            HistoryLine(R.string.diag_probe, 620),
            HistoryLine(R.string.diag_switch_time, 310)
        ), entry.lines)
        val legacy = presentTierEvent(event)
        assertNull(legacy.previous)
        assertEquals(listOf(HistoryLine(R.string.diag_switch_time, 310)), legacy.lines)
    }

    @Test
    fun noFabricatedSuccessOrDurations() {
        val failure = TierEvent(TierEventKind.SWITCH_FAILED, elapsed = 17, outcome = ProbeOutcome.ERROR)
        val entry = presentTierEvent(failure.copy(decision = TierDecision("x", 510, null, -1, recovery = true)))
        assertEquals(R.string.diag_failed, entry.title)
        assertEquals(listOf(HistoryLine(R.string.diag_previous_http, 510),
            HistoryLine(R.string.diag_switch_time, 17)), entry.lines)
        val switched = TierEvent(TierEventKind.SWITCH)
        assertEquals(R.string.diag_returned, presentTierEvent(switched.copy(decision = TierDecision("x", recovery = true))).title)
        assertEquals(emptyList<HistoryLine>(), presentTierEvent(switched).lines)
    }

    @Test
    fun probesNeverBecomeSwitches() {
        val check = TierEvent(TierEventKind.CHECK, elapsed = 190)
        assertEquals(listOf(HistoryLine(R.string.diag_http, 190)), presentTierEvent(check).lines)
        assertEquals(listOf(HistoryLine(R.string.diag_probe, 190)),
            presentTierEvent(check.copy(kind = TierEventKind.DOWNLOAD)).lines)
    }
}
