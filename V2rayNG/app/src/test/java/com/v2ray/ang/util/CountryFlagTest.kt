package com.v2ray.ang.util

import com.v2ray.ang.handler.notificationAccent
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CountryFlagTest {
    private val de = "\uD83C\uDDE9\uD83C\uDDEA"
    private val fi = "\uD83C\uDDEB\uD83C\uDDEE"
    private val se = "\uD83C\uDDF8\uD83C\uDDEA"

    @Test
    fun `finds and strips flag at start middle and end`() {
        assertEquals("DE", CountryFlag.countryCode("$de Франкфурт"))
        assertEquals("Франкфурт", CountryFlag.withoutFlag("$de Франкфурт"))

        assertEquals("DE", CountryFlag.countryCode("Франк $de фурт"))
        assertEquals("Франк фурт", CountryFlag.withoutFlag("Франк $de фурт"))

        assertEquals("FI", CountryFlag.countryCode("Хельсинки $fi"))
        assertEquals("Хельсинки", CountryFlag.withoutFlag("Хельсинки $fi"))
    }

    @Test
    fun `name without flag returns null code and stays unchanged`() {
        assertNull(CountryFlag.countryCode("Франкфурт #1"))
        assertEquals("Франкфурт #1", CountryFlag.withoutFlag("Франкфурт #1"))
        assertNull(CountryFlag.countryCode(""))
        assertEquals("", CountryFlag.withoutFlag(""))
    }

    @Test
    fun `two flags pick the first and keep the second in the name`() {
        assertEquals("DE", CountryFlag.countryCode("$de $fi Реле"))
        assertEquals("$fi Реле", CountryFlag.withoutFlag("$de $fi Реле"))

        assertEquals("FI", CountryFlag.countryCode("$fi$se Скандинавия"))
        assertEquals("$se Скандинавия", CountryFlag.withoutFlag("$fi$se Скандинавия"))
    }

    @Test
    fun `single flag without text yields code and empty stripped name`() {
        assertEquals("DE", CountryFlag.countryCode(de))
        assertEquals("", CountryFlag.withoutFlag(de))
    }

    @Test
    fun `palette returns up to three main colors ordered by frequency and merges close shades`() {
        val red = 0xFFD80027.toInt()
        val redShade = 0xFFC01020.toInt()
        val yellow = 0xFFFFDA44.toInt()
        val black = 0xFF202020.toInt()
        val noiseGreen = 0xFF00C000.toInt()
        val transparentBlue = 0x400000FF

        val pixels = IntArray(200)
        var i = 0
        repeat(60) { pixels[i++] = yellow }
        repeat(45) { pixels[i++] = red }
        repeat(10) { pixels[i++] = redShade }
        repeat(40) { pixels[i++] = black }
        repeat(2) { pixels[i++] = noiseGreen } // < 2% of opaque pixels
        repeat(43) { pixels[i++] = transparentBlue }

        val colors = CountryFlag.palette(pixels, 3)
        assertEquals(3, colors.size)
        assertEquals(yellow, colors[0])
        assertEquals(red, colors[1])
        assertEquals(black, colors[2])
    }

    @Test
    fun `opaqueBounds finds tight rectangle and returns null for empty image`() {
        val empty = IntArray(16)
        assertNull(CountryFlag.opaqueBounds(empty, 4, 4))

        val pixels = IntArray(25)
        pixels[1 * 5 + 2] = 0xFF112233.toInt()
        pixels[3 * 5 + 4] = 0xFF445566.toInt()
        pixels[0 * 5 + 0] = 0x10FFFFFF // alpha 16 is treated as transparent
        assertArrayEquals(intArrayOf(2, 1, 5, 4), CountryFlag.opaqueBounds(pixels, 5, 5))
    }

    @Test
    fun `notificationAccent skips white and gray and returns null without saturated colors`() {
        val white = 0xFFF5F5F5.toInt()
        val gray = 0xFF808080.toInt()
        val dark = 0xFF222222.toInt()
        val blue = 0xFF1D5FB4.toInt()
        val yellow = 0xFFF5C02E.toInt()

        assertEquals(blue, notificationAccent(listOf(white, blue)))
        assertEquals(yellow, notificationAccent(listOf(dark, gray, yellow, blue)))
        assertNull(notificationAccent(listOf(white, gray, dark)))
        assertNull(notificationAccent(emptyList()))
    }

    @Test
    fun bandsKeepTheirOrderInBothDirections() {
        val black = 0xFF000000.toInt()
        val red = 0xFFDD0000.toInt()
        val gold = 0xFFFFCC00.toInt()
        val bands = listOf(black, red, gold)
        val shuffled = listOf(gold, black, red)
        val horizontal = IntArray(81) { bands[it / 9 / 3] }
        val vertical = IntArray(81) { bands[it % 9 / 3] }
        assertEquals(bands, CountryFlag.inFlagOrder(horizontal, 9, shuffled))
        assertEquals(bands, CountryFlag.inFlagOrder(vertical, 9, shuffled))
    }
}
