package com.v2ray.ang.service

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull

internal object AutoTierNativeProbes {
    private val slots = Semaphore(AutoTierPolicy.MAX_CANDIDATES)

    suspend fun measure(workers: CoroutineScope, timeoutMs: Long, onTimeout: () -> Unit = {}, probe: suspend () -> Long): Long {
        slots.acquire()
        val task = workers.async { probe() }
        task.invokeOnCompletion { slots.release() }
        return try {
            withTimeoutOrNull(timeoutMs) { task.await() } ?: run { onTimeout(); -1L }
        } finally {
            task.cancel()
        }
    }
}
