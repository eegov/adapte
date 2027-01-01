package com.v2ray.ang.ui.mobile.compose

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.v2ray.ang.util.CountryFlag
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Where the colors of the app come from. */
sealed interface ColorSource {
    /** The running server has no flag: the system palette, or the Adapté one before Android 12. */
    data object System : ColorSource

    /** Ready schemes. [accent] is null for the gray ones of a stopped VPN. */
    class Schemes internal constructor(val accent: Int?, val light: ColorScheme, val dark: ColorScheme) : ColorSource
}

/**
 * The color source of the process. The mobile main screen owns it. It stays null in a process that never opened that
 * screen, for example on TV, and the theme then works as before.
 */
object AppColors {
    private val _source = MutableStateFlow<ColorSource?>(null)
    val source: StateFlow<ColorSource?> = _source.asStateFlow()

    private val off by lazy { graySchemes() }

    /** Call before the first frame, so the screen does not start in the colors of another state. */
    fun start() {
        if (_source.value == null) _source.value = off
    }

    fun showOff() {
        _source.value = off
    }

    /** The colors of the flag of the running server (from the name, or detected exit country). */
    suspend fun showServer(name: String, flagCode: String? = CountryFlag.countryCode(name)) {
        val current = _source.value
        val code = CountryFlag.countryCode(name) ?: flagCode
        // Published only by a caller that is still active, so a slow answer never colors a stopped VPN.
        _source.value = withContext(Dispatchers.Default) {
            val accent = flagAccent(code?.let(CountryFlag::colors).orEmpty())
            when {
                accent == null -> ColorSource.System
                current is ColorSource.Schemes && current.accent == accent -> current
                else -> flagSchemes(accent)
            }
        }
    }
}

private const val MIN_ACCENT_CHROMA = 0.06
private const val MIN_SCHEME_CHROMA = 0.09
private const val MAX_LIGHT_CHROMA = 0.17
// Yellow and green fit high sRGB chroma at dark tone 82 while blue and red clamp near 0.08;
// capping dark chroma balances bright flags with the rest without changing light schemes.
private const val MAX_DARK_CHROMA = 0.115

/** The lightest saturated color of the flag. White, gray and black cannot color an app. */
internal fun flagAccent(flag: List<Int>): Int? = flag
    .filter { OkLch.of(it).chroma >= MIN_ACCENT_CHROMA }
    .maxByOrNull { OkLch.of(it).lightness }

internal fun flagSchemes(accent: Int): ColorSource.Schemes {
    val color = OkLch.of(accent)
    val lightChroma = color.chroma.coerceIn(MIN_SCHEME_CHROMA, MAX_LIGHT_CHROMA)
    val darkChroma = color.chroma.coerceIn(MIN_SCHEME_CHROMA, MAX_DARK_CHROMA)
    return ColorSource.Schemes(
        accent,
        light = lightTones(color.hue, lightChroma, neutral = 0.02, primaryTone = 38.0),
        dark = darkTones(color.hue, darkChroma, neutral = 0.024, primaryTone = 82.0, onPrimaryTone = 18.0)
    )
}

internal fun graySchemes() = ColorSource.Schemes(
    accent = null,
    light = lightTones(GRAY_HUE, chroma = 0.006, neutral = 0.003, primaryTone = 25.0),
    dark = darkTones(GRAY_HUE, chroma = 0.006, neutral = 0.004, primaryTone = 88.0, onPrimaryTone = 11.0)
)

private const val GRAY_HUE = 4.97

// The tones carry the contrast: a role has the same luminance for every hue, so a yellow flag reads like a blue one.
private fun lightTones(hue: Double, chroma: Double, neutral: Double, primaryTone: Double): ColorScheme {
    fun main(tone: Double) = toneColor(hue, chroma, tone)
    fun soft(tone: Double) = toneColor(hue, chroma * 0.45, tone)
    fun third(tone: Double) = toneColor(hue + 1.0, chroma * 0.6, tone)
    fun base(tone: Double) = toneColor(hue, neutral, tone)
    fun container(tone: Double) = toneColor(hue, neutral * 1.6, tone)
    return lightColorScheme().adapteLight().copy(
        primary = main(primaryTone), onPrimary = main(100.0),
        primaryContainer = main(90.0), onPrimaryContainer = main(15.0), inversePrimary = main(80.0),
        secondary = soft(38.0), onSecondary = soft(100.0),
        secondaryContainer = soft(88.0), onSecondaryContainer = soft(15.0),
        tertiary = third(38.0), onTertiary = third(100.0),
        tertiaryContainer = third(90.0), onTertiaryContainer = third(15.0),
        background = base(98.0), onBackground = base(10.0), surface = base(98.0), onSurface = base(10.0),
        surfaceVariant = container(89.0), onSurfaceVariant = base(37.0), surfaceTint = main(primaryTone),
        outline = base(49.0), outlineVariant = container(79.0),
        inverseSurface = base(20.0), inverseOnSurface = base(95.0),
        surfaceContainerLowest = base(100.0), surfaceContainerLow = base(96.0), surfaceContainer = container(93.0),
        surfaceContainerHigh = container(90.0), surfaceContainerHighest = container(87.0),
        surfaceDim = container(86.0), surfaceBright = base(98.0)
    )
}

