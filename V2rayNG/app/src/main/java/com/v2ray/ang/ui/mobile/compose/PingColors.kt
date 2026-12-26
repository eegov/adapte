package com.v2ray.ang.ui.mobile.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color

/** The only place that decides which latency is good. The limits are preliminary. */
enum class PingLevel {
    GOOD, FAIR, POOR;

    companion object {
        const val GOOD_MAX_MS = 150L
        const val FAIR_MAX_MS = 400L

        /** A negative latency means that the server did not answer. */
        fun of(millis: Long): PingLevel = when (millis) {
            in 0..GOOD_MAX_MS -> GOOD
            in 0..FAIR_MAX_MS -> FAIR
            else -> POOR
        }
    }
}

// The color scheme has no green or yellow role, and dynamic color may turn any role into any hue.
val PingLevel.color: Color
    @Composable @ReadOnlyComposable get() = color(LocalDarkTheme.current)

internal fun PingLevel.color(dark: Boolean): Color =
    if (dark) when (this) {
        PingLevel.GOOD -> Color(0xFF8FD694)
        PingLevel.FAIR -> Color(0xFFF0CF65)
        PingLevel.POOR -> Color(0xFFFF9B8F)
    } else when (this) {
        PingLevel.GOOD -> Color(0xFF1E6B2E)
        PingLevel.FAIR -> Color(0xFF7A5200)
        PingLevel.POOR -> Color(0xFFB3261E)
    }
