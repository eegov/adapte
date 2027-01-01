package com.v2ray.ang.dto

import java.io.Serializable

/**
 * Snapshot of split Proxy/Direct speeds and cumulative session byte totals
 * produced by the daemon's traffic stats collector.
 */
data class TrafficStatsSnapshot(
    val sessionId: Long = 0L,
    val proxyDownBps: Long = 0L,
    val proxyUpBps: Long = 0L,
    val directDownBps: Long = 0L,
    val directUpBps: Long = 0L,
    val sessionProxyDownBytes: Long = 0L,
    val sessionProxyUpBytes: Long = 0L,
    val sessionDirectDownBytes: Long = 0L,
    val sessionDirectUpBytes: Long = 0L,
    val sampledAtElapsedMs: Long = 0L,
    val hasSample: Boolean = false,
) : Serializable {
    val isIdle: Boolean
        get() = proxyDownBps == 0L && proxyUpBps == 0L && directDownBps == 0L && directUpBps == 0L

    val sessionProxyTotalBytes: Long
        get() = sessionProxyDownBytes + sessionProxyUpBytes

    val sessionDirectTotalBytes: Long
        get() = sessionDirectDownBytes + sessionDirectUpBytes
}
