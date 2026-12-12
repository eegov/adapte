package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NotificationStatusTest {
    @Test
    fun `idle counters survive a notification rebuild even if the next zero sample is skipped`() {
        val idle = NotificationStatus(speed = "0 B/s", idle = true)
        assertEquals("0 B/s", idle.onProfileChange().text)
    }

    @Test
    fun `search and counters remain visible together until search finishes`() {
        val status = NotificationStatus(search = "Searching", speed = "4 KB/s")
        assertEquals("Searching\n4 KB/s", status.text)
        assertEquals("4 KB/s", status.copy(search = null).text)
        assertEquals("Searching", status.onProfileChange().text)
    }

    @Test
    fun `screen off clears the idle marker without losing the search`() {
        val paused = NotificationStatus(search = "Searching", speed = "0 B/s", idle = true).withoutSpeed()
        assertFalse(paused.idle)
        assertEquals("Searching", paused.text)
        assertNull(paused.copy(search = null).text)
    }

    @Test
    fun `new profiles never inherit the previous transfer rate`() {
        assertNull(NotificationStatus(speed = "4 KB/s").onProfileChange().text)
        assertNull(NotificationStatus().text)
    }
}
