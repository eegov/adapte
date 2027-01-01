package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.animationsDisabled
import com.v2ray.ang.ui.mobile.compose.rememberPowerSave
import com.v2ray.ang.ui.mobile.compose.slowFrames
import kotlin.math.PI
import kotlin.math.sin

private const val CYCLE_SECONDS = 0.95f
private val PHASE_OFFSETS = floatArrayOf(0f, 0.15f, 0.30f)

/**
 * Animated 3-dot wave shown in place of a latency number while a server is being pinged.
 * Runs at 30 Hz via [slowFrames] and degrades to calm static dots in battery saver or reduced motion.
 */
@Composable
internal fun PingDotsIndicator(
    color: Color,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.connection_test_testing)
    val powerSave = rememberPowerSave()
    val lifecycle = LocalLifecycleOwner.current
    val phase = remember { mutableFloatStateOf(0f) }
    val staticMode = remember { androidx.compose.runtime.mutableStateOf(false) }

    LaunchedEffect(powerSave, lifecycle) {
        if (powerSave) {
            staticMode.value = true
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (animationsDisabled()) {
                staticMode.value = true
                return@repeatOnLifecycle
            }
            staticMode.value = false
            slowFrames { seconds ->
                phase.floatValue = (phase.floatValue + seconds / CYCLE_SECONDS) % 1f
                true
            }
        }
    }

    Canvas(
        modifier = modifier
            .width(22.dp)
            .height(16.dp)
            .semantics { contentDescription = label },
    ) {
        val radius = 2.25.dp.toPx()
        val gap = 3.dp.toPx()
        val step = radius * 2 + gap
        val totalWidth = radius * 6 + gap * 2
        val startX = (size.width - totalWidth) / 2f + radius
        val baseY = size.height / 2f
        val lift = 2.5.dp.toPx()
        val isStatic = staticMode.value
        val currentPhase = phase.floatValue

        for (i in 0 until 3) {
            val wave = if (isStatic) {
                0.5f
            } else {
                val p = (currentPhase - PHASE_OFFSETS[i] + 1f) % 1f
                if (p < 0.6f) sin(PI * p / 0.6f).toFloat().coerceIn(0f, 1f) else 0f
            }
            val alpha = 0.28f + 0.72f * wave
            val y = baseY - lift * wave
            drawCircle(
                color = color.copy(alpha = alpha),
                radius = radius,
                center = Offset(startX + i * step, y),
            )
        }
    }
}
