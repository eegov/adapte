package com.v2ray.ang.ui.main

import com.v2ray.ang.R
import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.TierCheckKind
import com.v2ray.ang.dto.TierCursor
import com.v2ray.ang.dto.TierDecision
import com.v2ray.ang.dto.TierDiscoveryCoverage
import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TierHistory
import com.v2ray.ang.dto.TierNextCheck
import com.v2ray.ang.dto.TierPhase
import com.v2ray.ang.dto.TierProbeResult
import com.v2ray.ang.dto.TierStatus
import com.v2ray.ang.dto.TierWaitReason
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.ui.mobile.main.ActiveProfile
import com.v2ray.ang.ui.mobile.main.MainTestRequests
import com.v2ray.ang.ui.mobile.main.component.AutoTierState
import com.v2ray.ang.ui.mobile.main.component.DiagnosticsTab
import com.v2ray.ang.ui.mobile.main.component.DiagnosticsTabState
import com.v2ray.ang.ui.mobile.main.component.EventRoute
import com.v2ray.ang.ui.mobile.main.component.HistoryLine
import com.v2ray.ang.ui.mobile.main.component.ProfileLabel
import com.v2ray.ang.ui.mobile.main.component.ReportSourceKind
import com.v2ray.ang.ui.mobile.main.component.TierChangeKind
import com.v2ray.ang.ui.mobile.main.component.findLatestTierChange
import com.v2ray.ang.ui.mobile.main.component.hasAutoTierActivity
import com.v2ray.ang.ui.mobile.main.component.presentTierEvent
import com.v2ray.ang.ui.mobile.main.component.presentTierSummary
import com.v2ray.ang.ui.mobile.main.component.resolveAutoTierState
import com.v2ray.ang.ui.mobile.main.component.resolveEventRoute
import com.v2ray.ang.ui.mobile.main.component.summarizeServerReport
import com.v2ray.ang.vm.ReportRow
import com.v2ray.ang.vm.ServerReport
import com.v2ray.ang.vm.TierHistoryState
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TierPresentationTest {
    private val status = TierStatus(
        cursor = TierCursor(1, 3),
        respondedAtElapsedMs = 10_000,
        phase = TierPhase.WAITING,
        lastProbe = null,
        nextRecovery = 0,
        confirming = false
    )

    @Test
    fun unknownPhaseTitleFollowsSettingsForTheSameProfile() {
        val active = ActiveProfile(guid = "profile", groupId = "group")
        val history = TierHistory(listOf(TierEvent(TierEventKind.SWITCH, time = 1_700_000_000_000, guid = active.guid)))
        val state = TierHistoryState(history, status.copy(phase = TierPhase.UNKNOWN))

        fun title(groups: List<String>?): Int {
            val autoTierState = resolveAutoTierState(true, active.groupId, groups, history)
            return presentTierSummary(true, state, 0, autoTierState).title
        }

        assertAll(
            { assertEquals(R.string.diag_phase_unknown, title(null)) },
            { assertEquals(R.string.diag_tiers_inactive, title(emptyList()), "empty selection") },
            { assertEquals(R.string.diag_tiers_inactive, title(listOf("other")), "excluded group") },
            { assertEquals(R.string.diag_phase_unknown, title(listOf(active.groupId))) }
        )
    }

    @Test
    fun pauseIsShownAsPauseInEveryPhaseWithoutOldDetails() {
        val groups = listOf("group")
        val history = TierHistory(nextRecovery = 70_000, confirming = true)
        fun state(running: Boolean, group: String?, configured: List<String>?) =
            resolveAutoTierState(running, group, configured, history, paused = true)
        assertEquals(AutoTierState.PAUSED, state(true, "group", groups))
        assertEquals(AutoTierState.INACTIVE, state(false, "group", groups))
        assertEquals(AutoTierState.INACTIVE, state(true, "group", emptyList()))
        assertEquals(AutoTierState.INACTIVE, state(true, "other", groups))
        for (phase in TierPhase.entries) {
            val old = status.copy(phase = phase, currentTier = 2, nextRecovery = 70_000, confirming = true)
            val summary = presentTierSummary(true, TierHistoryState(history, old), 0, AutoTierState.PAUSED)
            assertEquals(R.string.diag_tiers_paused, summary.title)
            assertTrue(summary.hasReply)
            assertFalse(summary.showDetails)
            assertNull(summary.recoveryDelaySeconds)
        }
        val tab = DiagnosticsTabState().applyInitialAutoTier(AutoTierState.PAUSED)
        assertEquals(DiagnosticsTab.SERVER_TESTS, tab.selected)
        assertTrue(tab.initialResolved)
    }

    @Test
    fun disablingTiersHidesOldDetailsButKeepsDatedHistory() {
        val change = TierEvent(TierEventKind.SWITCH, time = 1_700_000_000_000, rank = 2)
        val history = TierHistory(listOf(change))
        val old = status.copy(
            currentTier = 2,
            discovery = TierDiscoveryCoverage(4, 2, 9, 1, 1),
            lastProbe = TierProbeResult(8_100, ProbeOutcome.OK),
            nextCheck = TierNextCheck(TierCheckKind.ACTIVE_CYCLE, 11_000, TierWaitReason.RETRY),
            nextRecovery = 70_000,
            confirming = true
        )
        for (phase in listOf(TierPhase.WAITING, TierPhase.UNKNOWN)) {
            val state = TierHistoryState(history, old.copy(phase = phase))
            val summary = presentTierSummary(true, state, 0, AutoTierState.INACTIVE, 9_000)
            if (phase == TierPhase.WAITING) assertEquals(R.string.diag_phase_waiting, summary.title)
            assertTrue(summary.hasReply)
            assertEquals(R.string.diag_log_unchanged, summary.logTitle)
            assertEquals(change.time, findLatestTierChange(state.history.events)?.event?.time)
            assertFalse(summary.showDetails)
            assertNull(summary.tier)
            assertNull(summary.discovery)
            assertNull(summary.probeAgeSeconds)
            assertNull(summary.plan)
            assertNull(summary.recoveryDelaySeconds)
            assertFalse(summary.confirming)
        }
    }

    @Test
    fun summaryChangesWithTheSameCursorAndLastSwitch() {
        val history = TierHistory(listOf(TierEvent(TierEventKind.SWITCH, time = 1_700_000_000_000, rank = 1)))
        val checking = status.copy(
            phase = TierPhase.DISCOVERING,
            currentTier = 2,
            discovery = TierDiscoveryCoverage(4, 2, 9, 1, 1),
            lastProbe = TierProbeResult(8_100, ProbeOutcome.ERROR)
        )
        val state = TierHistoryState(history, checking)
        val first = presentTierSummary(true, state, 9_000, AutoTierState.ACTIVE, checking.respondedAtElapsedMs)
        assertEquals(R.string.diag_event_log, first.logTitle)
        assertEquals(R.string.diag_phase_discovering, first.title)
        assertTrue(first.showDetails)
        assertEquals(2, first.tier)
        assertEquals(2, first.discovery?.checked)
        assertEquals(4, first.discovery?.eligible)
        assertEquals(1, first.discovery?.freshFailed)
        assertEquals(1L, first.probeAgeSeconds)

        val waiting = checking.copy(
            phase = TierPhase.WAITING,
            respondedAtElapsedMs = 12_100,
            discovery = TierDiscoveryCoverage(4, 2, 9, 1, 0),
            nextCheck = TierNextCheck(TierCheckKind.DISCOVERY, 13_101, TierWaitReason.BATCH_INTERVAL)
        )
        val second = presentTierSummary(
            true, state.copy(status = waiting), 9_000, AutoTierState.ACTIVE, checking.respondedAtElapsedMs
        )
        assertEquals(R.string.diag_log_unchanged, second.logTitle)
        assertEquals(R.string.diag_phase_waiting, second.title)
        assertEquals(1, second.discovery?.freshOk)
        assertEquals(0, second.discovery?.freshFailed)
        assertEquals(4L, second.probeAgeSeconds)
        assertEquals(R.string.diag_all_tiers, second.plan?.kind)
        assertEquals(R.string.diag_wait_batch, second.plan?.reason)
        assertEquals(2L, second.plan?.delaySeconds)
    }

    @Test
    fun pendingMissingStoppedAndUnknownRepliesAreDistinct() {
        val pending = presentTierSummary(true, TierHistoryState(), 0, AutoTierState.INACTIVE)
        val missing = presentTierSummary(true, TierHistoryState(noResponse = true), 0, AutoTierState.INACTIVE)
        val stopped = presentTierSummary(false, TierHistoryState(noResponse = true), 0, AutoTierState.INACTIVE)
        assertEquals(R.string.diag_awaiting_reply, pending.title)
        assertEquals(R.string.diag_no_reply, missing.title)
        assertEquals(R.string.connection_not_connected, stopped.title)
        assertFalse(pending.hasReply || missing.hasReply || stopped.hasReply)

        val empty = TierHistoryState(status = status.copy(phase = TierPhase.UNKNOWN))
        val reply = presentTierSummary(true, empty, 10_000, AutoTierState.UNKNOWN)
        assertTrue(reply.hasReply)
        assertEquals(R.string.diag_phase_unknown, reply.title)
        assertNull(reply.tier)
        assertNull(reply.discovery)
        assertNull(reply.probeAgeSeconds)
        assertNull(reply.plan)
    }

    @Test
    fun returningToTheTabRequiresANewSnapshot() {
        val state = TierHistoryState(
            history = TierHistory(listOf(TierEvent(TierEventKind.SWITCH))),
            status = status.copy(currentTier = 3)
        )
        for (start in listOf(null, 10_001L)) {
            val stale = presentTierSummary(true, state, start, AutoTierState.INACTIVE)
            assertEquals(R.string.diag_awaiting_reply, stale.title)
            assertFalse(stale.hasReply)
            assertNull(stale.tier)
        }
        assertFalse(presentTierSummary(false, state, 0, AutoTierState.INACTIVE).hasReply)
        assertEquals(3, presentTierSummary(true, state, 10_000, AutoTierState.UNKNOWN).tier)
    }

    @Test
    fun waitingWithoutAPlanDistinguishesZeroAlternativesFromMissingCoverage() {
        val state = TierHistoryState(status = status.copy(currentTier = 1))
        val waiting = presentTierSummary(true, state, 0, AutoTierState.UNKNOWN)
        assertEquals(R.string.diag_phase_waiting, waiting.title)
        assertNull(waiting.plan)
        assertNull(waiting.discovery)
        val zero = status.copy(currentTier = 1, discovery = TierDiscoveryCoverage(0, 0, 0, 0, 0))
        assertEquals(0, presentTierSummary(true, state.copy(status = zero), 0, AutoTierState.UNKNOWN).discovery?.eligible)
    }

    @Test
    fun mainWakeUpIsIndependentOfRecoveryAndNeverShowsNegativeTimes() {
        for (at in listOf(9_000L, 10_000L, 10_001L)) {
            val snapshot = status.copy(
                lastProbe = TierProbeResult(10_001, ProbeOutcome.OK),
                nextRecovery = 70_000,
                confirming = true,
                nextCheck = TierNextCheck(TierCheckKind.ACTIVE_CYCLE, at, TierWaitReason.CACHE_EXPIRY)
            )
            val summary = presentTierSummary(true, TierHistoryState(status = snapshot), 0, AutoTierState.UNKNOWN)
            assertEquals(R.string.diag_main_cycle, summary.plan?.kind)
            assertEquals(R.string.diag_wait_cache, summary.plan?.reason)
            assertEquals(if (at > 10_000) 1L else 0L, summary.plan?.delaySeconds)
            assertEquals(60L, summary.recoveryDelaySeconds)
            assertTrue(summary.confirming)
            assertEquals(0L, summary.probeAgeSeconds)
        }
    }

    @Test
    fun decisionUsesOnlyAttachedMeasurements() {
        val event = TierEvent(TierEventKind.FASTER, guid = "b", elapsed = 310)
        val entry = presentTierEvent(event.copy(decision = TierDecision("a", 840, 190, 620)))
        assertEquals(R.string.tier_faster, entry.title)
        assertEquals(TierChangeKind.FASTER, entry.changeKind)
        assertEquals("a", entry.previous)
        assertEquals(
            listOf(
                HistoryLine(R.string.diag_http, 190, 840),
                HistoryLine(R.string.diag_probe, 620),
                HistoryLine(R.string.diag_switch_time, 310)
            ),
            entry.lines
        )
        val legacy = presentTierEvent(event)
        assertNull(legacy.previous)
        assertEquals(listOf(HistoryLine(R.string.diag_switch_time, 310)), legacy.lines)
    }

    @Test
    fun distinguishesFailoverRecoveryFasterErrorRollbackAndLegacySwitch() {
        val failover = presentTierEvent(
            TierEvent(
                kind = TierEventKind.SWITCH,
                guid = "finland",
                elapsed = 240,
                decision = TierDecision("moscow", previousCheckMs = null, candidateDownloadMs = 580, recovery = false)
            )
        )
        assertEquals(R.string.diag_failover_switch, failover.title)
        assertEquals(TierChangeKind.FAILOVER, failover.changeKind)
        assertEquals(R.string.diag_reason_failover, failover.changeKind?.reasonRes)
        assertEquals("moscow", failover.previous)
        assertEquals(
            listOf(
                HistoryLine(R.string.diag_probe, 580),
                HistoryLine(R.string.diag_switch_time, 240)
            ),
            failover.lines
        )

        val recovery = presentTierEvent(
            TierEvent(
                kind = TierEventKind.SWITCH,
                guid = "moscow",
                elapsed = 190,
                decision = TierDecision("finland", previousCheckMs = 400, candidateCheckMs = 110, candidateDownloadMs = 320, recovery = true)
            )
        )
        assertEquals(R.string.diag_returned, recovery.title)
        assertEquals(TierChangeKind.RECOVERY, recovery.changeKind)
        assertEquals(R.string.diag_reason_recovery, recovery.changeKind?.reasonRes)

        val faster = presentTierEvent(
            TierEvent(
                kind = TierEventKind.FASTER,
                guid = "finland",
                decision = TierDecision("moscow", previousCheckMs = 900, candidateCheckMs = 210)
            )
        )
        assertEquals(R.string.tier_faster, faster.title)
        assertEquals(TierChangeKind.FASTER, faster.changeKind)
        assertEquals(R.string.diag_reason_faster, faster.changeKind?.reasonRes)

        val failed = presentTierEvent(
            TierEvent(
                kind = TierEventKind.SWITCH_FAILED,
                guid = "finland",
                elapsed = 17,
                outcome = ProbeOutcome.ERROR,
                decision = TierDecision("moscow", previousCheckMs = 510, candidateCheckMs = null, candidateDownloadMs = -1, recovery = true)
            )
        )
        assertEquals(R.string.diag_failed, failed.title)
        assertEquals(TierChangeKind.SWITCH_FAILED, failed.changeKind)
        assertEquals(R.string.diag_reason_failed, failed.changeKind?.reasonRes)
        assertEquals(
            listOf(
                HistoryLine(R.string.diag_previous_http, 510),
                HistoryLine(R.string.diag_switch_time, 17)
            ),
            failed.lines
        )

        val rollback = presentTierEvent(
            TierEvent(
                kind = TierEventKind.ROLLBACK,
                guid = "moscow",
                elapsed = -1
            )
        )
        assertEquals(R.string.diag_restored, rollback.title)
        assertEquals(TierChangeKind.ROLLBACK, rollback.changeKind)
        assertEquals(R.string.diag_reason_rollback, rollback.changeKind?.reasonRes)
        assertNull(rollback.previous)
        assertEquals(emptyList<HistoryLine>(), rollback.lines)

        val legacySwitch = presentTierEvent(TierEvent(TierEventKind.SWITCH, guid = "finland"))
        assertEquals(R.string.diag_switch, legacySwitch.title)
        assertEquals(TierChangeKind.SWITCH_LEGACY, legacySwitch.changeKind)
        assertEquals(R.string.diag_reason_unknown, legacySwitch.changeKind?.reasonRes)
        assertNull(legacySwitch.previous)
        assertEquals(emptyList<HistoryLine>(), legacySwitch.lines)
    }

    @Test
    fun latestChangeSeparatesNetworkIntervalFromProfileApplication() {
        val start = 12_344_000L // 03:25:44
        val network = TierEvent(TierEventKind.NETWORK, time = start)
        val failover = TierEvent(
            TierEventKind.SWITCH, time = start + 5_000, guid = "backup", elapsed = 145,
            decision = TierDecision("primary", candidateDownloadMs = 161)
        )
        val first = listOf(
            failover,
            TierEvent(TierEventKind.SEARCH, time = start + 4_000),
            TierEvent(TierEventKind.CHECK, time = start + 3_900, outcome = ProbeOutcome.TIMEOUT),
            network
        )
        val backup = requireNotNull(findLatestTierChange(first))
        assertEquals(R.string.diag_latest_failover, backup.entry.title)
        assertEquals(5_000L, backup.networkToSwitchMs)
        assertEquals(
            listOf(HistoryLine(R.string.diag_probe, 161), HistoryLine(R.string.diag_profile_apply, 145)),
            backup.entry.lines
        )
        val recovery = TierEvent(
            TierEventKind.SWITCH, time = start + 27_000, guid = "primary", elapsed = 279,
            decision = TierDecision("backup", 53, 64, 121, recovery = true)
        )
        val history = listOf(
            TierEvent(TierEventKind.CHECK, time = start + 30_000, elapsed = 99),
            recovery,
            TierEvent(TierEventKind.RECOVERY, time = start + 15_000),
            network.copy(time = start + 13_000)
        ) + first
        val returned = requireNotNull(findLatestTierChange(history))
        assertEquals(R.string.diag_latest_recovery, returned.entry.title)
        assertEquals(14_000L, returned.networkToSwitchMs)
        assertEquals(
            listOf(
                HistoryLine(R.string.diag_previous_http, 53),
                HistoryLine(R.string.diag_candidate_http, 64),
                HistoryLine(R.string.diag_probe, 121),
                HistoryLine(R.string.diag_profile_apply, 279)
            ),
            returned.entry.lines
        )
        val precise = listOf(failover.copy(time = start + 5_123), network.copy(time = start + 467))
        assertEquals(4_656L, findLatestTierChange(precise)?.networkToSwitchMs)
    }

    @Test
    fun networkIntervalRequiresAnUnbrokenFirstSwitch() {
        val change = TierEvent(TierEventKind.SWITCH, time = 6_000, guid = "b", decision = TierDecision("a"))
        val network = TierEvent(TierEventKind.NETWORK, time = 1_000)
        for (kind in listOf(
            TierEventKind.OFFLINE, TierEventKind.SWITCH_FAILED, TierEventKind.ROLLBACK,
            TierEventKind.SWITCH, TierEventKind.FASTER
        )) {
            val earlier = change.copy(kind = kind, time = 3_000)
            val latest = requireNotNull(findLatestTierChange(listOf(change, earlier, network)))
            assertEquals(change, latest.event)
            assertNull(latest.networkToSwitchMs, kind.name)
        }
        for (history in listOf(
            listOf(change),
            listOf(change.copy(decision = null), network),
            listOf(change, network.copy(time = 0)),
            listOf(change, network.copy(time = change.time)),
            listOf(change, network, network),
            listOf(change, network, TierEvent(TierEventKind.OFFLINE, time = network.time)),
            listOf(change, network, TierEvent(TierEventKind.OFFLINE, time = 2_000)),
            listOf(change, change.copy(kind = TierEventKind.ROLLBACK), network),
            listOf(change.copy(elapsed = 5_001), network),
            listOf(network.copy(time = 7_000), change)
        )) {
            assertNull(requireNotNull(findLatestTierChange(history)).networkToSwitchMs)
        }
        assertNull(findLatestTierChange(emptyList()))
    }

    @Test
    fun failedSwitchNeverGetsASuccessExplanationOrNetworkInterval() {
        val network = TierEvent(TierEventKind.NETWORK, time = 1_000)
        for (kind in listOf(TierEventKind.SWITCH_FAILED, TierEventKind.SWITCH, TierEventKind.FASTER)) {
            val failed = TierEvent(
                kind, time = 2_000, guid = "b", elapsed = 17, outcome = ProbeOutcome.ERROR,
                decision = TierDecision("a", recovery = true)
            )
            val latest = requireNotNull(findLatestTierChange(listOf(failed, network)))
            assertEquals(R.string.diag_failed, latest.entry.title)
            assertEquals(TierChangeKind.SWITCH_FAILED, latest.entry.changeKind)
            assertNull(latest.networkToSwitchMs)
        }
    }

    @Test
    fun optimizationRequiresEvidenceForLocalImprovementAndNeverUsesNetworkTime() {
        val network = TierEvent(TierEventKind.NETWORK, time = 1_000)
        val faster = TierEvent(TierEventKind.FASTER, time = 2_000, guid = "b", rank = 2)
        fun latest(before: Long?, after: Long): Int {
            val event = faster.copy(decision = TierDecision("a", before, after))
            val latest = requireNotNull(findLatestTierChange(listOf(event, network)))
            assertNull(latest.networkToSwitchMs)
            return latest.entry.title
        }
        assertEquals(R.string.diag_latest_local, latest(900, 210))
        assertEquals(R.string.diag_reason_faster, latest(3_000, 210))
        assertEquals(R.string.diag_latest_ranking, latest(null, 210))
        assertEquals(R.string.diag_latest_ranking, latest(190, 210))
        assertEquals(R.string.diag_latest_ranking, latest(900, -1))
    }

    @Test
    fun probesNeverBecomeSwitches() {
        val check = TierEvent(TierEventKind.CHECK, elapsed = 190)
        val checkEntry = presentTierEvent(check)
        assertNull(checkEntry.changeKind)
        assertEquals(listOf(HistoryLine(R.string.diag_http, 190)), checkEntry.lines)

        val downloadEntry = presentTierEvent(check.copy(kind = TierEventKind.DOWNLOAD))
        assertNull(downloadEntry.changeKind)
        assertEquals(listOf(HistoryLine(R.string.diag_probe, 190)), downloadEntry.lines)

        // Failed/timed-out probes with negative elapsed do not fabricate duration lines
        val failedCheck = presentTierEvent(TierEvent(TierEventKind.CHECK, elapsed = -2, outcome = ProbeOutcome.TIMEOUT))
        assertEquals(emptyList<HistoryLine>(), failedCheck.lines)
        val failedDownload = presentTierEvent(TierEvent(TierEventKind.DOWNLOAD, elapsed = -1, outcome = ProbeOutcome.ERROR))
        assertEquals(emptyList<HistoryLine>(), failedDownload.lines)

        // RECOVERY (step 1/2) is not a completed switch
        val recoveryStep = presentTierEvent(TierEvent(TierEventKind.RECOVERY))
        assertEquals(R.string.diag_recovery, recoveryStep.title)
        assertNull(recoveryStep.changeKind)
        assertEquals(emptyList<HistoryLine>(), recoveryStep.lines)

        // SWITCH_FAILED without decision keeps error kind and empty metrics
        val bareFailure = presentTierEvent(TierEvent(TierEventKind.SWITCH_FAILED, outcome = ProbeOutcome.ERROR))
        assertEquals(TierChangeKind.SWITCH_FAILED, bareFailure.changeKind)
        assertNull(bareFailure.previous)
        assertEquals(emptyList<HistoryLine>(), bareFailure.lines)
    }

    @Test
    fun yesterdayServerTestAndTodayFailoverStayDistinct() {
        val yesterday = 1_765_540_800_000L // 2025-12-12 12:00:00 UTC
        val today = yesterday + 86_400_000L

        val savedReport = ServerReport(
            listOf(
                ReportRow("moscow", "Moscow-Test", ServerAffiliationInfo(45L, yesterday, "HTTP", "OK", "run-old")),
                ReportRow("finland", "Finland-Test", ServerAffiliationInfo(130L, yesterday, "HTTP", "OK", "run-old")),
                ReportRow("backup", "Backup-Test", ServerAffiliationInfo())
            )
        )
        val summary = summarizeServerReport(savedReport, request = null)
        assertEquals(ReportSourceKind.SAVED, summary.source)
        assertEquals(2, summary.testedCount)
        assertEquals(3, summary.totalCount)
        assertEquals(listOf("HTTP"), summary.methods)
        assertFalse(summary.hasUnknownMethod)
        assertEquals(yesterday, summary.earliestTestedAt)
        assertEquals(yesterday, summary.latestTestedAt)
        assertFalse(summary.hasUnknownDate)

        val events = listOf(
            TierEvent(TierEventKind.CHECK, time = today + 60_000L, guid = "finland", elapsed = 115L),
            TierEvent(
                kind = TierEventKind.SWITCH,
                time = today,
                guid = "finland",
                groupId = "tier-2",
                rank = 2,
                elapsed = 290L,
                decision = TierDecision(
                    previousGuid = "moscow",
                    previousCheckMs = null,
                    candidateCheckMs = null,
                    candidateDownloadMs = 540L,
                    recovery = false
                )
            ),
            TierEvent(TierEventKind.CHECK, time = today - 5_000L, guid = "moscow", elapsed = -2L, outcome = ProbeOutcome.TIMEOUT)
        )
        val latest = findLatestTierChange(events)
        assertNotNull(latest)
        assertEquals(today, latest!!.event.time)
        assertEquals(TierChangeKind.FAILOVER, latest.entry.changeKind)
        assertEquals(
            EventRoute(ProfileLabel.Named("Moscow-Test"), ProfileLabel.Named("Finland-Test")),
            resolveEventRoute(
                latest.event,
                latest.entry,
                mapOf("moscow" to "Moscow-Test", "finland" to "Finland-Test")
            )
        )
        assertEquals(
            listOf(
                HistoryLine(R.string.diag_probe, 540L),
                HistoryLine(R.string.diag_profile_apply, 290L)
            ),
            latest.entry.lines
        )
    }

    @Test
    fun reportSummaryDistinguishesSourcesMethodsDatesAndMissingFields() {
        val day1 = 1_765_540_800_000L
        val day2 = day1 + 86_400_000L

        val temporaryRequest = MainTestRequests.Bulk("r1", "g1", reportOnly = true, filtered = false)
        val partialSavedRequest = MainTestRequests.Bulk("r2", "g1", reportOnly = false, filtered = true)
        val partialTempRequest = MainTestRequests.Bulk("r3", "g1", reportOnly = true, filtered = true)

        val mixedReport = ServerReport(
            listOf(
                ReportRow("s1", "Node-1", ServerAffiliationInfo(50L, day1, "TCP", "OK")),
                ReportRow("s2", "Node-2", ServerAffiliationInfo(90L, day2, "HTTP", "OK")),
                ReportRow("s3", "Node-3", ServerAffiliationInfo(120L, 0L, null, null)),
                ReportRow("s4", "Node-4", ServerAffiliationInfo())
            )
        )
        val tempSummary = summarizeServerReport(mixedReport, temporaryRequest)
        assertEquals(ReportSourceKind.TEMPORARY, tempSummary.source)
        assertEquals(3, tempSummary.testedCount)
        assertEquals(4, tempSummary.totalCount)
        assertEquals(listOf("HTTP", "TCP"), tempSummary.methods)
        assertTrue(tempSummary.hasUnknownMethod)
        assertEquals(day1, tempSummary.earliestTestedAt)
        assertEquals(day2, tempSummary.latestTestedAt)
        assertTrue(tempSummary.hasUnknownDate)

        assertEquals(ReportSourceKind.PARTIAL_SAVED, summarizeServerReport(mixedReport, partialSavedRequest).source)
        assertEquals(ReportSourceKind.PARTIAL_TEMPORARY, summarizeServerReport(mixedReport, partialTempRequest).source)

        val emptyReport = ServerReport(
            listOf(
                ReportRow("s1", "Node-1", ServerAffiliationInfo()),
                // Untested row (delay = 0, outcome = null) with leftover method/testedAt must not count as tested
                ReportRow("s2", "Node-2", ServerAffiliationInfo(0L, day1, "HTTP", null))
            )
        )
        val emptySummary = summarizeServerReport(emptyReport, null)
        assertEquals(0, emptySummary.testedCount)
        assertEquals(2, emptySummary.totalCount)
        assertEquals(emptyList<String>(), emptySummary.methods)
        assertNull(emptySummary.latestTestedAt)
        assertFalse(emptySummary.hasUnknownMethod)
        assertFalse(emptySummary.hasUnknownDate)
    }

    @Test
    fun initialTabOpensAutoTiersOnlyWhenReliablyActiveAndPreservesManualChoice() {
        val configured = listOf("tier-1", "tier-2")
        val emptyWithPositiveVersion = TierHistory(events = emptyList(), version = 999L)
        val emptyWithNegativeVersion = TierHistory(events = emptyList(), version = -42L)
        val offlineWithoutChecks = TierHistory(
            events = listOf(TierEvent(TierEventKind.OFFLINE, time = 1_000L)),
            version = 10L
        )
        val networkOnlyHistory = TierHistory(
            events = listOf(TierEvent(TierEventKind.NETWORK, time = 1_000L)),
            version = 11L
        )
        val activeHistory = TierHistory(
            events = listOf(TierEvent(TierEventKind.CHECK, time = 2_000L, guid = "moscow", elapsed = 120L)),
            version = 12L
        )
        assertFalse(hasAutoTierActivity(emptyWithPositiveVersion))
        assertFalse(hasAutoTierActivity(offlineWithoutChecks))
        assertFalse(hasAutoTierActivity(networkOnlyHistory))
        assertTrue(hasAutoTierActivity(activeHistory))
        assertTrue(hasAutoTierActivity(TierHistory(nextRecovery = 5_000L)))
        assertTrue(hasAutoTierActivity(TierHistory(confirming = true)))

        // VPN off -> INACTIVE, stays on SERVER_TESTS
        assertEquals(
            AutoTierState.INACTIVE,
            resolveAutoTierState(isRunning = false, activeGroupId = "tier-1", configuredGroupIds = configured, history = activeHistory)
        )
        // Settings disabled or active group removed without changing GUID -> INACTIVE even if older events remain
        assertEquals(
            AutoTierState.INACTIVE,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = emptyList(), history = activeHistory)
        )
        assertEquals(
            AutoTierState.INACTIVE,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = listOf("tier-2"), history = activeHistory)
        )
        // Pending settings load or unresolved active group -> UNKNOWN
        assertEquals(
            AutoTierState.UNKNOWN,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = null, history = activeHistory)
        )
        assertEquals(
            AutoTierState.UNKNOWN,
            resolveAutoTierState(isRunning = true, activeGroupId = "", configuredGroupIds = configured, history = activeHistory)
        )
        // Non-zero journal version alone (empty, Offline without checks, or Network only) -> UNKNOWN, never ACTIVE
        assertEquals(
            AutoTierState.UNKNOWN,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = emptyWithPositiveVersion)
        )
        assertEquals(
            AutoTierState.UNKNOWN,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = emptyWithNegativeVersion)
        )
        assertEquals(
            AutoTierState.UNKNOWN,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = offlineWithoutChecks)
        )
        assertEquals(
            AutoTierState.UNKNOWN,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = networkOnlyHistory)
        )
        // Actual auto-tier activity in configured group -> ACTIVE
        assertEquals(
            AutoTierState.ACTIVE,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = activeHistory)
        )
        assertEquals(
            AutoTierState.ACTIVE,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = TierHistory(nextRecovery = 5_000L))
        )
        assertEquals(
            AutoTierState.ACTIVE,
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = TierHistory(confirming = true))
        )

        // First entry opens AUTO_TIERS when ACTIVE
        val autoOpened = DiagnosticsTabState().applyInitialAutoTier(AutoTierState.ACTIVE)
        assertEquals(DiagnosticsTab.AUTO_TIERS, autoOpened.selected)
        assertTrue(autoOpened.initialResolved)

        // Empty journal with non-zero version or Offline without checks does NOT auto-open AUTO_TIERS
        val offlineState = DiagnosticsTabState().applyInitialAutoTier(
            resolveAutoTierState(isRunning = true, activeGroupId = "tier-1", configuredGroupIds = configured, history = offlineWithoutChecks)
        )
        assertEquals(DiagnosticsTab.SERVER_TESTS, offlineState.selected)
        assertFalse(offlineState.initialResolved)

        // Manual switch to SERVER_TESTS is never reset on subsequent refreshes
        val manual = autoOpened.select(DiagnosticsTab.SERVER_TESTS)
        assertEquals(DiagnosticsTab.SERVER_TESTS, manual.selected)
        assertEquals(manual, manual.applyInitialAutoTier(AutoTierState.ACTIVE))
        assertEquals(manual, manual.applyInitialAutoTier(AutoTierState.INACTIVE))

        // Manual choice before ACTIVE arrives is respected
        val earlyManual = DiagnosticsTabState().select(DiagnosticsTab.SERVER_TESTS)
        assertEquals(DiagnosticsTab.SERVER_TESTS, earlyManual.applyInitialAutoTier(AutoTierState.ACTIVE).selected)

        // Initial wait timeout prevents late jump while reading SERVER_TESTS
        val timedOut = DiagnosticsTabState().applyInitialAutoTier(AutoTierState.UNKNOWN).finishInitialWait()
        assertEquals(DiagnosticsTab.SERVER_TESTS, timedOut.applyInitialAutoTier(AutoTierState.ACTIVE).selected)

        // Manual switch to AUTO_TIERS while VPN is off stays on AUTO_TIERS
        val vpnOffManual = DiagnosticsTabState()
            .applyInitialAutoTier(AutoTierState.INACTIVE)
            .select(DiagnosticsTab.AUTO_TIERS)
        assertEquals(DiagnosticsTab.AUTO_TIERS, vpnOffManual.applyInitialAutoTier(AutoTierState.INACTIVE).selected)
    }

    @Test
    fun rollbackAndLegacyJournalDoNotGuessAdjacentEventsOrMissingNames() {
        val t = 1_765_600_000_000L
        // TierJournal returns newest first: ROLLBACK emitted immediately after SWITCH_FAILED at same ms
        val events = listOf(
            TierEvent(TierEventKind.ROLLBACK, time = t, guid = "moscow", groupId = "tier-1", rank = 1),
            TierEvent(
                kind = TierEventKind.SWITCH_FAILED,
                time = t,
                guid = "finland",
                groupId = "tier-2",
                rank = 2,
                elapsed = 50L,
                outcome = ProbeOutcome.ERROR,
                decision = TierDecision("moscow", previousCheckMs = 300L)
            )
        )
        val latest = findLatestTierChange(events)
        assertNotNull(latest)
        assertEquals(TierEventKind.ROLLBACK, latest!!.event.kind)
        assertEquals(TierChangeKind.ROLLBACK, latest.entry.changeKind)
        assertNull(latest.entry.previous)
        assertEquals(emptyList<HistoryLine>(), latest.entry.lines)

        // Deleted / blank profile names (key present in loaded map) resolve cleanly to Missing
        val switchEvent = TierEvent(TierEventKind.SWITCH, guid = "deleted-target", decision = TierDecision("deleted-source"))
        val switchEntry = presentTierEvent(switchEvent)
        val missingRoute = resolveEventRoute(
            event = switchEvent,
            entry = switchEntry,
            names = mapOf("deleted-source" to "", "deleted-target" to "   ")
        )
        assertEquals(EventRoute(ProfileLabel.Missing, ProfileLabel.Missing), missingRoute)

        // Before eventNames loads (keys absent from map), avoid flashing Missing
        assertEquals(EventRoute(null, null), resolveEventRoute(switchEvent, switchEntry, emptyMap()))

        val blankGuidRoute = resolveEventRoute(
            event = TierEvent(TierEventKind.SWITCH, guid = "", decision = TierDecision("   ")),
            entry = presentTierEvent(TierEvent(TierEventKind.SWITCH, guid = "", decision = TierDecision("   "))),
            names = emptyMap()
        )
        assertEquals(EventRoute(null, null), blankGuidRoute)

        // Journal with only non-change events has no latest change
        assertNull(
            findLatestTierChange(
                listOf(
                    TierEvent(TierEventKind.NETWORK, time = t),
                    TierEvent(TierEventKind.SEARCH, time = t + 1),
                    TierEvent(TierEventKind.CHECK, time = t + 2, guid = "moscow", elapsed = 120L),
                    TierEvent(TierEventKind.RECOVERY, time = t + 3)
                )
            )
        )

        // Old journal with zero timestamps and null decision never crashes and picks legacy switch cleanly
        val oldJournal = listOf(
            TierEvent(TierEventKind.CHECK, time = 0L, guid = "moscow", elapsed = 100L),
            TierEvent(TierEventKind.SWITCH, time = 0L, guid = "finland", decision = null)
        )
        val oldLatest = findLatestTierChange(oldJournal)
        assertNotNull(oldLatest)
        assertEquals(TierChangeKind.SWITCH_LEGACY, oldLatest!!.entry.changeKind)
        assertEquals(0L, oldLatest.event.time)
        assertEquals(emptyList<HistoryLine>(), oldLatest.entry.lines)
    }
}
