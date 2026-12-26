package com.v2ray.ang.util

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class FlatFlagTest {
    private val red = 0xFFD80027.toInt()
    private val white = 0xFFFFFFFF.toInt()
    private val blue = 0xFF0052B4.toInt()
    private val size = 128

    /** A waved cloth: every column of [paint] is moved up or down. Colors are given in parts of the flag. */
    private fun cloth(width: Int, height: Int, wave: Int, paint: (Float, Float) -> Int?): Pair<IntArray, IntArray> {
        val pixels = IntArray(size * size)
        val left = (size - width) / 2
        val top = (size - height) / 2
        for (x in 0 until width) {
            val shift = (wave * sin(2 * PI * x / width)).roundToInt()
            for (y in 0 until height) paint((x + 0.5f) / width, (y + 0.5f) / height)?.let {
                pixels[(top + shift + y) * size + left + x] = it
            }
        }
        return pixels to CountryFlag.opaqueBounds(pixels, size, size)!!
    }

    private fun flat(cloth: Pair<IntArray, IntArray>) = FlatFlag.of(cloth.first, size, cloth.second)!!

    @Test
    fun wavedBandsBecomeEven() {
        val flag = flat(cloth(116, 80, 6) { _, y -> if (y < 1 / 3f) red else if (y < 2 / 3f) white else blue })
        assertTrue(flag.pixels.all { it ushr 24 == 255 }, "a gap")
        for ((part, color) in listOf(0.02f to red, 0.25f to red, 0.5f to white, 0.75f to blue, 0.98f to blue)) {
            val y = (part * flag.side).toInt()
            for (x in 0 until flag.side) assertEquals(color, flag.pixels[y * flag.side + x], "$x,$y")
        }
    }

    @Test
    fun crossStaysInTheMiddle() {
        val flag = flat(cloth(100, 100, 4) { x, y -> if (x in 0.4f..0.6f || y in 0.4f..0.6f) white else red })
        val middle = flag.side / 2
        assertEquals(white, flag.pixels[middle * flag.side + middle])
        assertEquals(white, flag.pixels[middle * flag.side + 2])
        assertEquals(red, flag.pixels[2 * flag.side + 2])
        assertEquals(red, flag.pixels[flag.pixels.size - 1])
    }

    @Test
    fun pennantIsShownWholeOnWhite() {
        val flag = flat(cloth(90, 110, 0) { x, y -> if (x < y) red else null })
        assertTrue(flag.pixels.all { it ushr 24 == 255 }, "a gap")
        assertEquals(white, flag.pixels[0])
        assertTrue(red in flag.pixels.toList())
    }
}
