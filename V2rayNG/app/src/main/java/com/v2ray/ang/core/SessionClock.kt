package com.v2ray.ang.core

/**
 * Tracks when the current VPN/proxy/root session was switched on (`SystemClock.elapsedRealtime()`).
 *
 * Only a full service restart needs a carry. In-place core changes leave the clock running.
 */
internal class SessionClock(private val restartGraceMs: Long = RESTART_GRACE_MS) {
    @Volatile
    var startedAt: Long = 0L
        private set

    private var carriedStartedAt: Long = 0L
    private var carriedUntil: Long = 0L
    private var pendingRestart: Any? = null

    @Synchronized
    fun onStart(now: Long): Long {
        pendingRestart = null
        val next = if (carriedStartedAt > 0L && now in carriedStartedAt..carriedUntil) {
            carriedStartedAt
        } else {
            now
        }
        carriedStartedAt = 0L
        carriedUntil = 0L
        startedAt = next
        return next
    }

    @Synchronized
    fun onStartFailed() {
        startedAt = 0L
        carriedStartedAt = 0L
        carriedUntil = 0L
    }

    /** Carries [startedAt] across the stop/start gap of a service restart. */
    @Synchronized
    fun onRestartRequested(now: Long): Any {
        val ticket = Any()
        pendingRestart = ticket
        val active = startedAt.takeIf { it > 0L }
            ?: carriedStartedAt.takeIf { it > 0L && now in it..carriedUntil }
            ?: return ticket
        carriedStartedAt = active
        carriedUntil = now + restartGraceMs
        return ticket
    }

    @Synchronized
    fun shouldRestart(ticket: Any) = pendingRestart === ticket

    @Synchronized
    fun dispatchRestart(ticket: Any, start: () -> Unit) {
        if (pendingRestart === ticket) start()
    }

    @Synchronized
    fun cancelRestart(ticket: Any) {
        if (shouldRestart(ticket)) onExplicitStop()
    }

    /** Drops any carried restart timestamp when an explicit stop arrives. */
    @Synchronized
    fun onExplicitStop() {
        pendingRestart = null
        carriedStartedAt = 0L
        carriedUntil = 0L
    }

    /** Clears the active session timestamp while leaving an in-flight restart carry intact. */
    @Synchronized
    fun onCoreStopped() {
        startedAt = 0L
    }

    /** True while a full service restart carries the current session timestamp. */
    @Synchronized
    fun hasRestartCarry(now: Long): Boolean =
        carriedStartedAt > 0L && now in carriedStartedAt..carriedUntil

    companion object {
        internal const val RESTART_GRACE_MS = 10_000L
    }
}
