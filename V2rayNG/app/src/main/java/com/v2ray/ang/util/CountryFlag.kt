package com.v2ray.ang.util

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import java.util.concurrent.ConcurrentHashMap

/**
 * Flag emoji in a server name: detection, removal, a round picture and the main colors.
 *
 * The picture is the system emoji glyph, so every country the device font knows works without a
 * bundled asset or a new dependency. [bitmap] and [colors] draw, so call them off the main thread.
 */
object CountryFlag {
    private const val INDICATOR_FIRST = 0x1F1E6
    private const val INDICATOR_LAST = 0x1F1FF
    private const val RENDER_TEXT_PX = 220f
    private const val PALETTE_PX = 48
    private const val OPAQUE_ALPHA = 200
    private const val MIN_COLOR_DISTANCE_SQ = 60 * 60
    private const val MIN_SHARE_PERCENT = 2
    private const val RIM_COLOR = 0x59808080

    private val paletteCache = ConcurrentHashMap<String, List<Int>>()

    private data class Span(val start: Int, val end: Int, val code: String)

    private fun isIndicator(codePoint: Int) = codePoint in INDICATOR_FIRST..INDICATOR_LAST

    private fun find(name: String): Span? {
        var i = 0
        while (i < name.length) {
            val first = name.codePointAt(i)
            val next = i + Character.charCount(first)
            if (isIndicator(first) && next < name.length) {
                val second = name.codePointAt(next)
                if (isIndicator(second)) {
                    val code = "${'A' + (first - INDICATOR_FIRST)}${'A' + (second - INDICATOR_FIRST)}"
                    return Span(i, next + Character.charCount(second), code)
                }
            }
            i = next
        }
        return null
    }

    /** ISO 3166 code of the first flag emoji in [name], or null when the name has none. */
    fun countryCode(name: String): String? = find(name)?.code

    /** [name] without its first flag emoji, the same flag [countryCode] reports. A second flag stays. */
    fun withoutFlag(name: String): String {
        val span = find(name) ?: return name
        val before = name.substring(0, span.start).trimEnd()
        val after = name.substring(span.end).trimStart()
        return when {
            before.isEmpty() -> after
            after.isEmpty() -> before
            else -> "$before $after"
        }
    }

    private fun isCode(code: String) = code.length == 2 && code.all { it in 'A'..'Z' }

    private fun emoji(code: String): String = buildString {
        code.forEach { appendCodePoint(INDICATOR_FIRST + (it - 'A')) }
    }

    /** The glyph of a flag as it is in the font: usually waving, with a transparent border around it. */
    private class Glyph(val pixels: IntArray, val width: Int, val box: IntArray)

