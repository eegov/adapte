package com.v2ray.ang.util

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot

/**
 * A flag emoji without its waves: an opaque square for a round picture.
 *
 * The font draws a waving cloth, so a square cut out of it has transparent corners and crooked bands. Every column of
 * the cloth has the same height and is only moved up or down, so moving the columns back makes the flag even.
 */
internal class FlatFlag private constructor(val pixels: IntArray, val side: Int) {
    companion object {
        private const val SOLID_ALPHA = 200

        /** The edge of the cloth is smoothed and often has a darker line. */
        private const val TRIM = 0.03f

        /** A column of a rectangular flag is at least this high, compared with the highest one. */
        private const val FULL_COLUMN = 0.85f

        /** Columns are measured in whole pixels, so their edge is averaged over this many neighbours on each side. */
        private const val SMOOTH = 4
        private const val WHITE = 0xFFFFFF

        /** @param box left, top, right and bottom of the visible part. */
        fun of(pixels: IntArray, stride: Int, box: IntArray): FlatFlag? {
            val (left, top, right, bottom) = box
            val width = right - left
            if (width <= 0 || bottom <= top) return null
            val tops = IntArray(width)
            val heights = IntArray(width)
            for (x in 0 until width) {
                fun solidAt(y: Int) = (pixels[y * stride + left + x] ushr 24) >= SOLID_ALPHA
                var above = top
                while (above < bottom && !solidAt(above)) above++
                if (above == bottom) continue
                var below = bottom - 1
                while (!solidAt(below)) below--
                tops[x] = above
                heights[x] = below + 1 - above
            }
            val full = heights.max() * FULL_COLUMN
            val first = heights.indexOfFirst { it >= full }
            val last = heights.indexOfLast { it >= full }
            // The flag of Nepal is not a rectangle, and stretching its columns would turn it into something else.
            val rectangle = full > 0f && last - first + 1 >= width * FULL_COLUMN && (first..last).all { heights[it] >= full }
            return if (rectangle) straighten(pixels, stride, left, tops, heights, first, last)
            else onWhite(pixels, stride, box)
        }

        private fun straighten(
            pixels: IntArray, stride: Int, left: Int, tops: IntArray, heights: IntArray, first: Int, last: Int
        ): FlatFlag? {
            val height = heights.slice(first..last).sorted()[(last - first) / 2] * (1 - 2 * TRIM)
            val columns = (last - first + 1) * (1 - 2 * TRIM)
            val side = minOf(height, columns).toInt()
            if (side <= 0) return null
            val start = first + (last - first + 1 - side) / 2
            val out = IntArray(side * side)
            for (x in 0 until side) {
                val near = (start + x - SMOOTH).coerceAtLeast(first)..(start + x + SMOOTH).coerceAtMost(last)
                val columnTop = near.sumOf { tops[it] } / near.count().toFloat()
                val columnHeight = near.sumOf { heights[it] } / near.count().toFloat()
                for (y in 0 until side) {
                    // Counted from the middle, so a square flag that is cut from above and below stays centered.
                    val part = 0.5f + (y + 0.5f - side / 2f) / height * (1 - 2 * TRIM)
                    out[y * side + x] = between(
                        pixels, stride, left + start + x, columnTop + part * columnHeight - 0.5f,
                        tops[start + x], tops[start + x] + heights[start + x] - 1
                    )
                }
            }
            return FlatFlag(out, side)
        }

        private fun between(pixels: IntArray, stride: Int, x: Int, y: Float, first: Int, last: Int): Int {
            val row = floor(y)
            val above = solid(pixels[row.toInt().coerceIn(first, last) * stride + x])
            val below = solid(pixels[(row.toInt() + 1).coerceIn(first, last) * stride + x])
            return mix(above, below, y - row)
        }

        /** The whole flag inside the circle. */
        private fun onWhite(pixels: IntArray, stride: Int, box: IntArray): FlatFlag? {
            val (left, top, right, bottom) = box
            val centerX = (left + right) / 2f
            val centerY = (top + bottom) / 2f
            var reach = 0f
            for (y in top until bottom) for (x in left until right) {
                if ((pixels[y * stride + x] ushr 24) >= SOLID_ALPHA) reach = maxOf(reach, hypot(x + 0.5f - centerX, y + 0.5f - centerY))
            }
            if (reach <= 0f) return null
            val side = ceil(reach * 2 * (1 + TRIM)).toInt()
            val out = IntArray(side * side) { (0xFF shl 24) or WHITE }
            val shiftX = ((side - (right - left)) / 2f).toInt()
            val shiftY = ((side - (bottom - top)) / 2f).toInt()
            for (y in top until bottom) for (x in left until right) {
                val toX = x - left + shiftX
                val toY = y - top + shiftY
                if (toX in 0 until side && toY in 0 until side) out[toY * side + toX] = solid(pixels[y * stride + x])
            }
            return FlatFlag(out, side)
        }

        /** The pixel over a white ground. */
        private fun solid(pixel: Int): Int {
            val alpha = pixel ushr 24
            return if (alpha == 0xFF) pixel else mix((0xFF shl 24) or WHITE, (0xFF shl 24) or (pixel and WHITE), alpha / 255f)
        }

        private fun mix(from: Int, to: Int, part: Float): Int {
            fun channel(shift: Int): Int {
                val a = (from shr shift) and 0xFF
                val b = (to shr shift) and 0xFF
                return (a + (b - a) * part + 0.5f).toInt().coerceIn(0, 255) shl shift
            }
            return (0xFF shl 24) or channel(16) or channel(8) or channel(0)
        }
    }
}
