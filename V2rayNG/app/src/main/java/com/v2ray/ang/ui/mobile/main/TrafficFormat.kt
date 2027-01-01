package com.v2ray.ang.ui.mobile.main

import java.util.Locale
import kotlin.math.roundToLong

/**
 * Pure formatting helpers for compact floating-capsule speeds and full Traffic tab readouts.
 */
internal object TrafficFormat {
    private const val KB = 1024.0
    private const val MB = 1024.0 * 1024.0
    private const val GB = 1024.0 * 1024.0 * 1024.0

    /** Compact rate for the floating capsule (`0 B/s`, `124K`, `1.5M`, `1.2G`). */
    fun formatCompactSpeed(bps: Long, locale: Locale = Locale.getDefault()): String {
        val safe = bps.coerceAtLeast(0L)
        return when {
            safe >= GB -> String.format(locale, "%.1fG", safe / GB)
            safe >= MB -> String.format(locale, "%.1fM", safe / MB)
            safe >= KB -> "${(safe / KB).roundToLong()}K"
            else -> "${safe}B"
        }
    }

    /** Full rate for the Traffic tab tiles (`0 B/s`, `124 KB/s`, `1.48 MB/s`). */
    fun formatFullSpeed(bps: Long, locale: Locale = Locale.getDefault()): String {
        val safe = bps.coerceAtLeast(0L)
        return when {
            safe >= GB -> String.format(locale, "%.2f GB/s", safe / GB)
            safe >= MB -> String.format(locale, "%.2f MB/s", safe / MB)
            safe >= KB -> "${(safe / KB).roundToLong()} KB/s"
            else -> "$safe B/s"
        }
    }

    /** Compact two-channel readout for the floating capsule (`P ↓1.5M · D ↓124K`). */
    fun formatCapsuleSpeed(
        proxyDownBps: Long,
        directDownBps: Long,
        locale: Locale = Locale.getDefault(),
    ): String = "P \u2193${formatCompactSpeed(proxyDownBps, locale)} \u00B7 D \u2193${formatCompactSpeed(directDownBps, locale)}"

    /** Cumulative byte total for session readouts (`0 B`, `512 KB`, `412.4 MB`, `1.24 GB`). */
    fun formatBytes(bytes: Long, locale: Locale = Locale.getDefault()): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe >= GB -> String.format(locale, "%.2f GB", safe / GB)
            safe >= MB -> String.format(locale, "%.1f MB", safe / MB)
            safe >= KB -> "${(safe / KB).roundToLong()} KB"
            else -> "$safe B"
        }
    }
}
