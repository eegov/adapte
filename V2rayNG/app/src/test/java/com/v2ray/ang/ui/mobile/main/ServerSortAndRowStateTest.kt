package com.v2ray.ang.ui.mobile.main

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.main.component.MOBILE_LIST_MENU_ACTIONS
import com.v2ray.ang.ui.mobile.main.component.MainMoreMenuAction
import com.v2ray.ang.ui.mobile.main.component.ServerRowState
import com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel
import com.v2ray.ang.ui.mobile.main.component.resolveServerRowState
import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServerSortAndRowStateTest {
    private val profile = ProfileItem(configType = EConfigType.VLESS)

    private fun row(
        guid: String,
        remarks: String,
        delay: Long = 0L,
        flagCode: String? = null,
    ) = ServerRowUiModel(
        guid = guid,
        profile = profile,
        remarks = remarks,
        statistics = "",
        typeDescription = "VLESS",
        testDelayMillis = delay,
        subscriptionBadge = "",
        flagCode = flagCode,
    )

    @Test
    fun defaultSortPreservesInputOrderEvenWhenReversed() {
        val rows = listOf(row("c", "C", 200), row("a", "A", 40), row("b", "B", 100))
        assertEquals(listOf("c", "a", "b"), sortServerRows(rows, ServerSortMode.DEFAULT, reversed = false).map { it.guid })
        assertEquals(listOf("c", "a", "b"), sortServerRows(rows, ServerSortMode.DEFAULT, reversed = true).map { it.guid })
    }

    @Test
    fun latencySortOrdersPositiveAndKeepsUntestedAndFailedLast() {
        val rows = listOf(
            row("dead", "Dead", -1L),
            row("slow", "Slow", 310L),
            row("untested", "Untested", 0L),
            row("fast", "Fast", 42L),
            row("mid", "Mid", 120L),
        )
        assertEquals(
            listOf("fast", "mid", "slow", "untested", "dead"),
            sortServerRows(rows, ServerSortMode.LATENCY, reversed = false, Locale.US).map { it.guid },
        )
        assertEquals(
            listOf("slow", "mid", "fast", "untested", "dead"),
            sortServerRows(rows, ServerSortMode.LATENCY, reversed = true, Locale.US).map { it.guid },
        )
    }

    @Test
    fun nameSortIgnoresLeadingFlagEmojiAndSupportsReverse() {
        val de = "\uD83C\uDDE9\uD83C\uDDEA"
        val fi = "\uD83C\uDDEB\uD83C\uDDEE"
        val rows = listOf(
            row("h", "$fi Helsinki", flagCode = "FI"),
            row("b", "$de Berlin", flagCode = "DE"),
            row("a", "Amsterdam", flagCode = "NL"),
        )
        assertEquals(
            listOf("a", "b", "h"),
            sortServerRows(rows, ServerSortMode.NAME, reversed = false, Locale.US).map { it.guid },
        )
        assertEquals(
            listOf("h", "b", "a"),
            sortServerRows(rows, ServerSortMode.NAME, reversed = true, Locale.US).map { it.guid },
        )
    }

    @Test
    fun countrySortGroupsByLocalizedCountryNameAndPutsUnknownLast() {
        val ru = Locale.forLanguageTag("ru")
        // In Russian: Германия < Нидерланды < Финляндия
        val rows = listOf(
            row("none", "Custom VPS", flagCode = null),
            row("fi1", "Хельсинки", flagCode = "FI"),
            row("de2", "Франкфурт", flagCode = "DE"),
            row("nl1", "Амстердам", flagCode = "NL"),
            row("de1", "Eegovless", flagCode = "DE"),
        )
        val sortedRu = sortServerRows(rows, ServerSortMode.COUNTRY, reversed = false, locale = ru)
        // Both German servers are grouped together at the start despite different name initials!
        assertEquals(listOf("de1", "de2", "nl1", "fi1", "none"), sortedRu.map { it.guid })

        val reversedRu = sortServerRows(rows, ServerSortMode.COUNTRY, reversed = true, locale = ru)
        assertEquals(listOf("fi1", "nl1", "de1", "de2", "none"), reversedRu.map { it.guid })

        // Malformed region code must not throw.
        val bad = listOf(row("bad", "Bad", flagCode = "!!!"), row("de", "Berlin", flagCode = "DE"))
        assertEquals(2, sortServerRows(bad, ServerSortMode.COUNTRY, reversed = false, locale = Locale.US).size)
    }

    @Test
    fun rowStateCoversOffSelectedConnectingConnectedFailoverAndReorder() {
        // Off: only selected row gets SELECTED_OFF
        assertEquals(
            ServerRowState.SELECTED_OFF,
            resolveServerRowState("a", selectedGuid = "a", activeGuid = null, isRunning = false, isConnecting = false, reordering = false),
        )
        assertEquals(
            ServerRowState.NORMAL,
            resolveServerRowState("b", selectedGuid = "a", activeGuid = null, isRunning = false, isConnecting = false, reordering = false),
        )

        // Switching from active "a" to target "b": target gets CONNECTING, old active is NORMAL
        assertEquals(
            ServerRowState.CONNECTING,
            resolveServerRowState("b", selectedGuid = "b", activeGuid = "a", isRunning = true, isConnecting = true, reordering = false),
        )
        assertEquals(
            ServerRowState.NORMAL,
            resolveServerRowState("a", selectedGuid = "b", activeGuid = "a", isRunning = true, isConnecting = true, reordering = false),
        )

        assertEquals(
            ServerRowState.NORMAL,
            resolveServerRowState("a", selectedGuid = "a", activeGuid = null, isRunning = true, isConnecting = false, reordering = false),
        )

        // Connected after failover where active differs from selected: active gets CONNECTED
        assertEquals(
            ServerRowState.CONNECTED,
            resolveServerRowState("b", selectedGuid = "a", activeGuid = "b", isRunning = true, isConnecting = false, reordering = false),
        )
        assertEquals(
            ServerRowState.NORMAL,
            resolveServerRowState("a", selectedGuid = "a", activeGuid = "b", isRunning = true, isConnecting = false, reordering = false),
        )

        // Reordering flattens every row to NORMAL
        assertEquals(
            ServerRowState.NORMAL,
            resolveServerRowState("a", selectedGuid = "a", activeGuid = "a", isRunning = true, isConnecting = false, reordering = true),
        )
    }

    @Test
    fun mobileListMenuKeepsUtilityActionsAndDropsLegacySortAndOldSubModal() {
        assertTrue(MainMoreMenuAction.UpdateSubscriptions in MOBILE_LIST_MENU_ACTIONS)
        assertTrue(MainMoreMenuAction.DeleteInvalid in MOBILE_LIST_MENU_ACTIONS)
        assertTrue(MainMoreMenuAction.DeleteDuplicate in MOBILE_LIST_MENU_ACTIONS)
        assertTrue(MainMoreMenuAction.DeleteAll in MOBILE_LIST_MENU_ACTIONS)
        assertTrue(MainMoreMenuAction.ExportAll in MOBILE_LIST_MENU_ACTIONS)
        assertTrue(MainMoreMenuAction.LocateSelected in MOBILE_LIST_MENU_ACTIONS)
        assertTrue(MainMoreMenuAction.RestartService in MOBILE_LIST_MENU_ACTIONS)

        assertFalse(MainMoreMenuAction.SortByTestResults in MOBILE_LIST_MENU_ACTIONS)
        assertFalse(MainMoreMenuAction.UpdateSubscriptionsMore in MOBILE_LIST_MENU_ACTIONS)
        assertFalse(MainMoreMenuAction.TestAll in MOBILE_LIST_MENU_ACTIONS)
        assertFalse(MainMoreMenuAction.TestAllRealPing in MOBILE_LIST_MENU_ACTIONS)
    }
}
