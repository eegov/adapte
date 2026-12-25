package com.v2ray.ang.ui.mobile.main.component

import android.util.LruCache
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.v2ray.ang.ui.mobile.main.threeBands
import com.v2ray.ang.util.CountryFlag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Side of the square the cover geometry below is written in. */
private const val COVER_UNITS = 280f

/** Twelve soft waves around a circle. [firmness] 1 turns them into a plain circle. */
private data class CookieShape(val firmness: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val unit = size.minDimension / COVER_UNITS
        val radius = 131f + 3f * firmness
        val wave = 5f * (1f - firmness)
        val path = Path()
        for (step in 0 until 180) {
            val angle = 2 * PI * step / 180
            val r = (radius + wave * cos(12 * angle).toFloat()) * unit
            val x = size.width / 2 + r * sin(angle).toFloat()
            val y = size.height / 2 - r * cos(angle).toFloat()
            if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }
}

private fun wave(top: Float) = Path().apply {
    moveTo(0f, top)
    relativeQuadraticTo(70f, -58f, 140f, 0f)
    relativeQuadraticTo(70f, 58f, 140f, 0f)
    lineTo(COVER_UNITS, COVER_UNITS)
    lineTo(0f, COVER_UNITS)
    close()
}

private val upperWave = wave(112f)
private val lowerWave = wave(200f)

private fun DrawScope.drawWaves(colors: List<Color>) {
    scale(size.minDimension / COVER_UNITS, pivot = Offset.Zero) {
        drawRect(colors[0], size = Size(COVER_UNITS, COVER_UNITS))
        drawPath(upperWave, colors[1])
        drawPath(lowerWave, colors[2])
    }
}

@Composable
private fun bandColors(name: String, on: Boolean): List<Color> {
    val scheme = MaterialTheme.colorScheme
    if (!on) return listOf(scheme.surfaceContainerHigh, scheme.surfaceContainerHighest, scheme.outlineVariant)
    val flag = remember(name) {
        CountryFlag.countryCode(name)?.let(CountryFlag::colors)?.let { colors -> threeBands(colors.map(::Color)) }
    }
    return flag ?: listOf(scheme.primaryContainer, scheme.primary, scheme.secondaryContainer)
}

/**
 * The large picture of the server. A wavy edge means that failover may change the server, a firm circle means
 * that it is pinned. The same is written on the mode button, so the picture is not announced.
 */
@Composable
internal fun FlagCover(name: String, on: Boolean, pinned: Boolean, dimmed: Boolean, modifier: Modifier = Modifier) {
    val firmness by animateFloatAsState(
        if (pinned) 1f else 0f,
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "CoverShape"
    )
    val opacity by animateFloatAsState(if (dimmed) 0.45f else 1f, label = "CoverOpacity")
    val colors = bandColors(name, on)
    Canvas(modifier.alpha(opacity).clip(CookieShape(firmness))) { drawWaves(colors) }
}

/** Round flags are drawn off the main thread once and shared by all rows. */
private val flagCache = LruCache<Pair<String, Int>, ImageBitmap>(96)

/** A round flag, or neutral waves for a name without a flag. Decorative: the name stands next to it. */
@Composable
internal fun RoundFlag(name: String, size: Dp, modifier: Modifier = Modifier) {
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val code = remember(name) { CountryFlag.countryCode(name) }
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
        val scheme = MaterialTheme.colorScheme
        val neutral = listOf(scheme.outlineVariant, scheme.outline, scheme.onSurfaceVariant)
        Canvas(modifier.size(size).clip(CircleShape)) { drawWaves(neutral) }
    }
}
