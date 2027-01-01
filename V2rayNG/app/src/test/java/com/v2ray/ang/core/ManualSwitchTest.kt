package com.v2ray.ang.core

import com.v2ray.ang.core.ManualSwitch.Completion
import com.v2ray.ang.core.ManualSwitch.Result
import com.v2ray.ang.handler.SettingsManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManualSwitchTest {
    private val switches = ManualSwitch()
    private var ticket = switches.request()
    private var selected = "new"
    private var running: String? = "old"
    private val failures = mutableListOf<String>()
    private var retries = 0

    private fun switch(
        request: Any = ticket,
        prepare: () -> String = { selected },
        start: (String) -> Unit = { running = it },
        restore: () -> Unit = { running = "old" },
    ) = switches.execute(
        request, { switches.active }, prepare, { selected == "new" },
        { running = null; start(it) },
        { retries++; restore() },
        { phase, _ -> failures.add(phase) },
    )

    @Test
    fun `invalid selection retries a deferred handover once after releasing the ticket`() {
        var retries = 0
        assertTrue(switches.deferHandoverIfActive { error("superseded") })
        assertTrue(switches.deferHandoverIfActive {
            assertFalse(switches.active)
            retries++
        })
        assertEquals(Result.INVALID, switch(prepare = { error("invalid") }))
        assertTrue(switches.finish(ticket))
        assertFalse(switches.finish(ticket))
        assertEquals(1, retries)
        assertFalse(switches.deferHandoverIfActive { error("no pending request") })
    }

    @Test
    fun `handover follows the latest selection until cancellation without a restart`() {
        var retries = 0
        switches.deferHandoverIfActive { retries++ }
        val next = switches.request()
        assertFalse(switches.finish(ticket))
        assertEquals(0, retries)
        assertEquals(Result.CANCELLED, switch(next, prepare = { selected = "other"; "new" }))
        assertTrue(switches.finish(next))
        assertEquals(1, retries)
    }

    @Test
    fun `replacement rollback and stop do not replay a handover`() {
        switches.deferHandoverIfActive { error("already replaced") }
        assertEquals(Result.SWITCHED, switch())
        switches.finish(ticket)
        ticket = switches.request()
        switches.deferHandoverIfActive { error("already restored") }
        assertEquals(Result.RESTORED, switch(start = { error("failed") }))
        switches.finish(ticket)
        ticket = switches.request()
        switches.deferHandoverIfActive { error("stopped") }
        switches.cancel()
        assertFalse(switches.finish(ticket))
    }

    @Test
    fun `subscription update cancels replacement but still reports the running profile`() {
        val result = switch(prepare = { selected = "renumbered"; "new" })
        assertEquals(Result.CANCELLED, result)
        assertEquals("old", running)
        assertEquals(Completion.RUNNING, switches.completion(ticket, true, result))
        assertEquals(Completion.IGNORE, switches.completion(ticket, false, result))
        switches.request()
        assertEquals(Completion.IGNORE, switches.completion(ticket, true, result))
    }

    @Test
    fun `only total failure of the current request stops the service`() {
        for (result in Result.entries) {
            val expected = if (result == Result.FAILED) Completion.STOP else Completion.RUNNING
            assertEquals(expected, switches.completion(ticket, true, result))
        }
        switches.request()
        assertEquals(Completion.IGNORE, switches.completion(ticket, true, Result.FAILED))
    }

    @Test
    fun `manual tap wins while automatic candidate is starting even if selection returned to original`() {
        switches.finish(ticket)
        assertFalse(switches.active)
        selected = "old"
        ticket = switches.request()
        assertFalse(switches.commitAutoSwitch { selected = "auto"; true })
        assertEquals("old", selected)
        assertTrue(switches.finish(ticket))
        assertTrue(switches.commitAutoSwitch { selected = "auto"; true })
    }

    @Test
    fun `only a successful manual change resets automatic ranking`() {
        assertEquals(Result.SWITCHED, switch())
        assertEquals(ticket, switches.lastSuccess)
        val success = ticket
        ticket = switches.request()
        assertEquals(Result.RESTORED, switch(start = { error("failed") }))
        assertEquals(success, switches.lastSuccess)
        assertEquals(Result.INVALID, switch(prepare = { error("invalid") }))
        assertEquals(success, switches.lastSuccess)
    }

    @Test
    fun `random SOCKS port is allocated only when no valid runtime port exists`() {
        var allocations = 0
        fun allocate(): Int = 32450 + ++allocations
        val saved = checkNotNull(SettingsManager.runtimeSocksPort(0, ::allocate))
        repeat(5) { assertEquals(saved, SettingsManager.runtimeSocksPort(saved, ::allocate)) }
        assertEquals(1, allocations)
    }

    @Test
    fun `invalid profile keeps old core without a restart`() {
        assertEquals(Result.INVALID, switch(prepare = { error("invalid") }))
        assertEquals("old", running)
        assertEquals(0, retries)
        assertEquals(listOf("prepare"), failures)
    }

    @Test
    fun `rapid taps supersede work even when workers enter in reverse order`() {
        val last = switches.request()
        assertTrue(switches.active)
        assertEquals(Result.SWITCHED, switch(last))
        assertTrue(switches.finish(last))
        assertEquals(Result.CANCELLED, switch())
        assertFalse(switches.finish(ticket))
        assertEquals("new", running)
    }

    @Test
    fun `another selection during preparation leaves the current core untouched`() {
        assertEquals(Result.CANCELLED, switch(prepare = { selected = "third"; "new" }))
        assertEquals("old", running)
        assertEquals("third", selected)
    }

    @Test
    fun `stop invalidates work before replacement and during recovery`() {
        assertEquals(Result.CANCELLED, switch(prepare = { switches.cancel(); "new" }))
        assertEquals("old", running)
        ticket = switches.request()
        assertEquals(Result.CANCELLED, switch(start = { switches.cancel(); error("stopped") }))
        assertEquals(null, running)
        assertEquals(0, retries)
    }

    @Test
    fun `failed start restores original content even after a transient rollback failure`() {
        val result = switch(start = { error("start") }, restore = {
            if (retries == 1) error("busy")
            running = "old"
        })
        assertEquals(Result.RESTORED, result)
        assertEquals(listOf("start", "rollback"), failures)
        assertEquals("old", running)
    }

    @Test
    fun `third selection owns publication after a failed launch`() {
        val result = switch(start = { error("start") }, restore = {
            selected = "third"
            switches.request()
            running = "old"
        })
        assertEquals(Result.RESTORED, result)
        assertFalse(switches.current(ticket))
        assertFalse(switches.finish(ticket))
        assertEquals("third", selected)
        assertTrue(switches.active)
    }

    @Test
    fun `a newer request inherits the held tunnel after total failure but Stop takes precedence`() {
        val result = switch(
            start = {
                switches.request()
                error("failed launch")
            },
            restore = { error("failed rollback") },
        )
        assertEquals(Result.FAILED, result)
        assertEquals(Completion.BLOCKED, switches.completion(ticket, switches.active, result, tunnelHeld = true))
        switches.cancel()
        assertEquals(Completion.IGNORE, switches.completion(ticket, switches.active, result, tunnelHeld = true))
    }

    @Test
    fun `unrecoverable startup is bounded`() {
        assertEquals(Result.FAILED, switch(start = { error("start") }, restore = { error("busy") }))
        assertEquals(3, retries)
        assertEquals(null, running)
    }
}
