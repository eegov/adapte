package com.v2ray.ang.vm

import com.v2ray.ang.dto.ProbeOutcome
import com.v2ray.ang.dto.entities.ServerAffiliationInfo

internal data class ReportRow(val guid: String, val name: String, val test: ServerAffiliationInfo) {
    val result: ProbeOutcome? get() = when {
        test.outcome == ProbeOutcome.TIMEOUT.name -> ProbeOutcome.TIMEOUT
        test.testDelayMillis < 0 -> ProbeOutcome.ERROR
        test.testDelayMillis > 0 || test.outcome == ProbeOutcome.OK.name -> ProbeOutcome.OK
        else -> null
    }
}

internal data class ServerReport(val rows: List<ReportRow>) {
    val passed = rows.count { it.result == ProbeOutcome.OK }
    val missing = rows.count { it.result == null }
    val failed = rows.size - missing - passed
    val timeout = rows.count { it.result == ProbeOutcome.TIMEOUT }

    // Only the most recently tested known method is comparable. Legacy results keep their position in the tail.
    private val method = rows.asSequence().map { it.test }
        .filter { it.method == "TCP" || it.method == "HTTP" }
        .maxByOrNull { it.testedAt }?.method

    fun byLatency(): List<ReportRow> = rows.sortedBy {
        if (method != null && it.test.method == method && it.result == ProbeOutcome.OK) it.test.testDelayMillis
        else Long.MAX_VALUE
    }

    fun displayOrder(): List<String> = rows.asSequence()
        .filter { method != null && it.test.method == method && it.result == ProbeOutcome.OK && it.test.testDelayMillis > 0 }
        .sortedBy { it.test.testDelayMillis }
        .map { it.guid }.toList()

    fun sortedGuids(current: List<String>): List<String> {
        val delays = rows.filter { it.result == ProbeOutcome.OK }.associate { it.guid to it.test.testDelayMillis }
        return current.sortedBy { delays[it] ?: Long.MAX_VALUE }
    }

    fun forRun(id: String?): ServerReport {
        if (id == null) return this
        return ServerReport(rows.map {
            if (it.test.runId == id) it else it.copy(test = ServerAffiliationInfo())
        })
    }
}
