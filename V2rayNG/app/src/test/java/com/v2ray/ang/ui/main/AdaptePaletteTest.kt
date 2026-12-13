package com.v2ray.ang.ui.main

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.v2ray.ang.ui.mobile.compose.adapteDark
import com.v2ray.ang.ui.mobile.compose.adapteLight
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AdaptePaletteTest {
    @Test
    fun mobileTextRemainsLegibleInBothPalettes() {
        for (scheme in listOf(lightColorScheme().adapteLight(), darkColorScheme().adapteDark())) {
            with(scheme) {
                for (foreground in listOf(primary, secondary, tertiary, error, onSurface, onSurfaceVariant)) {
                    for (base in listOf(surface, surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest)) {
                        checkContrast(foreground, base)
                    }
                }
                checkContrast(onPrimary, primary)
                checkContrast(onTertiary, tertiary)
                checkContrast(onPrimaryContainer, primaryContainer)
                checkContrast(onTertiaryContainer, tertiaryContainer)
                checkContrast(inverseOnSurface, inverseSurface)
                checkContrast(onErrorContainer, errorContainer)
            }
        }
    }

    private fun checkContrast(a: Color, b: Color) {
        val x = a.luminance()
        val y = b.luminance()
        assertTrue((maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) >= 4.5)
    }
}
