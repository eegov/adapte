package com.v2ray.ang.handler

internal object DelayTimeout {
    fun seconds(configured: Long): Long = if (configured <= 0) 12L else configured.coerceAtMost(60L)

    fun candidateSeconds(configured: Long, autoSeconds: Int): Long =
        minOf(seconds(configured), autoSeconds.toLong())

    fun currentDeadlineMs(configured: Long): Long {
        val primaryAndFallbackMs = 2 * seconds(configured) * 1_000L
        return primaryAndFallbackMs + 4_000L
    }
}
