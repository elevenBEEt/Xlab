package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import kotlin.math.roundToInt

/** Points of the map along the long side of a picture. The same for each size, so the preview promises what is saved. */
private const val POINTS = 200

/** How far around a point it looks, in points of the map: 3 percent of the long side. */
private const val AROUND = 6

/** Steps of brightness below about a tenth are texture and stay. Larger ones are edges, and light may change there at once. */
private const val TEXTURE = 0.01f

private const val STEPS = 256

/**
 * How bright it is around each place of a picture, without mixing the two sides of an edge (a guided filter). The brightness around a
 * pixel as bright as v is [slope] * v + [level], both between the points of the map, each for a square of [cell] pixels.
 */
class Surroundings(val cell: Int, val width: Int, val height: Int, val slope: FloatArray, val level: FloatArray)

/** The average of each point and those around it. */
private fun smooth(from: FloatArray, w: Int, h: Int): FloatArray {
    val across = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        var sum = 0f
        for (k in -AROUND..AROUND) sum += from[y * w + (x + k).coerceIn(0, w - 1)]
        across[y * w + x] = sum / (2 * AROUND + 1)
    }
    return FloatArray(w * h) { i ->
        var sum = 0f
        for (k in -AROUND..AROUND) sum += across[(i / w + k).coerceIn(0, h - 1) * w + i % w]
        sum / (2 * AROUND + 1)
    }
}

/** One number for each square of the map, from about sixteen of its pixels. */
private fun cells(src: PackedImage, cell: Int, w: Int, h: Int, start: Int, take: (sum: Int, pixel: Int) -> Int, end: (sum: Int, n: Int) -> Float): FloatArray {
    val out = FloatArray(w * h)
    val step = maxOf(1, cell / 4)
    parallelChunks(h, 8) { from, until ->
        for (j in from until until) for (i in 0 until w) {
            var sum = start
            var n = 0
            for (y in j * cell until minOf((j + 1) * cell, src.height) step step) for (x in i * cell until minOf((i + 1) * cell, src.width) step step) {
                sum = take(sum, src[y * src.width + x])
                n++
            }
            out[j * w + i] = end(sum, n)
        }
    }
    return out
}

private fun brightest(v: Int) = maxOf(v ushr 20, v shr 10 and 1023, v and 1023)
private fun darkest(v: Int) = minOf(v ushr 20, v shr 10 and 1023, v and 1023)

/** Follows [target] smoothly, but changes where [light] has an edge. */
private fun guided(light: FloatArray, target: FloatArray, cell: Int, w: Int, h: Int): Surroundings {
    val mean = smooth(light, w, h)
    val square = smooth(FloatArray(w * h) { light[it] * light[it] }, w, h)
    val aim = if (target === light) mean else smooth(target, w, h)
    val both = if (target === light) square else smooth(FloatArray(w * h) { light[it] * target[it] }, w, h)
    val slope = FloatArray(w * h) { i -> (both[i] - mean[i] * aim[i]) / (maxOf(0f, square[i] - mean[i] * mean[i]) + TEXTURE) }
    val level = FloatArray(w * h) { aim[it] - slope[it] * mean[it] }
    return Surroundings(cell, w, h, smooth(slope, w, h), smooth(level, w, h))
}

private inline fun <T> mapOf(src: PackedImage, make: (cell: Int, w: Int, h: Int) -> T): T {
    val cell = maxOf(1, (maxOf(src.width, src.height) / POINTS.toFloat()).roundToInt())
    return make(cell, (src.width + cell - 1) / cell, (src.height + cell - 1) / cell)
}

private fun lightOf(src: PackedImage, cell: Int, w: Int, h: Int) = cells(src, cell, w, h, 0, { sum, v -> sum + brightest(v) }) { sum, n -> sum / (1023f * n) }

fun surroundingsOf(src: PackedImage): Surroundings = mapOf(src) { cell, w, h -> lightOf(src, cell, w, h).let { guided(it, it, cell, w, h) } }

/** How much haze lies over each place: clear air leaves something dark or colorful nearly everywhere, haze does not. */
fun veilOf(src: PackedImage): Surroundings = mapOf(src) { cell, w, h ->
    val dark = cells(src, cell, w, h, 1023, { least, v -> minOf(least, darkest(v)) }) { least, _ -> least / 1023f }
    val least = FloatArray(w * h) { i ->
        var v = 1f
        for (dy in -2..2) for (dx in -2..2) v = minOf(v, dark[(i / w + dy).coerceIn(0, h - 1) * w + (i % w + dx).coerceIn(0, w - 1)])
        v
    }
    guided(lightOf(src, cell, w, h), least, cell, w, h)
}

