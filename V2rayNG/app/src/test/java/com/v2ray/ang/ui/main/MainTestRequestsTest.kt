package com.v2ray.ang.ui.main

import com.v2ray.ang.ui.mobile.main.MainStatus
import com.v2ray.ang.ui.mobile.main.MainTestRequests
import com.v2ray.ang.ui.mobile.main.MainTestRequests.ScopeChange
import com.v2ray.ang.ui.mobile.main.MainUiState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MainTestRequestsTest {
    @Test
    fun filteredAndReportOnlyRunsHaveDifferentScopes() {
        val requests = MainTestRequests()
        val search = requests.beginBulk("", filtered = true)
        assertTrue(search.covers("a") && search.covers("b") && search.filtered)
        assertFalse(search.reportOnly)
        val report = requests.beginBulk("b", reportOnly = true)
        assertTrue(report.reportOnly && report.covers("b"))
        assertFalse(report.filtered || report.covers("a"))
        assertNull(requests.completeBulk(search.id))
        assertEquals(report, requests.completeBulk(report.id))
    }

    @Test
    fun leavingMainScreenDropsOnlyAutomaticProbes() {
        val requests = MainTestRequests()
        val automatic = requests.beginCurrent(automatic = true)
        assertTrue(requests.cancelAutomatic())
        assertFalse(requests.isTesting)
        assertFalse(requests.acceptResult(automatic))
        val manual = requests.beginCurrent()
        assertFalse(requests.cancelAutomatic())
        assertTrue(requests.acceptResult(manual))
    }

    @Test
    fun onlyCurrentProfileReceivesBothPhasesOfConnectionTest() {
        val requests = MainTestRequests()
        val first = requests.beginCurrent()
        assertTrue(requests.acceptResult(first))
        assertFalse(requests.isTesting)
        assertTrue(requests.acceptResult(first))
        requests.invalidateCurrent()
        assertFalse(requests.acceptResult(first))
        val next = requests.beginCurrent()
        assertFalse(requests.acceptResult(first))
        assertTrue(requests.acceptResult(next))
        requests.beginBulk("group")
        assertFalse(requests.acceptResult(next))
    }

    @Test
    fun onlyTheLatestCurrentRequestCanFinishOnce() {
        val requests = MainTestRequests()
        assertFalse(requests.isTesting)
        assertFalse(requests.completeCurrent(""))
        val first = requests.beginCurrent()
        val second = requests.beginCurrent()
        assertNotEquals(first, second)
        assertFalse(requests.completeCurrent(first))
        assertTrue(requests.isTesting)
        assertTrue(requests.completeCurrent(second))
        assertFalse(requests.completeCurrent(second))
        assertFalse(requests.isTesting)
    }

    @Test
    fun stopAndRestartInvalidateThePreviousConnectionRequest() {
        val requests = MainTestRequests()
        val stopped = requests.beginCurrent()
        requests.invalidateCurrent()
        assertFalse(requests.completeCurrent(stopped))
        val restarted = requests.beginCurrent()
        assertFalse(requests.completeCurrent(stopped))
        assertTrue(requests.completeCurrent(restarted))
    }

    @Test
    fun bulkCancellationAndReplacementRejectLateCompletionEvenInTheSameGroup() {
        val requests = MainTestRequests()
        val cancelled = requests.beginBulk("group")
        requests.cancelBulk()
        assertNull(requests.completeBulk(cancelled.id))
        val replaced = requests.beginBulk("group")
        val current = requests.beginBulk("group")
        assertNull(requests.completeBulk(replaced.id))
        assertEquals(current, requests.bulk)
        assertEquals(current, requests.completeBulk(current.id))
        assertNull(requests.completeBulk(current.id))
        assertFalse(requests.isTesting)
    }

    @Test
    fun currentResultDoesNotFinishAnIndependentBulkTest() {
        val requests = MainTestRequests()
        val bulk = requests.beginBulk("") // All servers is a valid group ID.
        val current = requests.beginCurrent()
        assertTrue(requests.completeCurrent(current))
        assertTrue(requests.isTesting)
        assertEquals(bulk, requests.completeBulk(bulk.id))
        assertFalse(requests.isTesting)
    }

    @Test
    fun refreshingTheOnlyGroupEndsProgressAndRejectsLateEventsEvenInReportMode() {
        for (reportOnly in listOf(false, true)) {
            val requests = MainTestRequests()
            val old = requests.beginBulk("A", reportOnly = reportOnly, revision = 4)
            val state = MainUiState(
                isTesting = true, isRunning = true, status = MainStatus.TestProgress("1 / 4"),
                testingGuids = if (reportOnly) emptySet() else setOf("a"),
            )
            assertTrue(requests.acceptsProgress(old.id))
            assertEquals(ScopeChange.EXPIRED, requests.recheckBulk(old, 5, state.testingGuids, null))
            val done = requests.afterBulk(state, old)
            assertFalse(done.isTesting)
            assertEquals(MainStatus.Connected, done.status)
            assertTrue(done.testingGuids.isEmpty())
            assertFalse(requests.acceptsProgress(old.id))
            assertNull(requests.completeBulk(old.id))

            val fresh = requests.beginBulk("A", revision = 5)
            assertEquals(ScopeChange.SUPERSEDED, requests.recheckBulk(old, 5, setOf("a"), null))
            assertFalse(requests.acceptsProgress(old.id))
            assertTrue(requests.acceptsProgress(fresh.id))
            assertEquals(fresh, requests.bulk)
        }
    }

    @Test
    fun allKeepsTheUnaffectedGroupButDropsTheOldCombinedCounter() {
        val requests = MainTestRequests()
        val all = requests.beginBulk("", revision = 1)
        val both = setOf("a", "b")
        assertEquals(ScopeChange.REDUCED, requests.recheckBulk(all, 2, both, setOf("b")))
        assertTrue(requests.isTesting)
        assertEquals(all, requests.bulk)
        assertFalse(requests.acceptsProgress(all.id))
        assertEquals(ScopeChange.EXPIRED, requests.recheckBulk(all, 3, setOf("b"), emptySet()))
        assertFalse(requests.isTesting)
        val fresh = requests.beginBulk("", revision = 3)
        assertEquals(ScopeChange.UNCHANGED, requests.recheckBulk(fresh, 4, both, both))
        assertTrue(requests.acceptsProgress(fresh.id))
    }
}
