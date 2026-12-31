package com.v2ray.ang.ui.mobile.main

import java.util.Locale
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrafficFormatTest {

    @Test
    fun compactSpeedFormatsBoundariesAndClampsNegative() {
        val us = Locale.US
        assertEquals("0B", TrafficFormat.formatCompactSpeed(-100L, us))
        assertEquals("0B", TrafficFormat.formatCompactSpeed(0L, us))
        assertEquals("512B", TrafficFormat.formatCompactSpeed(512L, us))
        assertEquals("1K", TrafficFormat.formatCompactSpeed(1024L, us))
        assertEquals("124K", TrafficFormat.formatCompactSpeed(124L * 1024L, us))
        assertEquals("1.5M", TrafficFormat.formatCompactSpeed((1.5 * 1024 * 1024).toLong(), us))
        assertEquals("2.3G", TrafficFormat.formatCompactSpeed((2.3 * 1024 * 1024 * 1024).toLong(), us))
    }

    @Test
    fun fullSpeedAndBytesFormatCleanly() {
        val us = Locale.US
        assertEquals("0 B/s", TrafficFormat.formatFullSpeed(0L, us))
        assertEquals("124 KB/s", TrafficFormat.formatFullSpeed(124L * 1024L, us))
        assertEquals("1.48 MB/s", TrafficFormat.formatFullSpeed((1.48 * 1024 * 1024).toLong(), us))
        assertEquals("0 B", TrafficFormat.formatBytes(0L, us))
        assertEquals("512 KB", TrafficFormat.formatBytes(512L * 1024L, us))
        assertEquals("412.4 MB", TrafficFormat.formatBytes((412.4 * 1024 * 1024).toLong(), us))
        assertEquals("1.24 GB", TrafficFormat.formatBytes((1.24 * 1024 * 1024 * 1024).toLong(), us))
    }

    @Test
    fun capsuleSpeedCombinesProxyAndDirect() {
        val formatted = TrafficFormat.formatCapsuleSpeed(
            proxyDownBps = (1.5 * 1024 * 1024).toLong(),
            directDownBps = 124L * 1024L,
            locale = Locale.US,
        )
        assertEquals("P \u21931.5M \u00B7 D \u2193124K", formatted)
    }
}
