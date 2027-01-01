package com.v2ray.ang.handler

import com.v2ray.ang.dto.TrafficStatsSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NotificationStatusTest {
    private val de = "\uD83C\uDDE9\uD83C\uDDEA"
    private val fi = "\uD83C\uDDEB\uD83C\uDDEE"

    private val texts = NotificationTexts(
        appName = "Adapté",
        starting = "Starting…",
        connected = "Connected",
        blocked = "VPN traffic blocked",
        searching = "Looking for another server",
        unresponsive = { "$it is not responding" },
        switched = { "Switched from $it" },
    )

    private val sampleSpeed = NotificationSpeed(
        collapsed = "Proxy ↓ 2.4 MB/s · Direct ↓ 124.0 KB/s",
        expanded = "Proxy  ↓ 2.4 MB/s   ↑ 180.0 KB/s\nDirect  ↓ 124.0 KB/s   ↑ 26.0 KB/s",
    )

    private val idleSpeed = NotificationSpeed(
        collapsed = "Proxy ↓ 0.0 B/s · Direct ↓ 0.0 B/s",
        expanded = "Proxy  ↓ 0.0 B/s   ↑ 0.0 B/s\nDirect  ↓ 0.0 B/s   ↑ 0.0 B/s",
    )

    @Test
    fun `blocked VPN never advertises a current profile or a pending start`() {
        val status = NotificationStatus(blocked = true, connected = true, searching = true, profile = "old")
        assertEquals(NotificationLines(texts.appName, texts.blocked), status.lines(0, texts))
    }

    @Test
    fun `starting state shows server name without flag and starting text`() {
        val status = NotificationStatus(profile = "$de Frankfurt")
        assertEquals(NotificationLines("Frankfurt", "Starting…"), status.lines(1_000L, texts))
        assertEquals("DE", status.flagCode)
    }

    @Test
    fun `connected state shows Connected without speed and split Proxy Direct lines once sampled`() {
        val connected = NotificationStatus(profile = "$de Frankfurt", connected = true)
        assertEquals(NotificationLines("Frankfurt", "Connected"), connected.lines(1_000L, texts))

        val formatted = NotificationSpeed.from(
            snapshot = TrafficStatsSnapshot(
                proxyDownBps = 2_048L,
                proxyUpBps = 1_024L,
                directDownBps = 512L,
                directUpBps = 128L,
                hasSample = true,
            ),
            texts = texts,
            formatRate = { "${it}B/s" },
        )
        assertEquals("Proxy ↓ 2048B/s · Direct ↓ 512B/s", formatted.collapsed)
        assertEquals("Proxy  ↓ 2048B/s   ↑ 1024B/s\nDirect  ↓ 512B/s   ↑ 128B/s", formatted.expanded)

        val withSpeed = connected.copy(speed = sampleSpeed)
        assertEquals(
            NotificationLines("Frankfurt", sampleSpeed.collapsed, sampleSpeed.expanded),
            withSpeed.lines(1_000L, texts),
        )
    }

    @Test
    fun `searching overrides connected and switched states and omits big text`() {
        val searching = NotificationStatus(
            searching = true,
            profile = "$de Frankfurt",
            connected = true,
            speed = sampleSpeed,
            switchedFrom = "$fi Helsinki",
            switchedUntil = 60_000L,
        )
        assertEquals(
            NotificationLines("Frankfurt is not responding", "Looking for another server", expandedText = null),
            searching.lines(5_000L, texts),
        )
    }

    @Test
    fun `auto switch shows previous server name without flag for a minute then returns to normal`() {
        val switched = NotificationStatus(
            profile = "$fi Helsinki",
            connected = true,
            speed = sampleSpeed,
            switchedFrom = "$de Frankfurt",
            switchedUntil = 70_000L,
        )
        assertEquals(NotificationLines("Helsinki", "Switched from Frankfurt"), switched.lines(10_000L, texts))
        assertEquals(NotificationLines("Helsinki", "Switched from Frankfurt"), switched.lines(69_999L, texts))
        assertEquals(
            NotificationLines("Helsinki", sampleSpeed.collapsed, sampleSpeed.expanded),
            switched.lines(70_000L, texts),
        )
        assertEquals(
            NotificationLines("Helsinki", "Connected"),
            switched.withoutSpeed().lines(70_000L, texts),
        )
    }

    @Test
    fun `missing profile falls back to app name`() {
        val starting = NotificationStatus()
        assertEquals(NotificationLines("Adapté", "Starting…"), starting.lines(1_000L, texts))
        assertNull(starting.flagCode)

        val connected = starting.copy(connected = true)
        assertEquals(NotificationLines("Adapté", "Connected"), connected.lines(1_000L, texts))
    }

    @Test
    fun `profile containing only a flag keeps the original text as title`() {
        val status = NotificationStatus(profile = de, connected = true)
        assertEquals("DE", status.flagCode)
        assertEquals(NotificationLines(de, "Connected"), status.lines(1_000L, texts))
    }

    @Test
    fun `idle counters survive a profile change while active counters clear`() {
        val idle = NotificationStatus(profile = "A", connected = true, speed = idleSpeed, idle = true)
        assertEquals(idleSpeed, idle.onProfileChange().speed)

        val active = NotificationStatus(profile = "A", connected = true, speed = sampleSpeed)
        assertNull(active.onProfileChange().speed)
        assertNull(NotificationStatus().speed)
    }

    @Test
    fun `withoutSpeed clears speed and idle while keeping search and switch notice`() {
        val paused = NotificationStatus(
            searching = true,
            profile = "$de Frankfurt",
            connected = true,
            speed = idleSpeed,
            idle = true,
            switchedFrom = "$fi Helsinki",
            switchedUntil = 60_000L,
        ).withoutSpeed()
        assertFalse(paused.idle)
        assertNull(paused.speed)
        assertEquals(
            NotificationLines("Frankfurt is not responding", "Looking for another server"),
            paused.lines(5_000L, texts),
        )
        assertEquals(
            NotificationLines("Frankfurt", "Switched from Helsinki"),
            paused.copy(searching = false).lines(5_000L, texts),
        )
    }

    @Test
    fun `start wall time stays constant across server switches and rejects invalid values`() {
        val startedAt = 10_000L
        val beforeSwitch = NotificationClock.startWallTime(startedAt, elapsedNow = 25_000L, wallNow = 1_700_000_025_000L)
        val afterSwitch = NotificationClock.startWallTime(startedAt, elapsedNow = 85_000L, wallNow = 1_700_000_085_000L)
        assertEquals(1_700_000_010_000L, beforeSwitch)
        assertEquals(beforeSwitch, afterSwitch)

        assertNull(NotificationClock.startWallTime(0L, elapsedNow = 25_000L, wallNow = 1_700_000_025_000L))
        assertNull(NotificationClock.startWallTime(-5L, elapsedNow = 25_000L, wallNow = 1_700_000_025_000L))
        assertNull(NotificationClock.startWallTime(30_000L, elapsedNow = 25_000L, wallNow = 1_700_000_025_000L))
    }

    @Test
    fun `speed is hidden during search and active switch notice and expired switch clears cleanly`() {
        val switched = NotificationStatus(
            profile = "$fi Helsinki",
            connected = true,
            switchedFrom = "$de Frankfurt",
            switchedUntil = 70_000L,
        )
        assertTrue(switched.isSpeedHidden(69_999L))
        assertFalse(switched.isSpeedHidden(70_000L))
        assertEquals(switched, switched.clearExpiredSwitch(69_999L))

        val cleared = switched.clearExpiredSwitch(70_000L)
        assertNull(cleared.switchedFrom)
        assertEquals(0L, cleared.switchedUntil)
        assertFalse(cleared.isSpeedHidden(70_000L))

        assertTrue(cleared.copy(searching = true).isSpeedHidden(70_000L))
    }

    @Test
    fun `exitCountry supplies flag when name has none and yields to a flag in the name`() {
        val detected = NotificationStatus(profile = "Без флага", connected = true, exitCountry = "nl")
        assertEquals("NL", detected.flagCode)
        assertEquals(NotificationLines("Без флага", "Connected"), detected.lines(1_000L, texts))

        val named = NotificationStatus(profile = "$de Frankfurt", connected = true, exitCountry = "NL")
        assertEquals("DE", named.flagCode)
        assertEquals(NotificationLines("Frankfurt", "Connected"), named.lines(1_000L, texts))

        val invalid = NotificationStatus(profile = "Без флага", connected = true, exitCountry = "XX")
        assertNull(invalid.flagCode)
    }
}
