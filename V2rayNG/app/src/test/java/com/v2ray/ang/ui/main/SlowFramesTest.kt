package com.v2ray.ang.ui.main

import androidx.compose.runtime.MonotonicFrameClock
import com.v2ray.ang.ui.mobile.compose.slowFrames
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SlowFramesTest {
    /** A screen with its own time: a request waits for the next frame, a sleep only moves the time. */
    private class Screen(hertz: Int) : MonotonicFrameClock {
        private val period = 1_000_000_000L / hertz
        var time = 1L
        var requests = 0

        override suspend fun <R> withFrameNanos(onFrame: (frameTimeNanos: Long) -> R): R {
            requests++
            time = (time / period + 1) * period
            return onFrame(time)
        }
    }

    /** Runs ten seconds and returns the number of requested frames and the seconds that the waves have seen. */
    private fun tenSeconds(hertz: Int, lateMillis: Long = 0): Pair<Int, Float> {
        val screen = Screen(hertz)
        var seen = 0f
        runBlocking {
            withContext(screen) {
                slowFrames({ screen.time }, { screen.time += (it + lateMillis) * 1_000_000 }) {
                    seen += it
                    screen.time < 10_000_000_000L
                }
            }
        }
        return screen.requests to seen
    }

    @Test
    fun everyScreenDrawsAtMostThirtyTimesASecond() {
        for (hertz in listOf(60, 90, 120, 144)) {
            val (frames, _) = tenSeconds(hertz)
            // The first request only learns the time.
            assertTrue(frames in 270..302, "$hertz Hz: $frames frames in ten seconds")
        }
    }

    @Test
    fun wavesKeepTheirSpeedOnEveryScreenAndAfterALateWakeUp() {
        for (hertz in listOf(60, 120)) for (late in listOf(0L, 12L)) {
            assertEquals(10f, tenSeconds(hertz, late).second, 0.1f)
        }
    }

    @Test
    fun stopsAskingForFramesWhenTheWavesStop() {
        val screen = Screen(60)
        runBlocking { withContext(screen) { slowFrames({ screen.time }, { screen.time += it * 1_000_000 }) { false } } }
        assertEquals(2, screen.requests)
    }
}
