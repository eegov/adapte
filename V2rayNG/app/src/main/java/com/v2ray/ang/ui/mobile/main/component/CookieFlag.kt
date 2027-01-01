package com.v2ray.ang.ui.mobile.main.component

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.animationsDisabled
import com.v2ray.ang.ui.mobile.compose.rememberPowerSave
import com.v2ray.ang.ui.mobile.compose.slowFrames
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val COOKIE_CALM_DEG_PER_SEC = 18f // 20s per full revolution
private const val COOKIE_FAST_DEG_PER_SEC = 72f // 5s per full revolution while searching
private const val RING_DEG_PER_SEC = 360f / 0.85f

/**
 * 12-wave scalloped "cookie" shape that morphs smoothly into a plain circle as [firmness] approaches 1.
 */
internal class CookieShape(private val firmness: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val side = size.minDimension
        val unit = side / 280f
        val clamped = firmness.coerceIn(0f, 1f)
        val radius = 131f + 6f * clamped
        val wave = 6.5f * (1f - clamped)
        val path = Path().apply {
            val steps = 120
            for (step in 0 until steps) {
                val angle = 2.0 * PI * step / steps
                val r = (radius + wave * cos(12.0 * angle).toFloat()) * unit
                val x = side / 2f + r * sin(angle).toFloat()
                val y = side / 2f - r * cos(angle).toFloat()
                if (step == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * Upright round flag framed by a Metrolist-style rotating scalloped cookie edge.
 *
 * Outer container rotates `+angle` on GPU via `graphicsLayer { rotationZ }`, while the inner flag
 * counter-rotates `-angle` so the flag remains horizontal. Rotation runs at 30 Hz via [slowFrames]
 * and stops automatically in battery saver, reduced motion, or when the lifecycle is not RESUMED.
 */
@Composable
internal fun CookieFlag(
    name: String,
    size: Dp,
    scalloped: Boolean,
    spin: Boolean,
    modifier: Modifier = Modifier,
    fast: Boolean = false,
    connecting: Boolean = false,
    dimmed: Boolean = false,
    off: Boolean = false,
    flagCode: String? = null,
    ringColor: Color? = null,
    outlineColor: Color? = null,
) {
    val firmness by animateFloatAsState(
        targetValue = if (scalloped && !connecting && !off) 0f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "CookieFirmness",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (dimmed) 0.45f else 1f,
        label = "CookieAlpha",
    )
    val powerSave = rememberPowerSave()
    val lifecycle = LocalLifecycleOwner.current
    val cookieAngle = remember { mutableFloatStateOf(0f) }
    val ringAngle = remember { mutableFloatStateOf(0f) }

    val activeSpinSpeed = when {
        !scalloped || !spin || connecting || off || powerSave -> 0f
        fast -> COOKIE_FAST_DEG_PER_SEC
        else -> COOKIE_CALM_DEG_PER_SEC
    }

    LaunchedEffect(activeSpinSpeed, lifecycle) {
        if (activeSpinSpeed <= 0f) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (animationsDisabled()) return@repeatOnLifecycle
            slowFrames { seconds ->
                cookieAngle.floatValue = (cookieAngle.floatValue + activeSpinSpeed * seconds) % 360f
                true
            }
        }
    }

    LaunchedEffect(connecting, powerSave, lifecycle) {
        if (!connecting) {
            ringAngle.floatValue = 0f
            return@LaunchedEffect
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (animationsDisabled() || powerSave) return@repeatOnLifecycle
            slowFrames { seconds ->
                ringAngle.floatValue = (ringAngle.floatValue + RING_DEG_PER_SEC * seconds) % 360f
                true
            }
        }
    }

    val shape = remember(firmness) { CookieShape(firmness) }
    val colors = LocalLiveColors.current

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = contentAlpha
                    rotationZ = if (firmness < 0.99f) cookieAngle.floatValue else 0f
                }
                .clip(shape)
                .drawWithContent {
                    drawContent()
                    // Hairline outline separates flag bands from matching card and capsule surfaces;
                    // the stroke is centered on the clipped path, so 1.5 dp yields a ~0.75 dp inner rim.
                    val strokeWidth = 1.5.dp.toPx()
                    drawOutline(
                        outline = shape.createOutline(this.size, layoutDirection, this),
                        color = (outlineColor ?: colors[{ outline }]).copy(alpha = 0.30f),
                        style = Stroke(width = strokeWidth),
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            val counterModifier = Modifier.graphicsLayer {
                rotationZ = if (firmness < 0.99f) -cookieAngle.floatValue else 0f
            }
            if (off) {
                RoundFlag(name = "", size = size, modifier = counterModifier, flagCode = null)
            } else {
                RoundFlag(name = name, size = size, modifier = counterModifier, flagCode = flagCode)
            }
        }

        if (connecting) {
            val strokeColor = ringColor ?: colors[{ primary }]
            Canvas(
                modifier = Modifier
                    .requiredSize(size + 6.dp)
                    .graphicsLayer { rotationZ = ringAngle.floatValue },
            ) {
                drawArc(
                    color = strokeColor,
                    startAngle = -90f,
                    sweepAngle = 115f,
                    useCenter = false,
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
    }
}
