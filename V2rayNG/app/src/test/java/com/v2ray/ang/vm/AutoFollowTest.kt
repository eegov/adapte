package com.v2ray.ang.vm

import com.v2ray.ang.AppConfig
import com.v2ray.ang.ForegroundReturnTracker
import com.v2ray.ang.R
import com.v2ray.ang.core.LauncherManager
import com.v2ray.ang.dto.GroupMapItem
import com.v2ray.ang.dto.LocateTarget
import com.v2ray.ang.ui.mobile.main.ActiveProfile
import com.v2ray.ang.ui.mobile.main.MainUiState
import com.v2ray.ang.ui.mobile.main.component.showsServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutoFollowTest {
    private val groups = listOf(
        GroupMapItem("", "All"),
        GroupMapItem(AppConfig.DEFAULT_SUBSCRIPTION_ID, "Default"),
        GroupMapItem("grp-a", "Group A"),
        GroupMapItem("grp-b", "Group B"),
    )

    private fun runningState(
        selectedGroupId: String = "grp-a",
        activeProfile: ActiveProfile? = ActiveProfile("srv-1", "Server 1", "grp-b"),
        searchQuery: String = "",
        groupList: List<GroupMapItem> = groups,
    ) = MainUiState(
        groups = groupList,
        selectedGroupId = selectedGroupId,
        activeProfile = activeProfile,
        isRunning = true,
        searchQuery = searchQuery,
    )

    @Test
    fun autoSwitchAndManualStartWhileScreenIsOpenDoNotMoveList() {
        val reveal = ActiveServerReveal()
        reveal.onAppOpened()
        assertTrue(reveal.onServiceRunning(started = false, autoSwitch = false))
        assertEquals(
            LocateTarget("grp-b", "srv-1", automatic = true),
            reveal.consumeTarget(runningState(), screenVisible = true)
        )

        // Subsequent auto-switch and snapshot broadcasts while open do not move the list.
        assertFalse(reveal.onServiceRunning(started = false, autoSwitch = true))
        assertFalse(reveal.onServiceRunning(started = false, autoSwitch = false))
        assertNull(
            reveal.consumeTarget(
                runningState(activeProfile = ActiveProfile("srv-2", "Server 2", "grp-a")),
                screenVisible = true
            )
        )

        // Cold start with VPN stopped, then starting VPN from main screen and later auto-switching.
        val startedFromMain = ActiveServerReveal()
        startedFromMain.onAppOpened()
        startedFromMain.cancel() // MainActivity.startV2Ray / touch cancels any pending open reveal
        assertFalse(startedFromMain.onServiceRunning(started = true, autoSwitch = false))
        assertNull(startedFromMain.consumeTarget(runningState(), screenVisible = true))
        assertFalse(startedFromMain.onServiceRunning(started = false, autoSwitch = true))
        assertNull(
            startedFromMain.consumeTarget(
                runningState(activeProfile = ActiveProfile("srv-2", "Server 2", "grp-a")),
                screenVisible = true
            )
        )

        // Even without touch (e.g. Quick Settings tile while main screen stays open), started=true does not move.
        val startedExternalWhileOpen = ActiveServerReveal()
        startedExternalWhileOpen.onAppOpened()
        assertFalse(startedExternalWhileOpen.onServiceRunning(started = true, autoSwitch = false))
        assertNull(startedExternalWhileOpen.consumeTarget(runningState(), screenVisible = true))
        assertFalse(startedExternalWhileOpen.onServiceRunning(started = false, autoSwitch = true))
        assertNull(startedExternalWhileOpen.consumeTarget(runningState(), screenVisible = true))
    }

    @Test
    fun coldStartAndBackgroundReturnRevealActiveServerOnce() {
        val tracker = ForegroundReturnTracker()
        val reveal = ActiveServerReveal()

        // Cold start with VPN running reveals the active server's group once, even from "All".
        assertTrue(tracker.onActivityStarted(isMain = true))
        assertTrue(tracker.consumeMainReveal())
        assertFalse(tracker.consumeMainReveal())
        reveal.onAppOpened()
        assertNull(reveal.consumeTarget(MainUiState(groups = groups), screenVisible = true))
        assertTrue(reveal.onServiceRunning(started = false, autoSwitch = false))
        assertEquals(
            LocateTarget("grp-b", "srv-1", automatic = true),
            reveal.consumeTarget(runningState(selectedGroupId = ""), screenVisible = true)
        )
        assertNull(reveal.consumeTarget(runningState(selectedGroupId = ""), screenVisible = true))

        // Return from background with VPN running (including deferred broadcasts from App Freezer).
        tracker.onActivityStopped(isChangingConfigurations = false)
        reveal.cancel()
        assertTrue(tracker.onActivityStarted(isMain = true))
        assertTrue(tracker.consumeMainReveal())
        reveal.onAppOpened()
        // Deferred auto-switch / start broadcasts from frozen background do not trigger premature jump.
        assertFalse(reveal.onServiceRunning(started = true, autoSwitch = false))
        assertFalse(reveal.onServiceRunning(started = false, autoSwitch = true))
        assertNull(reveal.consumeTarget(runningState(), screenVisible = true))
        // Fresh MSG_REGISTER_CLIENT snapshot reveals the current active server once.
        assertTrue(reveal.onServiceRunning(started = false, autoSwitch = false))
        val afterReturn = runningState(
            selectedGroupId = "grp-a",
            activeProfile = ActiveProfile("srv-2", "Server 2", "grp-b")
        )
        assertEquals(
            LocateTarget("grp-b", "srv-2", automatic = true),
            reveal.consumeTarget(afterReturn, screenVisible = true)
        )
        assertNull(reveal.consumeTarget(afterReturn, screenVisible = true))

        // Return from background when VPN is stopped receives MSG_STATE_NOT_RUNNING and stays idle.
        tracker.onActivityStopped(isChangingConfigurations = false)
        reveal.cancel()
        assertTrue(tracker.onActivityStarted(isMain = true))
        assertTrue(tracker.consumeMainReveal())
        reveal.onAppOpened()
        reveal.onServiceStopped()
        assertNull(reveal.consumeTarget(runningState(), screenVisible = true))
    }

    @Test
    fun internalScreenReturnAndRotationDoNotMoveList() {
        val tracker = ForegroundReturnTracker()
        assertTrue(tracker.onActivityStarted(isMain = true))

        // Rotation before consumeMainReveal preserves the initial cold-start reveal once.
        tracker.onActivityStopped(isChangingConfigurations = true)
        assertTrue(tracker.onActivityStarted(isMain = true))
        assertTrue(tracker.consumeMainReveal())
        assertFalse(tracker.consumeMainReveal())

        // Screen rotation on MainActivity after reveal has been consumed does not re-arm it.
        tracker.onActivityStopped(isChangingConfigurations = true)
        assertFalse(tracker.onActivityStarted(isMain = true))
        assertFalse(tracker.consumeMainReveal())

        // Navigate to internal activity (e.g. Settings or profile editor) and back.
        assertFalse(tracker.onActivityStarted(isMain = false))
        tracker.onActivityStopped(isChangingConfigurations = false) // MainActivity stopped
        assertFalse(tracker.onActivityStarted(isMain = true))       // MainActivity restarted
        assertFalse(tracker.consumeMainReveal())
        tracker.onActivityStopped(isChangingConfigurations = false) // SettingsActivity stopped

        // Background while on internal activity, resume internal activity, then back to MainActivity.
        assertFalse(tracker.onActivityStarted(isMain = false))
        tracker.onActivityStopped(isChangingConfigurations = false) // MainActivity stopped
        tracker.onActivityStopped(isChangingConfigurations = false) // SettingsActivity stopped -> background
        assertFalse(tracker.onActivityStarted(isMain = false))      // SettingsActivity resumed from background
        assertFalse(tracker.consumeMainReveal())
        assertFalse(tracker.onActivityStarted(isMain = true))       // Back to MainActivity
        assertFalse(tracker.consumeMainReveal())
        tracker.onActivityStopped(isChangingConfigurations = false) // SettingsActivity stopped

        // Rotation on MainActivity followed by real backgrounding still triggers on next return.
        tracker.onActivityStopped(isChangingConfigurations = true)
        assertFalse(tracker.onActivityStarted(isMain = true))
        tracker.onActivityStopped(isChangingConfigurations = false)
        assertTrue(tracker.onActivityStarted(isMain = true))
        assertTrue(tracker.consumeMainReveal())
    }

    @Test
    fun touchOrSearchBeforeCompletionCancelsReveal() {
        // Touch cancels while waiting for snapshot or profile load.
        val touched = ActiveServerReveal()
        touched.onAppOpened()
        assertTrue(touched.onServiceRunning(started = false, autoSwitch = false))
        assertNull(touched.consumeTarget(runningState(activeProfile = ActiveProfile("srv-1")), screenVisible = true))
        touched.cancel()
        assertNull(touched.consumeTarget(runningState(), screenVisible = true))

        // Touch before snapshot arrives prevents later snapshot from arming READY.
        val touchedEarly = ActiveServerReveal()
        touchedEarly.onAppOpened()
        touchedEarly.cancel()
        assertFalse(touchedEarly.onServiceRunning(started = false, autoSwitch = false))
        assertNull(touchedEarly.consumeTarget(runningState(), screenVisible = true))

        // Active search query cancels reveal and keeps it cancelled after clearing search.
        val searched = ActiveServerReveal()
        searched.onAppOpened()
        assertTrue(searched.onServiceRunning(started = false, autoSwitch = false))
        assertNull(searched.consumeTarget(runningState(searchQuery = "eu"), screenVisible = true))
        assertNull(searched.consumeTarget(runningState(searchQuery = ""), screenVisible = true))
    }

    @Test
    fun profileLoadedAfterServiceEventStillRevealsOnce() {
        val reveal = ActiveServerReveal()
        reveal.onAppOpened()
        assertTrue(reveal.onServiceRunning(started = false, autoSwitch = false))

        // Service reported GUID, but ProfileItem has not loaded yet (groupId is empty).
        val unresolved = runningState(activeProfile = ActiveProfile("srv-1"))
        assertNull(reveal.consumeTarget(unresolved, screenVisible = true))

        // Profile loaded before groups list finished loading.
        val profileReadyNoGroups = runningState(
            activeProfile = ActiveProfile("srv-1", "Server 1", AppConfig.DEFAULT_SUBSCRIPTION_ID),
            groupList = emptyList()
        )
        assertNull(reveal.consumeTarget(profileReadyNoGroups, screenVisible = true))

        // Groups and profile are both ready -> reveals once.
        val ready = profileReadyNoGroups.copy(groups = groups)
        assertEquals(
            LocateTarget(AppConfig.DEFAULT_SUBSCRIPTION_ID, "srv-1", automatic = true),
            reveal.consumeTarget(ready, screenVisible = true)
        )
        assertNull(reveal.consumeTarget(ready, screenVisible = true))

        // Missing profile cancels pending reveal without throwing or looping.
        val missing = ActiveServerReveal()
        missing.onAppOpened()
        assertTrue(missing.onServiceRunning(started = false, autoSwitch = false))
        assertNull(
            missing.consumeTarget(
                runningState(activeProfile = ActiveProfile("gone", missing = true)),
                screenVisible = true
            )
        )
        assertNull(missing.consumeTarget(runningState(), screenVisible = true))

        // Active profile pointing to a deleted subscription cancels reveal cleanly.
        val removedGroup = ActiveServerReveal()
        removedGroup.onAppOpened()
        assertTrue(removedGroup.onServiceRunning(started = false, autoSwitch = false))
        assertNull(
            removedGroup.consumeTarget(
                runningState(activeProfile = ActiveProfile("srv-3", "Orphan", "deleted-sub")),
                screenVisible = true
            )
        )
        assertNull(removedGroup.consumeTarget(runningState(), screenVisible = true))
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
    fun listAndGridRequireTheRightKeyAboveTheFloatingBar() {
        assertFalse(showsServer("old", "new", 0, 100, 200))
        assertFalse(showsServer("new", "new", 130, 100, 200))
        assertFalse(showsServer("new", "new", 0, 0, 0))
        assertTrue(showsServer("new", "new", 10, 100, 200))
        assertTrue(showsServer("new", "new", 0, 300, 200))
    }

    @Test
    fun startToastSuppressedOnlyForQuietMainStartWhileKeepingProxySharingWarning() {
        assertNull(LauncherManager.startToastResId(proxySharing = false, showStartToast = false))
        assertEquals(
            R.string.toast_warning_pref_proxysharing_short,
            LauncherManager.startToastResId(proxySharing = true, showStartToast = false)
        )
        assertEquals(
            R.string.toast_services_start,
            LauncherManager.startToastResId(proxySharing = false, showStartToast = true)
        )
        assertEquals(
            R.string.toast_warning_pref_proxysharing_short,
            LauncherManager.startToastResId(proxySharing = true, showStartToast = true)
        )
    }
}
