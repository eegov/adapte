package com.v2ray.ang.ui.mobile.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal typealias ColorRole = ColorScheme.() -> Color

/**
 * The colors of the theme on their way from one scheme to the next.
 *
 * A new scheme in MaterialTheme recomposes the whole screen, which is too slow for every frame of an animation. So the
 * theme changes once, and the main screens read their colors from here while they draw.
 */
@Stable
internal class LiveColors(initial: ColorScheme) {
    private var from: (ColorRole) -> Color by mutableStateOf({ role -> initial.role() })
    private var to by mutableStateOf(initial)
    private val progress = Animatable(1f)

    /** The scheme the colors move to. */
    val scheme: ColorScheme get() = to

    operator fun get(role: ColorRole): Color {
        val part = progress.value
        return if (part >= 1f) to.role() else lerp(from(role), to.role(), part.coerceAtLeast(0f))
    }

    /** Starts from the colors on screen, also when the previous change has not finished. */
    suspend fun animateTo(target: ColorScheme, spec: FiniteAnimationSpec<Float>) {
        if (target === to) {
            progress.animateTo(1f, spec)
            return
        }
        val part = progress.value
        val oldFrom = from
        val oldTo = to
        progress.snapTo(0f)
        from = if (part >= 1f) { role -> oldTo.role() } else { role -> lerp(oldFrom(role), oldTo.role(), part) }
        to = target
        progress.animateTo(1f, spec)
        from = { role -> target.role() }
    }
}

internal val LocalLiveColors = staticCompositionLocalOf<LiveColors> { error("AppTheme provides the live colors") }

/** A color for Text and Icon that changes without recomposition. */
@Composable
internal fun live(role: ColorRole): ColorProducer {
    val colors = LocalLiveColors.current
    return remember(colors, role) { ColorProducer { colors[role] } }
}

/**
 * The current scheme for ready components, which take their colors from MaterialTheme. Hidden parts wait for
 * [afterFrames] frames, so they do not recompose together with the visible ones.
 */
@Composable
internal fun Themed(afterFrames: Int = 0, content: @Composable () -> Unit) {
    val colors = LocalLiveColors.current
    var scheme by remember { mutableStateOf(colors.scheme) }
    LaunchedEffect(colors.scheme) {
        repeat(afterFrames) { withFrameNanos { } }
        scheme = colors.scheme
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

internal fun Modifier.liveBackground(colors: LiveColors, radius: Dp = 0.dp, role: ColorRole): Modifier = drawBehind {
    drawRoundRect(colors[role], cornerRadius = CornerRadius(radius.toPx().coerceAtMost(size.minDimension / 2)))
}