    private fun render(code: String): Glyph? {
        if (!isCode(code)) return null
        val glyph = emoji(code)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = RENDER_TEXT_PX }
        if (!paint.hasGlyph(glyph)) return null
        val metrics = paint.fontMetrics
        val pad = 8
        val width = Math.ceil(paint.measureText(glyph).toDouble()).toInt() + pad * 2
        val height = Math.ceil((metrics.descent - metrics.ascent).toDouble()).toInt() + pad * 2
        val raw = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(raw).drawText(glyph, pad.toFloat(), pad - metrics.ascent, paint)
        val pixels = IntArray(width * height)
        raw.getPixels(pixels, 0, width, 0, 0, width, height)
        raw.recycle()
        val box = opaqueBounds(pixels, width, height) ?: return null
        return Glyph(pixels, width, box)
    }

    /** A round flag [sizePx] wide without gaps, or null when [code] is malformed or the device font has no such flag. */
    fun bitmap(code: String, sizePx: Int): Bitmap? {
        if (sizePx <= 0) return null
        val glyph = render(code) ?: return null
        if (!paletteCache.containsKey(code)) paletteCache.putIfAbsent(code, paletteOf(glyph))
        val flat = FlatFlag.of(glyph.pixels, glyph.width, glyph.box) ?: return null
        return round(flat.pixels, flat.side, sizePx).also { drawRim(it, sizePx) }
    }

    private fun round(square: IntArray, side: Int, sizePx: Int): Bitmap {
        val source = Bitmap.createBitmap(square, side, side, Bitmap.Config.ARGB_8888)
        val scaled = Bitmap.createScaledBitmap(source, sizePx, sizePx, true)
        if (scaled !== source) source.recycle()
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        }
        Canvas(out).drawCircle(sizePx / 2f, sizePx / 2f, sizePx / 2f, paint)
        scaled.recycle()
        return out
    }

    /** A white band would melt into a light screen, and a black one into a dark screen. */
    private fun drawRim(flag: Bitmap, sizePx: Int) {
        val line = sizePx / 40f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = line
            color = RIM_COLOR
        }
        Canvas(flag).drawCircle(sizePx / 2f, sizePx / 2f, (sizePx - line) / 2f, paint)
    }

    /**
     * The colors of the app come from here, so they are taken from the plain square in the middle of the glyph and do
     * not depend on how [bitmap] straightens the flag.
     */
    private fun paletteOf(glyph: Glyph): List<Int> {
        val (left, top, right, bottom) = glyph.box
        val side = minOf(right - left, bottom - top)
        val x = left + (right - left - side) / 2
        val y = top + (bottom - top - side) / 2
        val square = IntArray(side * side)
        for (row in 0 until side) System.arraycopy(glyph.pixels, (y + row) * glyph.width + x, square, row * side, side)
        val small = round(square, side, PALETTE_PX)
        val pixels = IntArray(PALETTE_PX * PALETTE_PX)
        small.getPixels(pixels, 0, PALETTE_PX, 0, 0, PALETTE_PX, PALETTE_PX)
        small.recycle()
        return inFlagOrder(pixels, PALETTE_PX, palette(pixels, 3))
    }

    /** [colors] if they are ready, without drawing the flag. */
    fun knownColors(code: String): List<Int>? = paletteCache[code]

    /** Up to three main colors of the flag, as opaque ARGB, see [inFlagOrder]. Empty when there is no flag. */
    fun colors(code: String): List<Int> {
        paletteCache[code]?.let { return it }
        val glyph = render(code) ?: return emptyList()
        return paletteOf(glyph).also { paletteCache[code] = it }
    }

    /** Left, top, right, bottom of the visible part, or null for a blank image. */
    internal fun opaqueBounds(pixels: IntArray, width: Int, height: Int): IntArray? {
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1
        for (y in 0 until height) for (x in 0 until width) {
            if ((pixels[y * width + x] ushr 24) > 16) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
        return if (maxX < 0) null else intArrayOf(minX, minY, maxX + 1, maxY + 1)
    }

    /**
     * The [maxColors] most frequent colors among the visible [pixels]. Shades closer than a fixed
     * distance count as one color, and a color below 2 percent of the image is noise from smoothing.
     */
    internal fun palette(pixels: IntArray, maxColors: Int = 3): List<Int> {
        val counts = HashMap<Int, Int>()
        val sums = HashMap<Int, LongArray>()
        var total = 0
        for (p in pixels) {
            if ((p ushr 24) < OPAQUE_ALPHA) continue
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            counts[key] = (counts[key] ?: 0) + 1
            val sum = sums.getOrPut(key) { LongArray(3) }
            sum[0] += r.toLong()
            sum[1] += g.toLong()
            sum[2] += b.toLong()
            total++
        }
        val chosen = ArrayList<Int>()
        val ordered = counts.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
        for ((key, count) in ordered) {
            if (chosen.size == maxColors || count * 100 < total * MIN_SHARE_PERCENT) break
            val sum = sums.getValue(key)
            val color = (0xFF shl 24) or ((sum[0] / count).toInt() shl 16) or
                ((sum[1] / count).toInt() shl 8) or (sum[2] / count).toInt()
            if (chosen.none { distanceSq(it, color) < MIN_COLOR_DISTANCE_SQ }) chosen.add(color)
        }
        return chosen
    }

    /**
     * Three colors follow the flag from the top left corner to the bottom right one, so horizontal and
     * vertical bands both keep their order. Fewer colors have no bands to follow and stay most frequent first.
     */
    internal fun inFlagOrder(pixels: IntArray, width: Int, colors: List<Int>): List<Int> {
        if (colors.size < 3) return colors
        val sums = LongArray(colors.size)
        val counts = IntArray(colors.size)
        pixels.forEachIndexed { i, pixel ->
            if ((pixel ushr 24) < OPAQUE_ALPHA) return@forEachIndexed
            val nearest = colors.indices.minBy { distanceSq(colors[it], pixel) }
            sums[nearest] += (i % width + i / width).toLong()
            counts[nearest]++
        }
        return colors.indices.sortedBy { sums[it].toDouble() / counts[it].coerceAtLeast(1) }.map(colors::get)
    }

    private fun distanceSq(a: Int, b: Int): Int {
        val dr = ((a shr 16) and 0xFF) - ((b shr 16) and 0xFF)
        val dg = ((a shr 8) and 0xFF) - ((b shr 8) and 0xFF)
        val db = (a and 0xFF) - (b and 0xFF)
        return dr * dr + dg * dg + db * db
    }
}
