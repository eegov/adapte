package com.v2ray.ang.ui.mobile.compose

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChangedIgnoreConsumed
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

/** Springs of Material 3 Expressive. */
internal val AppMotion: MotionScheme = MotionScheme.expressive()

/** The same spring for a value from 0 to 1 that moves things across the whole screen, so it must not stop 1 % early. */
internal fun FiniteAnimationSpec<Float>.fine(): FiniteAnimationSpec<Float> =
    if (this is SpringSpec<Float>) spring(dampingRatio, stiffness, visibilityThreshold = 0.0005f) else this

/** Animations are switched off in the system. Compose then jumps to the end by itself, endless motion must not start. */
internal suspend fun animationsDisabled(): Boolean =
    currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f

/** The pace of motion that never ends. Slow waves look the same at the full rate of the screen and cost four times more. */
private const val SLOW_FRAME_NANOS = 1_000_000_000L / 30

/** The sleep ends a little early, or it would miss the frame it waits for. */
private const val WAKE_EARLY_NANOS = 3_000_000L

/**
 * Calls [onFrame] with the seconds since the last call, at most 30 times a second on any screen, until it returns
 * false. It sleeps in between and asks for no frames, so the screen and the processor rest too.
 */
internal suspend fun slowFrames(
    now: () -> Long = System::nanoTime,
    sleep: suspend (millis: Long) -> Unit = { delay(it) },
    onFrame: (seconds: Float) -> Boolean
) {
    var last = withFrameNanos { it }
    var goesOn = true
    while (goesOn) {
        sleep(((last + SLOW_FRAME_NANOS - WAKE_EARLY_NANOS - now()) / 1_000_000).coerceAtLeast(1))
        withFrameNanos { frame ->
            goesOn = onFrame(((frame - last) / 1e9f).coerceIn(0f, 0.1f))
            last = frame
        }
    }
}

/** Whether the battery saver is on. Motion that only decorates stops then. */
@Composable
internal fun rememberPowerSave(): Boolean {
    val context = LocalContext.current
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var saving by remember(power) { mutableStateOf(power?.isPowerSaveMode == true) }
    DisposableEffect(context, power) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                saving = power?.isPowerSaveMode == true
            }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        saving = power?.isPowerSaveMode == true
        onDispose { context.unregisterReceiver(receiver) }
    }
    return saving
}

/** Where [value] is between [start] and [end], from 0 to 1. */
internal fun ramp(value: Float, start: Float, end: Float): Float = ((value - start) / (end - start)).coerceIn(0f, 1f)

/**
 * Shrinks the element while a finger is on it. Inside a scrolling list the ripple waits to see whether the finger
 * scrolls, this does not.
 */
@Composable
internal fun Modifier.pressFeedback(enabled: Boolean = true, pressedScale: Float = 0.97f): Modifier {
    var pressed by remember { mutableStateOf(false) }
    val scale = animateFloatAsState(
        if (pressed && enabled) pressedScale else 1f, AppMotion.fastSpatialSpec<Float>().fine(), label = "Press"
    )
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            pressed = true
            try {
                do {
                    // The last pass, where a scrolling parent has already taken the movement for itself.
                    val change = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id }
                } while (change != null && change.pressed && !(change.isConsumed && change.positionChangedIgnoreConsumed()))
            } finally {
                pressed = false
            }
        }
    }
}
