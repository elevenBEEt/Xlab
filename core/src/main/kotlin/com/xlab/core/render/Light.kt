package com.xlab.core.render

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import java.util.Random
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Light that falls on the film besides the picture itself, as a small map of a frame: [width] by [height] points, each for a square of
 * [cell] pixels. First all of red, then green, then blue, in linear light.
 */
class LightMap(val cell: Int, val width: Int, val height: Int, val data: FloatArray) {
    /** The light at a pixel of the frame, between the four points around it. */
    fun at(channel: Int, x: Int, y: Int): Float {
        val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, width - 1f)
        val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, height - 1f)
        val x0 = floor(fx).toInt()
        val y0 = floor(fy).toInt()
        val x1 = minOf(x0 + 1, width - 1)
        val y1 = minOf(y0 + 1, height - 1)
        val from = channel * width * height
        fun row(j: Int) = data[from + j * width + x0] + (data[from + j * width + x1] - data[from + j * width + x0]) * (fx - x0)
        return row(y0) + (row(y1) - row(y0)) * (fy - y0)
    }
}

/** Only what is brighter than this glows, 230 of 255. The brightest white walls in the test photos lie at 180. */
private const val BRIGHT = 0.9f

/** On film the red layer lies at the bottom, so the light thrown back reaches it first and blue last. */
private val GLOW = floatArrayOf(1f, 0.35f, 0.08f)
private val LEAK = floatArrayOf(1f, 0.3f, 0.06f)

/** How bright the glow beside a large white area gets, in linear light, at full strength. */
private const val MOST = 0.5f

/**
 * Halation and light leaks. Bright light goes through the film, is thrown back by what lies behind it and exposes the film again
 * around the bright spot. That happens before the film turns light into color, so it is added before the look.
 *
 * @return null when there is nothing to add
 */
fun lightFor(src: PackedImage, frame: Frame, glow: Float, leak: Float, seed: Int, native: Boolean = NativeImage.available): LightMap? {
    val cell = maxOf(1, (maxOf(frame.width, frame.height) / 510f).roundToInt())
    val w = (frame.width + cell - 1) / cell
    val h = (frame.height + cell - 1) / cell
    if (glow <= 0f && leak <= 0f) return null
    if (native) {
        val pixels = src.direct
        val data = if (pixels != null) NativeImage.lightForDirect(pixels, src.width, src.height, frame.x, frame.y, frame.width, frame.height, glow, leak, seed)
        else NativeImage.lightFor(src.data, src.width, src.height, frame.x, frame.y, frame.width, frame.height, glow, leak, seed)
        return data?.let { LightMap(cell, w, h, it) }
    }
    val spots = if (glow <= 0f) null else brightSpots(src, frame, cell, w, h)
    if (spots == null && leak <= 0f) return null
    val out = FloatArray(3 * w * h)
    if (spots != null) {
        // about 0.3 and 1.3 percent of the long side, ending for good at 4 percent
        val near = blurred(spots, w, h, 1)
        val far = blurred(spots, w, h, 6)
        for (i in spots.indices) {
            // the bright spot itself is white already
            val g = 0.7f * near[i] + 0.3f * far[i] - spots[i]
            if (g <= 1e-4f) continue
            // a lamp is far brighter than white paper, but the picture shows both as white, so small spots get more than their size says
            val v = MOST * glow * 1.3f * g / (g + 0.3f)
            for (c in 0..2) out[c * w * h + i] = v * GLOW[c]
        }
    }
    if (leak > 0f) addLeak(out, w, h, leak, seed)
    return LightMap(cell, w, h, out)
}

/** How much of each square is glaringly bright, from 0 to 1, or null when nothing is. */
private fun brightSpots(src: PackedImage, frame: Frame, cell: Int, w: Int, h: Int): FloatArray? {
    val out = FloatArray(w * h)
    // every second pixel in both directions finds even the smallest lamp
    val step = if (cell >= 4) 2 else 1
    parallelChunks(h, 16) { from, until ->
        for (j in from until until) for (y in j * cell until minOf((j + 1) * cell, frame.height) step step) {
            val line = (y + frame.y) * src.width + frame.x
            for (x in 0 until frame.width step step) {
                val v = src[line + x]
                val r = v shr 20 and 1023
                val g = v shr 10 and 1023
                val b = v and 1023
                val light = maxOf(r, g, b) * 4 + r + 2 * g + b
                if (light <= 8 * 1023 * BRIGHT) continue
                val e = (light / (8 * 1023f) - BRIGHT) / (1f - BRIGHT)
                out[j * w + x / cell] += e * e
            }
        }
    }
    if (out.all { it == 0f }) return null
    for (j in 0 until h) for (i in 0 until w) {
        val high = (minOf((j + 1) * cell, frame.height) - j * cell + step - 1) / step
        var wide = 0
        var x = (i * cell + step - 1) / step * step
        while (x < minOf((i + 1) * cell, frame.width)) { wide++; x += step }
        out[j * w + i] /= maxOf(1, high * wide)
    }
    return out
}

/** Three plain averages in a row look like a soft lens and end after three times [reach]. */
private fun blurred(a: FloatArray, w: Int, h: Int, reach: Int): FloatArray {
    var from = a.copyOf()
    var to = FloatArray(a.size)
    repeat(3) {
        for ((lines, length, stride, next) in listOf(listOf(h, w, 1, w), listOf(w, h, w, 1))) {
            for (line in 0 until lines) {
                val start = line * next
                fun at(i: Int) = from[start + i.coerceIn(0, length - 1) * stride]
                var sum = 0f
                for (i in -reach..reach) sum += at(i)
                for (i in 0 until length) {
                    to[start + i * stride] = sum / (2 * reach + 1)
                    sum += at(i + reach + 1) - at(i - reach)
                }
            }
            from = to.also { to = from }
        }
    }
    return from
}

/** Light that came in through a gap at one side of the camera, another one for every [seed]. */
private fun addLeak(out: FloatArray, w: Int, h: Int, strength: Float, seed: Int) {
    val rnd = Random(seed * 7919L)
    val side = rnd.nextInt(4)
    val center = 0.15f + 0.7f * rnd.nextFloat()
    val spread = 0.2f + 0.25f * rnd.nextFloat()
    val reach = 0.07f + 0.08f * rnd.nextFloat()
    val slope = 0.5f * (rnd.nextFloat() - 0.5f)
    for (j in 0 until h) for (i in 0 until w) {
        val x = (i + 0.5f) / w
        val y = (j + 0.5f) / h
        val along = if (side < 2) y else x
        val away = (when (side) { 0 -> x; 1 -> 1f - x; 2 -> y; else -> 1f - y } + slope * (along - center) * 0.3f).coerceAtLeast(0f)
        val off = (along - center) / spread
        val v = strength * (exp(-away / reach - off * off) - 0.02f)
        if (v > 0f) for (c in 0..2) out[c * w * h + j * w + i] += v * LEAK[c]
    }
}
