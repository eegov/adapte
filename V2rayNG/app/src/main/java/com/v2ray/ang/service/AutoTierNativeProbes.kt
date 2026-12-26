package com.v2ray.ang.service

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

/**
 * Runs [block] for at most [ms] measured by [sleep], so tests can drive the limit on virtual time.
 * Returns null when the limit expires; cancellation of the caller still propagates.
 */
internal suspend fun <T> withinOrNull(ms: Long, sleep: suspend (Long) -> Unit, block: suspend () -> T): T? {
    var expired = false
    return try {
        coroutineScope {
            val scope = coroutineContext.job
            val timer = launch {
                sleep(ms)
                expired = true
                scope.cancel()
            }
            try {
                block()
            } finally {
                timer.cancel()
            }
        }
    } catch (e: CancellationException) {
        if (!expired) throw e
        currentCoroutineContext().ensureActive()
        null
    }
}

/**
 * Caps concurrent native probes. A JNI call ignores coroutine cancellation, so its slot stays
 * taken until the call returns, also after the caller gave up on a timeout.
 */
internal class NativeProbeLimiter(capacity: Int, private val sleep: suspend (Long) -> Unit) {
    private val slots = Semaphore(capacity)
    private val running = AtomicInteger()

    /** Native calls holding a slot, including calls that outlived their timeout. */
    val inFlight: Int get() = running.get()

    suspend fun measure(workers: CoroutineScope, timeoutMs: Long, onTimeout: () -> Unit = {}, probe: suspend () -> Long): Long {
        slots.acquire()
        running.incrementAndGet()
        val task = try {
            // Report the error to the waiter without cancelling sibling probes in the worker scope.
            workers.async {
                try {
                    Result.success(probe())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        } catch (e: Throwable) {
            running.decrementAndGet()
            slots.release()
            throw e
        }
        task.invokeOnCompletion {
            running.decrementAndGet()
            slots.release()
        }
        return try {
            withinOrNull(timeoutMs, sleep) { task.await().getOrThrow() } ?: run { onTimeout(); -1L }
        } finally {
            task.cancel()
        }
    }
}

internal object AutoTierNativeProbes {
    private val shared = NativeProbeLimiter(AutoTierPolicy.MAX_CANDIDATES) { com.v2ray.ang.extension.delay(it) }

    val inFlight: Int get() = shared.inFlight

    suspend fun measure(workers: CoroutineScope, timeoutMs: Long, onTimeout: () -> Unit = {}, probe: suspend () -> Long): Long =
        shared.measure(workers, timeoutMs, onTimeout, probe)
}
