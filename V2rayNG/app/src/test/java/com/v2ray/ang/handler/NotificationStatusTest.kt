package com.v2ray.ang.handler

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NotificationStatusTest {
    @Test
    fun titleRequiresConfirmationAndSearchKeepsProfileAndTraffic() {
        val starting = NotificationStatus(profile = "Test")
        assertEquals("Starting", starting.title("Starting", "Connected"))
        val connected = starting.copy(connected = true, speed = "4 KB/s")
        assertEquals("Connected", connected.title("Starting", "Connected"))
        val searching = connected.copy(search = "Searching")
        assertEquals("Searching", searching.title("Starting", "Connected"))
        assertEquals("Test\n4 KB/s", searching.expanded)
        assertEquals("Test", searching.withoutSpeed().expanded)
    }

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
