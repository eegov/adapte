package com.v2ray.ang.vm

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AutoFollowTest {
    @Test
    fun onlyFollowFromPreviousGroupOrAllWhenIdle() {
        assertEquals("b", followDestination(false, "a", "a", "b", ""))
        assertEquals("a", followDestination(false, "a", "a", "a", ""))
        assertEquals("", followDestination(false, "", "a", "b", ""))
        assertNull(followDestination(true, "a", "a", "b", ""))
        assertNull(followDestination(false, "c", "a", "b", ""))
        assertNull(followDestination(false, "a", "a", "b", "search"))
        assertNull(followDestination(false, "", null, "b", ""))
    }
}
