package com.v2ray.ang.ui.mobile.compose

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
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
import kotlin.math.roundToInt

internal typealias ColorRole = ColorScheme.() -> Color

private const val COLOR_SCHEME_STEPS = 8

/**
 * The colors of the theme on their way from one scheme to the next.
 *
 * Custom-drawn elements read continuous colors via [get] / [live] without recomposing.
 * Standard Material components wrapped in [Themed] receive a quantized ~8-step interpolated
 * [ColorScheme] (Metrolist ColorSchemeMotion pattern) so palette switches glide smoothly
 * without per-frame full-tree recomposition.
 */
@Stable
internal class LiveColors(initial: ColorScheme) {
    private var fromScheme by mutableStateOf(initial)
    private var from: (ColorRole) -> Color by mutableStateOf({ role -> initial.role() })
    private var to by mutableStateOf(initial)
    private val progress = Animatable(1f)

    /** The scheme the colors move to. */
    val scheme: ColorScheme get() = to

    /** Quantized interpolation step (0..[COLOR_SCHEME_STEPS]) for MaterialTheme consumers. */
    internal val quantizedStep: Int by derivedStateOf {
        (progress.value.coerceIn(0f, 1f) * COLOR_SCHEME_STEPS).roundToInt()
    }

    internal fun quantizedScheme(): ColorScheme {
        val step = quantizedStep
        return when {
            step >= COLOR_SCHEME_STEPS -> to
            step <= 0 -> fromScheme
            else -> interpolateColorScheme(fromScheme, to, step / COLOR_SCHEME_STEPS.toFloat())
        }
    }

    operator fun get(role: ColorRole): Color {
        val part = progress.value
        return if (part >= 1f) to.role() else lerp(from(role), to.role(), part.coerceAtLeast(0f))
    }

    /** Applies [target] in a single frame without stepped interpolation (used for Light/Dark flips). */
    suspend fun snapTo(target: ColorScheme) {
        fromScheme = target
        from = { role -> target.role() }
        to = target
        progress.snapTo(1f)
    }

    /** Starts from the colors on screen, also when the previous change has not finished. */
    suspend fun animateTo(target: ColorScheme, spec: FiniteAnimationSpec<Float>) {
        if (target === to) {
            progress.animateTo(1f, spec)
            return
        }
        val part = progress.value.coerceIn(0f, 1f)
        val oldFrom = from
        val oldFromScheme = fromScheme
        val oldTo = to
        val startScheme = if (part >= 1f) oldTo else interpolateColorScheme(oldFromScheme, oldTo, part)
        if (animationsDisabled()) {
            fromScheme = target
            from = { role -> target.role() }
            to = target
            progress.snapTo(1f)
            return
        }
        progress.snapTo(0f)
        fromScheme = startScheme
        from = if (part >= 1f) { role -> oldTo.role() } else { role -> lerp(oldFrom(role), oldTo.role(), part) }
        to = target
        progress.animateTo(1f, spec)
        fromScheme = target
        from = { role -> target.role() }
    }
}

internal fun interpolateColorScheme(from: ColorScheme, to: ColorScheme, fraction: Float): ColorScheme {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0f) return from
    if (t >= 1f) return to
    return to.copy(
        primary = lerp(from.primary, to.primary, t),
        onPrimary = lerp(from.onPrimary, to.onPrimary, t),
        primaryContainer = lerp(from.primaryContainer, to.primaryContainer, t),
        onPrimaryContainer = lerp(from.onPrimaryContainer, to.onPrimaryContainer, t),
        inversePrimary = lerp(from.inversePrimary, to.inversePrimary, t),
        secondary = lerp(from.secondary, to.secondary, t),
        onSecondary = lerp(from.onSecondary, to.onSecondary, t),
        secondaryContainer = lerp(from.secondaryContainer, to.secondaryContainer, t),
        onSecondaryContainer = lerp(from.onSecondaryContainer, to.onSecondaryContainer, t),
        tertiary = lerp(from.tertiary, to.tertiary, t),
        onTertiary = lerp(from.onTertiary, to.onTertiary, t),
        tertiaryContainer = lerp(from.tertiaryContainer, to.tertiaryContainer, t),
        onTertiaryContainer = lerp(from.onTertiaryContainer, to.onTertiaryContainer, t),
        background = lerp(from.background, to.background, t),
        onBackground = lerp(from.onBackground, to.onBackground, t),
        surface = lerp(from.surface, to.surface, t),
        onSurface = lerp(from.onSurface, to.onSurface, t),
        surfaceVariant = lerp(from.surfaceVariant, to.surfaceVariant, t),
        onSurfaceVariant = lerp(from.onSurfaceVariant, to.onSurfaceVariant, t),
        surfaceTint = lerp(from.surfaceTint, to.surfaceTint, t),
        inverseSurface = lerp(from.inverseSurface, to.inverseSurface, t),
        inverseOnSurface = lerp(from.inverseOnSurface, to.inverseOnSurface, t),
        error = lerp(from.error, to.error, t),
        onError = lerp(from.onError, to.onError, t),
        errorContainer = lerp(from.errorContainer, to.errorContainer, t),
        onErrorContainer = lerp(from.onErrorContainer, to.onErrorContainer, t),
        outline = lerp(from.outline, to.outline, t),
        outlineVariant = lerp(from.outlineVariant, to.outlineVariant, t),
        scrim = lerp(from.scrim, to.scrim, t),
        surfaceBright = lerp(from.surfaceBright, to.surfaceBright, t),
        surfaceDim = lerp(from.surfaceDim, to.surfaceDim, t),
        surfaceContainer = lerp(from.surfaceContainer, to.surfaceContainer, t),
        surfaceContainerHigh = lerp(from.surfaceContainerHigh, to.surfaceContainerHigh, t),
        surfaceContainerHighest = lerp(from.surfaceContainerHighest, to.surfaceContainerHighest, t),
        surfaceContainerLow = lerp(from.surfaceContainerLow, to.surfaceContainerLow, t),
        surfaceContainerLowest = lerp(from.surfaceContainerLowest, to.surfaceContainerLowest, t),
    )
}

internal val LocalLiveColors = staticCompositionLocalOf<LiveColors> { error("AppTheme provides the live colors") }

/** A color for Text and Icon that changes without recomposition. */
@Composable
internal fun live(role: ColorRole): ColorProducer {
    val colors = LocalLiveColors.current
    return remember(colors, role) { ColorProducer { colors[role] } }
}

/**
 * Provides a smoothly stepped (~8 frames) [ColorScheme] to standard Material components.
 * Hidden parts may pass [afterFrames] so they defer recomposition behind visible elements.
 */
@Composable
internal fun Themed(afterFrames: Int = 0, content: @Composable () -> Unit) {
    val colors = LocalLiveColors.current
    if (afterFrames > 0) {
        var scheme by remember { mutableStateOf(colors.scheme) }
        LaunchedEffect(colors.scheme) {
            repeat(afterFrames) { withFrameNanos { } }
            scheme = colors.scheme
        }
        MaterialTheme(colorScheme = scheme, content = content)
    } else {
        MaterialTheme(colorScheme = colors.quantizedScheme(), content = content)
    }
}

internal fun Modifier.liveBackground(colors: LiveColors, radius: Dp = 0.dp, role: ColorRole): Modifier = drawBehind {
    drawRoundRect(colors[role], cornerRadius = CornerRadius(radius.toPx().coerceAtMost(size.minDimension / 2)))
}
