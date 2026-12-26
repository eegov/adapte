package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Lets the rows of a list that nobody scrolls yet appear one per frame. A screenful at once takes many frames. */
internal class RowWarmup {
    private val turn = Mutex()

    /** Rows that still have the height of an empty one. A long name makes the real row higher. */
    var waiting by mutableIntStateOf(0)
        private set

    fun enter() { waiting++ }
    fun leave() { waiting-- }

    suspend fun await() = turn.withLock { withFrameNanos { } }
}

/** True once the row may be composed. A row that comes in under the finger is ready at once. */
@Composable
internal fun RowWarmup?.rowReady(): Boolean {
    var ready by remember { mutableStateOf(this == null) }
    if (!ready && this != null) DisposableEffect(this) {
        enter()
        onDispose { leave() }
    }
    if (!ready) LaunchedEffect(this) {
        this@rowReady?.await()
        ready = true
    }
    return ready
}
