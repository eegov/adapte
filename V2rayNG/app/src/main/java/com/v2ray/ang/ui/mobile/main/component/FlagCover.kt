package com.v2ray.ang.ui.mobile.main.component

import android.graphics.Matrix
import android.graphics.Shader
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas as ImageCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.v2ray.ang.ui.mobile.compose.LocalLiveColors
import com.v2ray.ang.ui.mobile.compose.animationsDisabled
import com.v2ray.ang.ui.mobile.compose.rememberPowerSave
import com.v2ray.ang.ui.mobile.compose.slowFrames
import com.v2ray.ang.ui.mobile.main.PlayerPhase
import com.v2ray.ang.ui.mobile.main.threeBands
import com.v2ray.ang.util.CountryFlag
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Side of the square the cover geometry below is written in. */
private const val COVER_UNITS = 280f

/** Twelve soft waves around a circle. [firmness] 1 turns them into a plain circle. */
private fun Path.setCookie(side: Float, firmness: Float) {
    val unit = side / COVER_UNITS
    val radius = 131f + 3f * firmness
    val wave = 5f * (1f - firmness)
    rewind()
    for (step in 0 until 180) {
        val angle = 2 * PI * step / 180
        val r = (radius + wave * cos(12 * angle).toFloat()) * unit
        val x = side / 2 + r * sin(angle).toFloat()
        val y = side / 2 - r * cos(angle).toFloat()
        if (step == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** Two periods, so a shift by up to one period never shows an end. */
private fun wave(top: Float) = Path().apply {
    moveTo(-COVER_UNITS, top)
    repeat(2) {
        relativeQuadraticTo(70f, -58f, 140f, 0f)
        relativeQuadraticTo(70f, 58f, 140f, 0f)
    }
    lineTo(COVER_UNITS, COVER_UNITS)
    lineTo(-COVER_UNITS, COVER_UNITS)
    close()
}

private const val UPPER_TOP = 112f
private const val LOWER_TOP = 200f

/** A little more than the height of a wave above its middle. */
private const val CREST = 30f

private val upperWave = wave(UPPER_TOP)
private val lowerWave = wave(LOWER_TOP)

/** After this distance both waves are back at the start: the lower one moves at 0.7 of the speed. */
private const val WAVE_LOOP = COVER_UNITS * 10
private const val CALM_SPEED = COVER_UNITS / 11
private const val SEARCH_SPEED = COVER_UNITS / 2.5f

/** From a stop to the fastest waves in 0.8 seconds. */
private const val WAVE_ACCELERATION = SEARCH_SPEED / 0.8f

private fun DrawScope.drawWaves(colors: List<Color>, shift: Float = 0f) {
    scale(size.minDimension / COVER_UNITS, pivot = Offset.Zero) {
        drawRect(colors[0], size = Size(COVER_UNITS, COVER_UNITS))
        translate(left = shift % COVER_UNITS) { drawPath(upperWave, colors[1]) }
        translate(left = COVER_UNITS - shift * 0.7f % COVER_UNITS) { drawPath(lowerWave, colors[2]) }
    }
}

/**
 * Draws the same as [drawWaves] cut out by an edge, for a flag that moves all the time. The processor smooths every
 * contour that is new or has moved, and sends it to the graphics chip. Here nothing of that is left: the wave is a
 * ready picture that slides inside a still shape.
 */
private class MovingWaves(val side: Float) {
    private val unit = side / COVER_UNITS

    /** The crest of a wave over two periods. The last row is solid and goes on down to the bottom. */
    private val picture = ImageBitmap(
        (2 * COVER_UNITS * unit).toInt().coerceAtLeast(1), (2 * CREST * unit).toInt().coerceAtLeast(1), ImageBitmapConfig.Alpha8
    ).also {
        ImageCanvas(it).run {
            scale(unit, unit)
            translate(COVER_UNITS, CREST - UPPER_TOP)
            drawPath(upperWave, Paint().apply { isAntiAlias = true })
        }
    }
    private val upper = ImageShader(picture)
    private val lower = ImageShader(picture)
    private val upperBrush = ShaderBrush(upper)
    private val lowerBrush = ShaderBrush(lower)
    private val place = Matrix()

    private fun Shader.moveTo(x: Float, y: Float) {
        place.setTranslate(x * unit, y * unit)
        setLocalMatrix(place)
    }

    fun DrawScope.drawInside(edge: Path, colors: List<Color>, shift: Float) {
        upper.moveTo(shift % COVER_UNITS - COVER_UNITS, UPPER_TOP - CREST)
        lower.moveTo(-(shift * 0.7f % COVER_UNITS), LOWER_TOP - CREST)
        drawPath(edge, colors[0])
        drawPath(edge, upperBrush, colorFilter = ColorFilter.tint(colors[1]))
        drawPath(edge, lowerBrush, colorFilter = ColorFilter.tint(colors[2]))
    }
}

private fun bands(colors: List<Int>): List<Color>? = threeBands(colors.map(::Color))

@Composable
private fun bandColors(flagCode: String?, on: Boolean): List<Color> {
    val scheme = LocalLiveColors.current.scheme
    // Known colors are there at once, so a turned screen does not repaint the flag from the colors of the theme.
    val known = remember(flagCode) { flagCode?.let(CountryFlag::knownColors)?.let(::bands) }
    val flag by produceState(known, flagCode) {
        value = withContext(Dispatchers.Default) { flagCode?.let(CountryFlag::colors)?.let(::bands) }
    }
    if (!on) return listOf(scheme.surfaceContainerHigh, scheme.surfaceContainerHighest, scheme.outlineVariant)
    return flag ?: listOf(scheme.primaryContainer, scheme.primary, scheme.secondaryContainer)
}

/** The distance the flag has moved. It runs only while the screen is in front, and slows down instead of stopping dead. */
@Composable
private fun waveShift(speed: Float): FloatState {
    val shift = remember { mutableFloatStateOf(0f) }
    val current = remember { floatArrayOf(0f) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(speed, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (animationsDisabled() || speed == 0f && current[0] == 0f) return@repeatOnLifecycle
            slowFrames { seconds ->
                val change = WAVE_ACCELERATION * seconds
                current[0] += (speed - current[0]).coerceIn(-change, change)
                shift.floatValue = (shift.floatValue + current[0] * seconds) % WAVE_LOOP
                speed > 0f || current[0] > 0f
            }
        }
    }
    return shift
}

/**
 * The large picture of the server. A wavy edge means that failover may change the server, a firm circle means
 * that it is pinned. The same is written on the mode button, so the picture is not announced.
 *
 * @param visible the picture can be seen, so it may move.
 * @param atRest nothing else moves on the screen, so the frame rate may follow the slow waves.
 * @param round how far the picture has turned into the round flag of the capsule, from 0 to 1.
 */
@Composable
internal fun FlagCover(
    name: String,
    phase: PlayerPhase,
    pinned: Boolean,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    atRest: Boolean = true,
    round: () -> Float = { 0f },
    flagCode: String? = CountryFlag.countryCode(name)
) {
    val firmness = animateFloatAsState(
        if (pinned) 1f else 0f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "CoverShape"
    )
    val dimmed = phase == PlayerPhase.NO_REPLY || phase == PlayerPhase.OFFLINE
    val opacity = animateFloatAsState(if (dimmed) 0.45f else 1f, label = "CoverOpacity")
    val code = remember(name, flagCode) { CountryFlag.countryCode(name) ?: flagCode }
    val bands = bandColors(code, phase.isOn).map { animateColorAsState(it, tween(600), label = "CoverBand") }
    val powerSave = rememberPowerSave()
    val shift = waveShift(
        when {
            !visible || powerSave -> 0f
            phase == PlayerPhase.CONNECTED -> CALM_SPEED
            phase == PlayerPhase.SEARCHING -> SEARCH_SPEED
            else -> 0f
        }
    )
    val colors = LocalLiveColors.current
    val edge = remember { Path() }
    val moving = remember { arrayOfNulls<MovingWaves>(1) }
    Spacer(
        modifier
            .then(if (atRest) Modifier.preferredFrameRate(60f) else Modifier)
            .graphicsLayer { alpha = opacity.value }
            .drawWithCache {
                // Built again only for a new shape, not for every step of the waves.
                edge.setCookie(size.minDimension, firmness.value + (1f - firmness.value) * round().coerceIn(0f, 1f))
                val side = size.minDimension
                val waves = moving[0]?.takeIf { it.side == side } ?: MovingWaves(side).also { moving[0] = it }
                val line = Stroke(1.dp.toPx())
                onDrawBehind {
                    with(waves) { drawInside(edge, bands.map { it.value }, shift.floatValue) }
                    // A white band would melt into a light screen.
                    drawPath(edge, colors[{ outline }], alpha = 0.35f, style = line)
                }
            }
    )
}

/** Round flags are drawn off the main thread once and shared by all rows. */
private val flagCache = LruCache<Pair<String, Int>, ImageBitmap>(96)

/** A round flag, or neutral waves for a name without a flag. Decorative: the name stands next to it. */
@Composable
internal fun RoundFlag(
    name: String,
    size: Dp,
    modifier: Modifier = Modifier,
    flagCode: String? = CountryFlag.countryCode(name)
) {
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val code = remember(name, flagCode) { CountryFlag.countryCode(name) ?: flagCode }
    val key = code?.let { it to sizePx }
    val image by produceState(key?.let(flagCache::get), key) {
        value = key?.let { wanted ->
            flagCache.get(wanted) ?: withContext(Dispatchers.Default) {
                CountryFlag.bitmap(wanted.first, wanted.second)?.asImageBitmap()
            }?.also { flagCache.put(wanted, it) }
        }
    }
    val flag = image
    if (flag != null) {
        Image(flag, contentDescription = null, modifier = modifier.size(size).clip(CircleShape))
    } else {
        val colors = LocalLiveColors.current
        Canvas(modifier.size(size).clip(CircleShape)) {
            drawWaves(listOf(colors[{ outlineVariant }], colors[{ outline }], colors[{ onSurfaceVariant }]))
        }
    }
}