private fun darkTones(
    hue: Double, chroma: Double, neutral: Double, primaryTone: Double, onPrimaryTone: Double
): ColorScheme {
    fun main(tone: Double) = toneColor(hue, chroma, tone)
    fun soft(tone: Double) = toneColor(hue, chroma * 0.45, tone)
    fun third(tone: Double) = toneColor(hue + 1.0, chroma * 0.6, tone)
    fun base(tone: Double) = toneColor(hue, neutral, tone)
    fun container(tone: Double) = toneColor(hue, neutral * 1.6, tone)
    return darkColorScheme().adapteDark().copy(
        primary = main(primaryTone), onPrimary = main(onPrimaryTone),
        primaryContainer = main(30.0), onPrimaryContainer = main(91.0), inversePrimary = main(38.0),
        secondary = soft(80.0), onSecondary = soft(20.0),
        secondaryContainer = soft(25.0), onSecondaryContainer = soft(91.0),
        tertiary = third(80.0), onTertiary = third(20.0),
        tertiaryContainer = third(30.0), onTertiaryContainer = third(91.0),
        background = base(5.0), onBackground = base(93.0), surface = base(5.0), onSurface = base(93.0),
        surfaceVariant = container(28.0), onSurfaceVariant = base(75.0), surfaceTint = main(primaryTone),
        outline = base(60.0), outlineVariant = container(32.0),
        inverseSurface = base(93.0), inverseOnSurface = base(18.0),
        surfaceContainerLowest = base(3.0), surfaceContainerLow = base(8.0), surfaceContainer = container(12.0),
        surfaceContainerHigh = container(17.0), surfaceContainerHighest = container(23.0),
        surfaceDim = base(5.0), surfaceBright = container(26.0)
    )
}

/** OKLCH keeps the hue of a color while its lightness changes. The hue is in radians. */
internal class OkLch(val lightness: Double, val chroma: Double, val hue: Double) {
    companion object {
        fun of(argb: Int): OkLch {
            val r = linear((argb shr 16) and 0xFF)
            val g = linear((argb shr 8) and 0xFF)
            val b = linear(argb and 0xFF)
            val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
            val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
            val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
            val a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
            val bb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
            return OkLch(0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s, hypot(a, bb), atan2(bb, a))
        }

        private fun linear(channel: Int): Double {
            val c = channel / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
    }
}

private class LinearRgb(val r: Double, val g: Double, val b: Double) {
    val luminance get() = 0.2126 * r + 0.7152 * g + 0.0722 * b
    val inGamut get() = r in GAMUT && g in GAMUT && b in GAMUT

    fun toColor() = Color(encode(r), encode(g), encode(b))

    private fun encode(value: Double): Int {
        val c = value.coerceIn(0.0, 1.0)
        val encoded = if (c <= 0.0031308) 12.92 * c else 1.055 * c.pow(1 / 2.4) - 0.055
        return (encoded * 255 + 0.5).toInt()
    }

    private companion object {
        val GAMUT = -0.0005..1.0005
    }
}

private fun linearRgb(lightness: Double, chroma: Double, hue: Double): LinearRgb {
    val a = chroma * cos(hue)
    val b = chroma * sin(hue)
    val l = (lightness + 0.3963377774 * a + 0.2158037573 * b).let { it * it * it }
    val m = (lightness - 0.1055613458 * a - 0.0638541728 * b).let { it * it * it }
    val s = (lightness - 0.0894841775 * a - 1.2914855480 * b).let { it * it * it }
    return LinearRgb(
        4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
        -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
        -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s
    )
}

/** The color with the CIE lightness [tone], 0 to 100. Gives up saturation when the screen cannot show it. */
internal fun toneColor(hue: Double, chroma: Double, tone: Double): Color {
    val luminance = if (tone > 8) ((tone + 16) / 116).pow(3) else tone / 903.3
    fun solve(c: Double): LinearRgb {
        var low = 0.0
        var high = 1.0
        repeat(20) {
            val middle = (low + high) / 2
            if (linearRgb(middle, c, hue).luminance < luminance) low = middle else high = middle
        }
        return linearRgb(high, c, hue)
    }
    solve(chroma).let { if (it.inGamut) return it.toColor() }
    var low = 0.0
    var high = chroma
    repeat(10) {
        val middle = (low + high) / 2
        if (solve(middle).inGamut) low = middle else high = middle
    }
    return solve(low).toColor()
}
