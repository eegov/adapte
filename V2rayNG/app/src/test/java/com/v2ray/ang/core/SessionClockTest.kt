package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SessionClockTest {
    @Test
    fun `cold start records start time and keeps it across restart from manual server switch`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        assertEquals(0L, clock.startedAt)

        assertEquals(1_000L, clock.onStart(1_000L))
        assertEquals(1_000L, clock.startedAt)

        clock.onRestartRequested(50_000L)
        clock.onCoreStopped()
        assertEquals(0L, clock.startedAt)

        assertEquals(1_000L, clock.onStart(50_600L))
        assertEquals(1_000L, clock.startedAt)
    }

    @Test
    fun `back to back restarts still preserve the original start time`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        clock.onStart(2_000L)

        clock.onRestartRequested(20_000L)
        clock.onCoreStopped()
        clock.onRestartRequested(20_300L)

        assertEquals(2_000L, clock.onStart(20_800L))
        assertEquals(2_000L, clock.startedAt)
    }

    @Test
    fun `explicit stop resets start time even if a restart was in flight`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        clock.onStart(3_000L)

        clock.onExplicitStop()
        clock.onCoreStopped()
        assertEquals(0L, clock.startedAt)
        assertEquals(15_000L, clock.onStart(15_000L))

        clock.onRestartRequested(20_000L)
        clock.onExplicitStop()
        clock.onCoreStopped()
        assertEquals(21_000L, clock.onStart(21_000L))
    }

    @Test
    fun `expired restart grace window starts a fresh session`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        clock.onStart(4_000L)

        clock.onRestartRequested(30_000L)
        clock.onCoreStopped()
        assertEquals(40_001L, clock.onStart(40_001L))
    }

    @Test
    fun `exact grace window boundary still preserves start time`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        clock.onStart(4_000L)

        clock.onRestartRequested(30_000L)
        clock.onCoreStopped()
        assertEquals(4_000L, clock.onStart(40_000L))
    }

    @Test
    fun `failed start clears both active and carried timestamps`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        clock.onStart(5_000L)
        clock.onRestartRequested(25_000L)
        clock.onCoreStopped()
        clock.onStart(25_500L)
        clock.onStartFailed()

        assertEquals(0L, clock.startedAt)
        assertEquals(26_000L, clock.onStart(26_000L))
    }

    @Test
    fun `restart requested while stopped does not fabricate a carried timestamp`() {
        val clock = SessionClock(restartGraceMs = 10_000L)
        clock.onRestartRequested(10_000L)
        assertEquals(11_000L, clock.onStart(11_000L))
    }
}