/**
 * How much more light a place gets, for each brightness around it. A light of v becomes k * v / (1 + v * (k - 1)), so black and white
 * stay, nothing is cut off, and an even wall gets exactly what the slider says.
 */
internal fun gains(a: Adjust): FloatArray {
    val bright = exposed(a.exposure)
    return FloatArray(STEPS + 2) {
        val x = bright(minOf(it, STEPS) / STEPS.toFloat()).coerceIn(0.002f, 0.998f)
        val rest = 1f - x
        val to = x +
            a.shadows * (if (a.shadows > 0f) 1.4f else 0.9f) * x * rest * rest * rest +
            a.highlights * (if (a.highlights < 0f) 1.4f else 0.9f) * rest * x * x * x
        to * rest / (x * (1f - to))
    }
}

/**
 * Highlights and Shadows of [a]. They give a whole place more light or less by how bright it is around there, so what lies in it keeps
 * its contrast. It is done before the table of colors, and gives [src] itself when there is nothing to do.
 *
 * @param into the picture to fill, which may be [src]
 */
fun locallyLit(
    src: PackedImage, a: Adjust, around: Surroundings? = null, into: PackedImage? = null, native: Boolean = NativeImage.available,
): PackedImage {
    if (a.highlights == 0f && a.shadows == 0f) return src
    val s = around ?: surroundingsOf(src)
    val k = gains(a)
    val out = into ?: PackedImage(src.width, src.height)
    if (native) {
        NativeImage.localLight(src.data, src.width, src.height, s.slope, s.level, s.width, s.height, s.cell, k, out.data)
        return out
    }
    parallelChunks(src.height, 32) { from, until ->
        for (y in from until until) {
            val fy = ((y + 0.5f) / s.cell - 0.5f).coerceIn(0f, s.height - 1f)
            val y0 = fy.toInt()
            val y1 = minOf(y0 + 1, s.height - 1)
            for (x in 0 until src.width) {
                val fx = ((x + 0.5f) / s.cell - 0.5f).coerceIn(0f, s.width - 1f)
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, s.width - 1)
                fun between(m: FloatArray): Float {
                    val top = m[y0 * s.width + x0] + (m[y0 * s.width + x1] - m[y0 * s.width + x0]) * (fx - x0)
                    val low = m[y1 * s.width + x0] + (m[y1 * s.width + x1] - m[y1 * s.width + x0]) * (fx - x0)
                    return top + (low - top) * (fy - y0)
                }
                val v = src.data[y * src.width + x]
                val r = (v ushr 20) / 1023f
                val g = (v shr 10 and 1023) / 1023f
                val b = (v and 1023) / 1023f
                val high = maxOf(r, g, b)
                val low = minOf(r, g, b)
                val at = (between(s.slope) * high + between(s.level)).coerceIn(0f, 1f) * STEPS
                val i = at.toInt()
                val more = k[i] + (k[i + 1] - k[i]) * (at - i) - 1f
                fun lit(c: Float) = c * (1f + more) / (1f + c * more)
                // half way between bending each color and giving all three the same share, as in EditColor
                val share = (1f + more) / (1f + high * more)
                val bend = if (high - low < 1e-5f) share else (lit(high) - lit(low)) / (high - low)
                val times = (bend + share) / 2f
                val plus = (lit(low) - bend * low) / 2f
                out.data[y * src.width + x] = PackedImage.pack(r * times + plus, g * times + plus, b * times + plus)
            }
        }
    }
    return out
}

/** Remembers how one [picture] was lit last, as most sliders leave that alone. Not for two threads at once. */
class LitCopy(val picture: PackedImage) {
    private val around by lazy { surroundingsOf(picture) }
    private var asked: List<Float>? = null
    private var made: PackedImage? = null

    /** What this gives is only good until it is asked for the next. */
    fun of(a: Adjust): PackedImage {
        if (a.highlights == 0f && a.shadows == 0f) return picture
        val now = listOf(a.highlights, a.shadows, a.exposure)
        made?.let { if (now == asked) return it }
        asked = null
        return locallyLit(picture, a, around, made ?: PackedImage(picture.width, picture.height)).also {
            made = it
            asked = now
        }
    }
}
