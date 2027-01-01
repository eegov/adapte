package com.v2ray.ang.ui.mobile.main.component

import com.v2ray.ang.dto.TierEvent
import com.v2ray.ang.dto.TierEventKind
import com.v2ray.ang.dto.TrafficStatsSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrafficTabStateTest {

    @Test
    fun recentTrafficFailoverChangesReturnsAtMostTwoNewestServerChanges() {
        val events = listOf(
            TierEvent(TierEventKind.CHECK, time = 7_000, guid = "srv-3"),
            TierEvent(TierEventKind.RECOVERY, time = 6_000, guid = "srv-1"),
            TierEvent(TierEventKind.FASTER, time = 5_000, guid = "srv-1"),
            TierEvent(TierEventKind.NETWORK, time = 4_000),
            TierEvent(TierEventKind.SWITCH, time = 3_000, guid = "srv-2"),
            TierEvent(TierEventKind.CHECK, time = 2_000, guid = "srv-1"),
            TierEvent(TierEventKind.ROLLBACK, time = 1_000, guid = "srv-1"),
        )

        val recent = recentTrafficFailoverChanges(events)
        assertEquals(2, recent.size)
        assertEquals(TierEventKind.FASTER, recent[0].presented.event.kind)
        assertEquals(5_000L, recent[0].presented.event.time)
        assertEquals(TierEventKind.SWITCH, recent[1].presented.event.kind)
        assertEquals(3_000L, recent[1].presented.event.time)
    }

    @Test
    fun recentTrafficFailoverChangesIsEmptyWhenOnlyChecksOccurred() {
        val events = listOf(
            TierEvent(TierEventKind.CHECK, time = 2_000, guid = "srv-1"),
            TierEvent(TierEventKind.NETWORK, time = 1_000),
        )
        assertTrue(recentTrafficFailoverChanges(events).isEmpty())
    }

    @Test
    fun trafficSnapshotSessionTotalsSumDownloadAndUploadPerChannel() {
        val snapshot = TrafficStatsSnapshot(
            proxyDownBps = 12_500,
            proxyUpBps = 3_100,
            directDownBps = 4_000,
            directUpBps = 500,
            sessionProxyDownBytes = 100_000,
            sessionProxyUpBytes = 25_000,
            sessionDirectDownBytes = 40_000,
            sessionDirectUpBytes = 10_000,
        )
        assertEquals(125_000L, snapshot.sessionProxyTotalBytes)
        assertEquals(50_000L, snapshot.sessionDirectTotalBytes)
    }

    @Test
    fun shouldApplySettingsOnTabSwitchTriggersOnlyWhenLeavingSettingsTab() {
        assertTrue(shouldApplySettingsOnTabSwitch(MainTab.SETTINGS, MainTab.SERVERS))
        assertTrue(shouldApplySettingsOnTabSwitch(MainTab.SETTINGS, MainTab.TRAFFIC))
        assertFalse(shouldApplySettingsOnTabSwitch(MainTab.SETTINGS, MainTab.SETTINGS))
        assertFalse(shouldApplySettingsOnTabSwitch(MainTab.SERVERS, MainTab.SETTINGS))
        assertFalse(shouldApplySettingsOnTabSwitch(MainTab.SERVERS, MainTab.TRAFFIC))
        assertFalse(shouldApplySettingsOnTabSwitch(MainTab.TRAFFIC, MainTab.SERVERS))
    }

    @Test
    fun resolveSortBarPingStateFollowsReorderTestingAndServerCount() {
        assertEquals(
            SortBarPingState.HIDDEN,
            resolveSortBarPingState(reordering = true, hasServers = true, isTestingGroup = false),
        )
        assertEquals(
            SortBarPingState.HIDDEN,
            resolveSortBarPingState(reordering = true, hasServers = true, isTestingGroup = true),
        )
        assertEquals(
            SortBarPingState.TESTING,
            resolveSortBarPingState(reordering = false, hasServers = false, isTestingGroup = true),
        )
        assertEquals(
            SortBarPingState.IDLE,
            resolveSortBarPingState(reordering = false, hasServers = true, isTestingGroup = false),
        )
        assertEquals(
            SortBarPingState.DISABLED,
            resolveSortBarPingState(reordering = false, hasServers = false, isTestingGroup = false),
        )
    }
}
