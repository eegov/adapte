package com.v2ray.ang.vm

import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.dto.RunningProfile
import com.v2ray.ang.ui.mobile.main.ActiveProfile
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.component.showsServer
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AutoFollowTest {
    @Test
    fun latestSwitchWhenIntermediateTabHasNotSettled() {
        val pending = followDestination(false, "a", "a", "b", "")
        assertEquals("b", pending)
        // B is confirmed, but its tab has not settled. C supersedes the pending request.
        assertEquals("c", followDestination(false, "a", "b", "c", "", continuing = pending != null))
    }

    @Test
    fun returnBeforeIntermediateProfileHasLoaded() {
        // updateRunningState installs an ActiveProfile with an empty group until lookup finishes.
        assertEquals("a", followDestination(false, "a", "", "a", "", continuing = true))
    }

    @Test
    fun onlyAVisibleConfirmedChangeStartsFollowing() {
        val selected = MainUiState(selectedGuid = "a", selectedGroupId = "g")
        val next = RunningProfile("b", autoSwitch = true)
        assertNull(selected.followOrigin(next, visible = true, browsing = false))
        val active = ActiveProfile("a", groupId = "g")
        val state = selected.copy(activeProfile = active)
        assertEquals(active, state.followOrigin(next, visible = true, browsing = false))
        assertNull(state.followOrigin(next, visible = false, browsing = false))
        assertNull(state.followOrigin(next, visible = true, browsing = true))
        assertNull(state.followOrigin(RunningProfile("b"), visible = true, browsing = false))
        assertNull(state.followOrigin(next.copy(guid = "a"), visible = true, browsing = false))
        val pending = state.copy(activeProfile = ActiveProfile("b"), following = true)
        assertNull(pending.followOrigin(next, visible = true, browsing = false))
        assertEquals("b", pending.followOrigin(next.copy(guid = "c"), true, false)?.guid)
    }

    @Test
    fun recreationKeepsPendingTargetButAnOldAcknowledgementCannotConsumeAReturn() {
        val first = LocateTarget("g", "a", automatic = true)
        val state = MainUiState(selectedGroupId = "g", activeProfile = ActiveProfile("a"), locateTarget = first)
        assertTrue(state.copy().showsTarget(first))
        assertFalse(state.copy(selectedGroupId = "other").showsTarget(first))
        assertFalse(state.copy(activeProfile = ActiveProfile("b")).showsTarget(first))
        assertFalse(state.copy(locateTarget = first.copy()).showsTarget(first))
        assertFalse(state.copy(locateTarget = null).showsTarget(first))
    }

    @Test
    fun manualActionsAndFirstSnapshotOverrideContinuation() {
        assertNull(followDestination(true, "a", "b", "c", "", continuing = true))
        assertNull(followDestination(false, "a", "b", "c", "filter", continuing = true))
        assertNull(followDestination(false, "a", null, "c", "", continuing = true))
        assertEquals("", followDestination(false, "", "", "c", "", continuing = true))
    }

    @Test
    fun listAndGridRequireTheRightKeyAboveTheFloatingBar() {
        assertFalse(showsServer("old", "new", 0, 100, 200))
        assertFalse(showsServer("new", "new", 130, 100, 200))
        assertFalse(showsServer("new", "new", 0, 0, 0))
        assertTrue(showsServer("new", "new", 10, 100, 200))
        assertTrue(showsServer("new", "new", 0, 300, 200))
    }

    @Test
    fun onlyExplicitStartMovesFromUnrelatedTab() {
        assertEquals("b", followDestination(false, "x", null, "b", "", localStart = true))
        assertEquals("b", followDestination(false, "", null, "b", "", localStart = true))
        assertNull(followDestination(false, "x", null, "b", "query", localStart = true))
        assertNull(followDestination(true, "x", null, "b", "", localStart = true))
        assertNull(followDestination(false, "x", null, "b", ""))
    }

    @Test
    fun onlyFollowFromPreviousGroupOrAllWhenIdle() {
        assertEquals("b", followDestination(false, "a", "a", "b", ""))
        assertEquals("a", followDestination(false, "a", "a", "a", ""))
        assertEquals("", followDestination(false, "", "a", "b", ""))
        assertNull(followDestination(true, "a", "a", "b", ""))
        assertNull(followDestination(false, "c", "a", "b", ""))
        assertNull(followDestination(false, "a", "a", "b", "search"))
        assertNull(followDestination(false, "", null, "b", ""))
    }
}
