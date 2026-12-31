package com.v2ray.ang.ui.main

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.v2ray.ang.ui.mobile.compose.OkLch
import com.v2ray.ang.ui.mobile.compose.PingLevel
import com.v2ray.ang.ui.mobile.compose.color
import com.v2ray.ang.ui.mobile.compose.flagAccent
import com.v2ray.ang.ui.mobile.compose.flagSchemes
import com.v2ray.ang.ui.mobile.compose.graySchemes
import com.v2ray.ang.ui.mobile.compose.toneColor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class FlagSchemeTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun textIsLegibleForEveryPossibleFlagColor() {
        val levels = listOf(0, 51, 102, 153, 204, 255)
        for (r in levels) for (g in levels) for (b in levels) {
            val accent = flagAccent(listOf(0xFF shl 24 or (r shl 16) or (g shl 8) or b)) ?: continue
            val schemes = flagSchemes(accent)
            check(schemes.light, dark = false, "light $r,$g,$b")
            check(schemes.dark, dark = true, "dark $r,$g,$b")
        }
    }

    @Test
    fun textIsLegibleWhileTheVpnIsOff() {
        val schemes = graySchemes()
        check(schemes.light, dark = false, "light")
        check(schemes.dark, dark = true, "dark")
    }

    @Test
    fun accentIsTheLightestSaturatedColor() {
        val gold = 0xFFFFCC00.toInt()
        assertEquals(gold, flagAccent(listOf(black, 0xFFDD0000.toInt(), gold)))
        val blue = 0xFF002F6C.toInt()
        assertEquals(blue, flagAccent(listOf(white, blue)))
    }

    @Test
    fun flagWithoutSaturatedColorHasNoAccent() {
        assertNull(flagAccent(emptyList()))
        assertNull(flagAccent(listOf(white, black, 0xFF808080.toInt())))
    }

    @Test
    fun schemeKeepsTheHueOfTheFlag() {
        for (accent in listOf(0xFFFFCC00, 0xFF002F6C, 0xFFD80027, 0xFF009B3A).map { it.toInt() }) {
            val primary = flagSchemes(accent).dark.primary
            val argb = 0xFF shl 24 or ((primary.red * 255).toInt() shl 16) or
                ((primary.green * 255).toInt() shl 8) or (primary.blue * 255).toInt()
            assertTrue(abs(OkLch.of(argb).hue - OkLch.of(accent).hue) < 0.1, Integer.toHexString(accent))
        }
    }

    @Test
    fun darkPrimaryChromaIsCappedForBrightFlagsWithoutChangingLightMode() {
        val yellow = 0xFFFFCE00.toInt()
        val schemes = flagSchemes(yellow)
        val darkPrimaryArgb = 0xFF shl 24 or
            ((schemes.dark.primary.red * 255).toInt() shl 16) or
            ((schemes.dark.primary.green * 255).toInt() shl 8) or
            (schemes.dark.primary.blue * 255).toInt()
        val darkChroma = OkLch.of(darkPrimaryArgb).chroma
        assertTrue(darkChroma in 0.09..0.12, "Expected calm dark yellow chroma, got $darkChroma")

        val blue = 0xFF21468B.toInt()
        val blueLight = flagSchemes(blue).light.primary
        val blueLightArgb = 0xFF shl 24 or
            ((blueLight.red * 255).toInt() shl 16) or
            ((blueLight.green * 255).toInt() shl 8) or
            (blueLight.blue * 255).toInt()
        assertTrue(OkLch.of(blueLightArgb).chroma > 0.115, "Light scheme should keep full blue saturation")
    }

    @Test
    fun toneSetsTheLuminance() {
        assertEquals(Color.White, toneColor(1.0, 0.1, 100.0))
        // CIE lightness 50 is a luminance of 0.184 for any hue.
        for (hue in 0..6) assertEquals(0.184f, toneColor(hue.toDouble(), 0.12, 50.0).luminance(), 0.006f)
    }

    private fun check(scheme: ColorScheme, dark: Boolean, name: String) = with(scheme) {
        for (base in listOf(surface, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)) {
            for (text in listOf(onSurface, onSurfaceVariant, primary, error) + PingLevel.entries.map { it.color(dark) }) {
                contrast(text, base, name)
            }
        }
        contrast(onPrimary, primary, name)
        contrast(onSecondaryContainer, secondaryContainer, name)
        contrast(onPrimaryContainer, primaryContainer, name)
        contrast(inverseOnSurface, inverseSurface, name)
    }

    private fun contrast(a: Color, b: Color, name: String) {
        val x = a.luminance()
        val y = b.luminance()
        val ratio = (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05)
        assertTrue(ratio >= 4.5, "$name: $a on $b is $ratio")
    }
}
