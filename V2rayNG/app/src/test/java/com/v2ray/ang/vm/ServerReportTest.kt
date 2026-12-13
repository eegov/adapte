package com.v2ray.ang.vm

import com.v2ray.ang.dto.entities.ServerAffiliationInfo
import com.v2ray.ang.util.JsonUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ServerReportTest {
    @Test
    fun legacyAndUnfinishedResultsDoNotContaminateNewRun() {
        val old = requireNotNull(JsonUtil.fromJson("""{"testDelayMillis":12}""", ServerAffiliationInfo::class.java))
        val report = ServerReport(listOf(
            ReportRow("a", "", old),
            ReportRow("b", "", ServerAffiliationInfo(-1, 1, "TCP", "TIMEOUT", "new")),
            ReportRow("c", "", ServerAffiliationInfo(0, 1, "TCP", "OK", "new")),
            ReportRow("d", "", ServerAffiliationInfo(-1, 1, "HTTP", "ERROR", "old"))
        ))
        assertEquals(2, report.passed)
        val current = report.forRun("new")
        assertEquals(1, current.passed)
        assertEquals(1, current.failed)
        assertEquals(1, current.timeout)
        assertEquals(2, current.missing)
        assertEquals(listOf("c", "a", "b", "d"), current.byLatency().map { it.guid })
        assertEquals(listOf("c", "a", "b", "d", "new"), current.sortedGuids(listOf("a", "b", "c", "d", "new")))
    }
}
