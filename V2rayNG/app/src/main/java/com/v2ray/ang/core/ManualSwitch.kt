package com.v2ray.ang.core

import com.v2ray.ang.service.VpnTunnel
import java.util.concurrent.atomic.AtomicReference

/** Requests arrive on the receiver thread. Only the owner of the core lock executes them. */
internal class ManualSwitch {
    private val pending = AtomicReference<Any?>()
    private var deferredHandover: (() -> Unit)? = null
    @Volatile var lastSuccess: Any? = null
        private set

    val active get() = pending.get() != null
    fun request(): Any = Any().also { pending.set(it) }
    fun current(ticket: Any) = pending.get() === ticket
    fun finish(ticket: Any): Boolean {
        if (!pending.compareAndSet(ticket, null)) return false
        val retry = deferredHandover
        deferredHandover = null
        retry?.invoke()
        return true
    }

    fun deferHandoverIfActive(retry: () -> Unit): Boolean {
        if (!active) return false
        deferredHandover = retry
        return true
    }
    fun cancel() = pending.set(null)

    // The caller holds the publication lock shared with request() during the selection write.
    fun commitAutoSwitch(commit: () -> Boolean) = !active && commit()

    enum class Result { SWITCHED, INVALID, RESTORED, FAILED, CANCELLED }

    enum class Completion { IGNORE, RUNNING, BLOCKED, STOP }

    fun completion(ticket: Any, live: Boolean, result: Result, tunnelHeld: Boolean = false) = when {
        live && tunnelHeld && result == Result.FAILED -> Completion.BLOCKED
        !live || !current(ticket) -> Completion.IGNORE
        result == Result.FAILED -> Completion.STOP
        else -> Completion.RUNNING
    }

    companion object {
        fun reusableSession(running: Boolean, profile: CoreServiceManager.RunningVpn?, tunnel: VpnTunnel?) =
            if (running && profile != null && tunnel != null) profile to tunnel else null
    }

    /** A blocked VPN has no working fallback. Only restart the core on the original tunnel. */
    fun retryBlocked(
        ticket: Any,
        held: VpnTunnel?,
        requested: VpnTunnel,
        prepared: CoreServiceManager.RunningVpn,
        live: () -> Boolean,
        start: (CoreServiceManager.RunningVpn) -> Boolean,
    ): Boolean {
        if (held != requested || held.coreMismatch(prepared.content) != null) return false
        if (!current(ticket) || !live() || !start(prepared)) return false
        deferredHandover = null
        lastSuccess = ticket
        return true
    }

    fun <T : Any> execute(
        ticket: Any,
        live: () -> Boolean,
        prepare: () -> T,
        stillSelected: () -> Boolean,
        replace: (T) -> Unit,
        restore: () -> Unit,
        failure: (String, Exception) -> Unit,
    ): Result {
        if (!current(ticket) || !live()) return Result.CANCELLED
        val target = try {
            prepare()
        } catch (e: Exception) {
            failure("prepare", e)
            return Result.INVALID
        }
        if (!current(ticket) || !live() || !stillSelected()) return Result.CANCELLED
        try {
            replace(target)
            deferredHandover = null
            lastSuccess = ticket
            return Result.SWITCHED
        } catch (e: Exception) {
            failure("start", e)
        }
        // Once the core stops, a newer selection still needs a working fallback. A stop invalidates live().
        repeat(3) {
            if (!live()) return Result.CANCELLED
            try {
                restore()
                deferredHandover = null
                return Result.RESTORED
            } catch (e: Exception) {
                failure("rollback", e)
            }
        }
        return Result.FAILED
    }
}
