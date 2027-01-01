package com.v2ray.ang.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionClockTest {
    @Test
    fun timedOutStartUnblocksUpdatesOnlyAfterBothTunnelsClose() {
        val clock = SessionClock()
        clock.onStart(100L)
        val ticket = clock.onRestartRequested(200L)
        clock.onCoreStopped()
        clock.dispatchRestart(ticket) { }
        assertFalse(clock.runStartAttempt { false })
        assertFalse(clock.shouldRestart(ticket))
        clock.onCoreStopped()
        clock.onTeardownComplete()
        assertTrue(clock.isTransitioning())
        clock.onTeardownComplete()
        assertFalse(clock.isTransitioning())
    }

    @Test
    fun timedOutStartCannotCancelANewerRestart() {
        val clock = SessionClock()
        clock.onRestartRequested(100L)
        lateinit var replacement: Any
        assertFalse(clock.runStartAttempt {
            replacement = clock.onRestartRequested(200L)
            false
        })
        assertTrue(clock.shouldRestart(replacement))
        assertTrue(clock.runStartAttempt {
            clock.onStart(700L)
            true
        })
        assertFalse(clock.isTransitioning())
    }

    @Test
    fun subscriptionRouteStaysBlockedDuringTeardownAndDelayedRestart() {
        val clock = SessionClock()
        assertFalse(clock.isTransitioning())
        clock.onStart(100L)
        val ticket = clock.onRestartRequested(200L)
        clock.onCoreStopped()
        assertTrue(clock.isTransitioning())
        clock.onTeardownComplete()
        assertTrue(clock.isTransitioning())
        clock.dispatchRestart(ticket) { assertTrue(clock.isTransitioning()) }
        clock.onStart(700L)
        assertFalse(clock.isTransitioning())
    }

    @Test
    fun restartWithoutTimestampBlocksUntilCancellationOrFailure() {
        val clock = SessionClock()
        val ticket = clock.onRestartRequested(200L)
        assertTrue(clock.isTransitioning())
        clock.cancelRestart(ticket)
        assertFalse(clock.isTransitioning())
        val next = clock.onRestartRequested(400L)
        clock.onStartFailed()
        assertFalse(clock.shouldRestart(next))
        assertFalse(clock.isTransitioning())
    }

    @Test
    fun cancellingRestartStillWaitsForEveryDescriptorToClose() {
        val clock = SessionClock()
        val ticket = clock.onRestartRequested(200L)
        clock.onCoreStopped()
        clock.onCoreStopped()
        clock.cancelRestart(ticket)
        clock.onTeardownComplete()
        assertTrue(clock.isTransitioning())
        clock.onTeardownComplete()
        assertFalse(clock.isTransitioning())
    }

    @Test
    fun `proxy and root can finish stopping after stopService returns without cancelling restart`() {
        val clock = SessionClock()
        clock.onStart(100L)
        val ticket = clock.onRestartRequested(200L)
        assertTrue(clock.shouldRestart(ticket))
        clock.onCoreStopped()
        assertTrue(clock.shouldRestart(ticket))
        var launches = 0
        clock.dispatchRestart(ticket) { launches++ }
        assertEquals(1, launches)
        assertEquals(100L, clock.onStart(700L))
        assertFalse(clock.shouldRestart(ticket))
    }

    @Test
    fun `explicit stop or a newer request invalidates delayed launch even without a running core`() {
        val clock = SessionClock()
        val first = clock.onRestartRequested(100L)
        val next = clock.onRestartRequested(200L)
        clock.cancelRestart(first)
        assertFalse(clock.shouldRestart(first))
        assertTrue(clock.shouldRestart(next))
        clock.onCoreStopped()
        clock.cancelRestart(next)
        assertFalse(clock.shouldRestart(next))
        clock.dispatchRestart(next) { error("cancelled during validation") }
    }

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
