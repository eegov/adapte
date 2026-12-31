package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DelayTimeoutTest {
    @Test
    fun currentCheckAllowsBothUrlsAndDeliveryTime() {
        assertEquals(28_000L, DelayTimeout.currentDeadlineMs(0))
        assertEquals(6_000L, DelayTimeout.currentDeadlineMs(1))
        assertEquals(64_000L, DelayTimeout.currentDeadlineMs(30))
        assertEquals(124_000L, DelayTimeout.currentDeadlineMs(Long.MAX_VALUE))
    }

    @Test
    fun candidateUsesEarlierLimitInsideNativeCall() {
        assertEquals(5L, DelayTimeout.candidateSeconds(60, 5))
        assertEquals(1L, DelayTimeout.candidateSeconds(1, 5))
        assertEquals(12L, DelayTimeout.candidateSeconds(0, 20))
    }
}
