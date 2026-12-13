package com.v2ray.ang.ui.main

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.dto.entities.ServersCache
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.ui.mobile.main.component.ServerGroupUiState
import com.v2ray.ang.ui.mobile.main.component.ServerRowUiModel
import com.v2ray.ang.ui.mobile.main.component.orderedRows
import com.v2ray.ang.vm.ReportRow
import com.v2ray.ang.vm.ServerReport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ServerGroupUiStateTest {
    private val profile = ProfileItem(configType = EConfigType.VLESS)
    private val initial = ServerGroupUiState(
        servers = listOf("a", "b", "c").map { ServersCache(it, profile) },
        rows = listOf("a", "b", "c").map { ServerRowUiModel(it, profile, "", "", "", 0, "") }
    )

    @Test
    fun latencyUsesOnlyLatestMethodAndStablePositiveValues() {
        fun row(id: String, ms: Long, method: String?, time: Long) =
            ReportRow(id, "", ServerAffiliationInfo(ms, time, method))
        val report = ServerReport(listOf(
            row("a", 160, "HTTP", 2), row("b", 50, "HTTP", 3), row("c", 50, "HTTP", 2),
            row("d", 3, "TCP", 1), row("e", 2, null, 0), row("f", -1, "HTTP", 2), row("g", 0, "HTTP", 2)
        ))
        val order = report.displayOrder()
        assertEquals(listOf("b", "c", "a"), order)
        val source = report.rows.map { initial.rows.first().copy(guid = it.guid) }
        assertEquals(listOf("b", "c", "a", "d", "e", "f", "g"), orderedRows(source, order).map { it.guid })
        assertEquals(report.rows.map { it.guid }, orderedRows(source, emptyList()).map { it.guid })
    }

    @Test
    fun frozenOrderTracksCurrentRowsAndNeverResurrectsDeletedTargets() {
        val frozen = listOf("c", "b", "a")
        val rows = initial.rows.map { if (it.guid == "a") it.copy(testDelayMillis = 1) else it }
        assertEquals(2, orderedRows(rows, frozen).indexOfFirst { it.guid == "a" })
        assertEquals(0, orderedRows(rows, listOf("a")).indexOfFirst { it.guid == "a" })
        assertTrue(orderedRows(emptyList(), frozen).isEmpty())
        assertFalse(orderedRows(rows.drop(1), frozen).any { it.guid == "a" })
    }

    @Test
    fun `moves both the rendered row and persisted server by GUID after a previous move`() {
        val first = requireNotNull(initial.moveServer("a", "c"))
        assertEquals(listOf("b", "c", "a"), first.rows.map { it.guid })

        val second = requireNotNull(first.moveServer("a", "b"))
        assertEquals(listOf("a", "b", "c"), second.servers.map { it.guid })
        assertEquals(second.servers.map { it.guid }, second.rows.map { it.guid })
        assertEquals(listOf("a", "b", "c"), initial.servers.map { it.guid })
    }

    @Test
    fun `ignores moves when either profile is gone or both GUIDs are the same`() {
        assertNull(initial.moveServer("missing", "a"))
        assertNull(initial.moveServer("a", "missing"))
        assertNull(initial.moveServer("a", "a"))
        assertNull(ServerGroupUiState().moveServer("a", "b"))
    }

    @Test
    fun `waits for unfiltered rows after clearing search before allowing a move`() {
        val filtered = initial.copy(servers = initial.servers.take(2), rows = initial.rows.take(2), isFiltered = true)
        assertFalse(initial.canReorder("group", "search"))
        assertFalse(filtered.canReorder("group", ""))
        assertNull(filtered.moveServer("a", "b"))
        assertFalse(initial.canReorder("", ""))
        assertTrue(initial.canReorder("group", ""))
    }
}
