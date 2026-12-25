package com.v2ray.ang.core

/**
 * Tracks when the current VPN/proxy/root session was switched on (`SystemClock.elapsedRealtime()`).
 *
 * Manual server switches and restarts stop and start the service through [com.v2ray.ang.AppConfig.MSG_STATE_RESTART],
 * while auto-tier switches and network handovers reload the core in place. Both keep the original
 * start time; an explicit stop, failed start, or expired restart clears it.
 */
internal class SessionClock(private val restartGraceMs: Long = RESTART_GRACE_MS) {
    @Volatile
    var startedAt: Long = 0L
        private set

    private var carriedStartedAt: Long = 0L
    private var carriedUntil: Long = 0L

    @Synchronized
    fun onStart(now: Long): Long {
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
    fun onRestartRequested(now: Long) {
        val active = startedAt.takeIf { it > 0L }
            ?: carriedStartedAt.takeIf { it > 0L && now in it..carriedUntil }
            ?: return
        carriedStartedAt = active
        carriedUntil = now + restartGraceMs
    }

    /** Drops any carried restart timestamp when an explicit stop arrives. */
    @Synchronized
    fun onExplicitStop() {
        carriedStartedAt = 0L
        carriedUntil = 0L
    }

    /** Clears the active session timestamp while leaving an in-flight restart carry intact. */
    @Synchronized
    fun onCoreStopped() {
        startedAt = 0L
    }

    companion object {
        internal const val RESTART_GRACE_MS = 10_000L
    }
}
