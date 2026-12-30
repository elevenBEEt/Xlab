package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

/** The pixels to work on, from the first to before the last. */
data class Area(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object { fun of(p: PackedImage) = Area(0, 0, p.width, p.height) }
}

/** Sizes in pixels are meant for a photo this long. Smaller copies use smaller ones, so they show the same. */
const val FULL_LONG = 4000f

/** How many rows are worked on at once. */
private const val STRIP = 64

/** The numbers both twins work with. Their order is that of [NativeImage.detail]. */
data class DetailParams(
    val noise: Float = 0f, val noiseDetail: Float = 0.5f, val noiseContrast: Float = 0f, val colorNoise: Float = 0f, val colorDetail: Float = 0.5f, val colorSmooth: Float = 0.5f,
    val sharpen: Float = 0f, val radius: Float = 1f, val fine: Float = 0.25f, val masking: Float = 0f,
    val texture: Float = 0f, val clarity: Float = 0f, val haze: Float = 0f,
    /** The edges that are sharpened in white on black, instead of the picture. */
    val showMasking: Boolean = false,
) {
    val nothing get() = noise == 0f && colorNoise == 0f && sharpen == 0f && texture == 0f && clarity == 0f && haze == 0f && !showMasking

    fun numbers(size: Float) = floatArrayOf(noise, noiseDetail, colorNoise, colorSmooth, sharpen, radius * size, fine, masking, texture, size, clarity, haze, if (showMasking) 1f else 0f, noiseContrast, colorDetail)
}

/** A field of numbers with [margin] more on each side than is needed. */
private class Field(val w: Int, val h: Int) {
    val v = FloatArray(w * h)
}

private fun smoothed(from: Field, to: Field, tmp: Field, step: Int) {
    val w = from.w
    val h = from.h
    for (y in 0 until h) for (x in 0 until w) {
        val r = y * w
        tmp.v[r + x] = 0.375f * from.v[r + x] + 0.25f * (from.v[r + maxOf(x - step, 0)] + from.v[r + minOf(x + step, w - 1)]) +
            0.0625f * (from.v[r + maxOf(x - 2 * step, 0)] + from.v[r + minOf(x + 2 * step, w - 1)])
    }
    for (y in 0 until h) for (x in 0 until w) {
        fun at(j: Int) = tmp.v[j.coerceIn(0, h - 1) * w + x]
        to.v[y * w + x] = 0.375f * at(y) + 0.25f * (at(y - step) + at(y + step)) + 0.0625f * (at(y - 2 * step) + at(y + 2 * step))
    }
}

private fun bell(size: Float): FloatArray {
    val reach = ceil(2.5f * size).toInt()
    val k = FloatArray(reach + 1) { exp(-0.5f * it * it / (size * size)) }
    val sum = k[0] + 2 * k.drop(1).sum()
    return FloatArray(reach + 1) { k[it] / sum }
}

private fun blurred(from: Field, to: Field, tmp: Field, size: Float) {
    val k = bell(size)
    val w = from.w
    val h = from.h
    for (y in 0 until h) for (x in 0 until w) {
        var sum = k[0] * from.v[y * w + x]
        for (i in 1 until k.size) sum += k[i] * (from.v[y * w + maxOf(x - i, 0)] + from.v[y * w + minOf(x + i, w - 1)])
        tmp.v[y * w + x] = sum
    }
    for (y in 0 until h) for (x in 0 until w) {
        var sum = k[0] * tmp.v[y * w + x]
        for (i in 1 until k.size) sum += k[i] * (tmp.v[maxOf(y - i, 0) * w + x] + tmp.v[minOf(y + i, h - 1) * w + x])
        to.v[y * w + x] = sum
    }
}

/** Takes out what swings less than noise does, on [levels] sizes each twice the one before. What swings more stays. */
private fun calmed(c: Field, levels: Int, size: Float, limit: (octave: Float, level: Int) -> Float) {
    var from = c
    var to = Field(c.w, c.h)
    var spare = Field(c.w, c.h)
    val tmp = Field(c.w, c.h)
    val kept = FloatArray(c.v.size)
    // a smaller copy has the fine noise averaged out already
    val first = maxOf(0f, -log2(size))
    for (j in 0 until levels) {
        smoothed(from, to, tmp, 1 shl j)
        val t = limit(first + j, j)
        for (i in kept.indices) {
            val d = from.v[i] - to.v[i]
            val dd = d * d * d * d
            kept[i] += d * (dd / (dd + t * t * t * t + 1e-20f))
        }
        val old = from
        from = to
        to = if (old === c) spare else old
        if (old === c) spare = old
    }
    for (i in kept.indices) c.v[i] = from.v[i] + kept[i]
}

private fun soft(v: Float, most: Float) = v / (1f + abs(v) / most)

/**
 * Noise, sharpness, texture, clarity and haze of a picture, in this order. Only [area] of [out] is filled.
 *
 * @param around how bright it is around each place, for clarity
 * @param veil how much haze there is, for haze
 */
fun detailed(
    src: PackedImage, p: DetailParams, area: Area = Area.of(src), around: Surroundings? = null, veil: Surroundings? = null,
    out: PackedImage = PackedImage(src.width, src.height), native: Boolean = NativeImage.available,
): PackedImage {
    require(out !== src) { "The neighbours of a pixel are needed as they were" }
    val a = if (p.clarity != 0f) around ?: surroundingsOf(src) else null
    val v = if (p.haze != 0f) veil ?: veilOf(src) else null
    val n = p.numbers(maxOf(src.width, src.height) / FULL_LONG)
    if (native) {
        val m = a ?: v
        NativeImage.detail(src.data, src.width, src.height, area.left, area.top, area.right, area.bottom, n, a?.slope, a?.level, v?.slope, v?.level, m?.width ?: 1, m?.height ?: 1, m?.cell ?: 1, out.data)
        return out
    }
    val size = n[9]
    val radius = n[5]
    val fineSize = maxOf(0.3f, 1f * size)
    val coarseSize = maxOf(0.6f, 4f * size)
    var reach = 0
    if (p.sharpen > 0f || p.showMasking) reach = ceil(2.5f * maxOf(0.3f, radius)).toInt() + 1
    if (p.texture != 0f) reach = maxOf(reach, ceil(2.5f * coarseSize).toInt())
    if (p.noise > 0f) reach += 14
    if (p.colorNoise > 0f) reach = maxOf(reach, 30)
    parallelChunks(area.bottom - area.top, STRIP) { first, last ->
        val top = area.top + first
        val rows = last - first
        val w = area.right - area.left + 2 * reach
        val h = rows + 2 * reach
        val y = Field(w, h)
        val u = Field(w, h)
        val b = Field(w, h)
        for (j in 0 until h) for (i in 0 until w) {
            val c = src.data[(top - reach + j).coerceIn(0, src.height - 1) * src.width + (area.left - reach + i).coerceIn(0, src.width - 1)]
            val red = (c ushr 20) / 1023f
            val blue = (c and 1023) / 1023f
            val light = 0.25f * red + 0.5f * ((c shr 10 and 1023) / 1023f) + 0.25f * blue
            y.v[j * w + i] = light
            u.v[j * w + i] = red - light
            b.v[j * w + i] = blue - light
        }
        if (p.noise > 0f) calmed(y, 3, size) { octave, level -> 0.028f * p.noise * 0.6f.pow(octave) * (if (level == 0) 1.3f - 0.8f * p.noiseDetail else 1.05f - 0.5f * p.noiseContrast) }
        if (p.colorNoise > 0f) for (c in listOf(u, b)) calmed(c, 4, size) { octave, level -> 0.07f * p.colorNoise * (0.5f + 0.4f * p.colorSmooth).pow(octave) * (if (level == 0) 1.3f - 0.6f * p.colorDetail else 1f) }
        val tmp = Field(w, h)
        val near = Field(w, h)
        if (p.sharpen > 0f || p.showMasking) blurred(y, near, tmp, maxOf(0.3f, radius))
        val fine = Field(w, h)
        val coarse = Field(w, h)
        if (p.texture != 0f) {
            blurred(y, fine, tmp, fineSize)
            blurred(y, coarse, tmp, coarseSize)
        }
        val most = 0.03f + 0.12f * p.fine
        for (j in 0 until rows) for (i in 0 until area.right - area.left) {
            val k = (j + reach) * w + i + reach
            val at = (top + j) * src.width + area.left + i
            val c = src.data[at]
            val high = maxOf(c ushr 20, c shr 10 and 1023, c and 1023) / 1023f
            val light = y.v[k]
            var add = 0f
            if (p.sharpen > 0f || p.showMasking) {
                var edge = 1f
                if (p.masking > 0f) {
                    val dx = near.v[k + 1] - near.v[k - 1]
                    val dy = near.v[k + w] - near.v[k - w]
                    val t = (sqrt(dx * dx + dy * dy) / (0.05f * p.masking) - 0.5f).coerceIn(0f, 1f)
                    edge = t * t * (3f - 2f * t)
                }
                if (p.showMasking) {
                    out.data[at] = PackedImage.pack(edge, edge, edge)
                    continue
                }
                add += 1.6f * p.sharpen * edge * soft(light - near.v[k], most)
            }
            if (p.texture != 0f) add += (if (p.texture > 0f) 1.3f else 0.9f) * p.texture * soft(fine.v[k] - coarse.v[k], 0.15f)
            if (a != null) add += (if (p.clarity > 0f) 1.1f else 0.8f) * p.clarity * (high - a.at(area.left + i, top + j, high)) * 4f * light * (1f - light)
            var r = light + add + u.v[k]
            var g = light + add - 0.5f * (u.v[k] + b.v[k])
            var bl = light + add + b.v[k]
            if (v != null) {
                val haze = v.at(area.left + i, top + j, high)
                if (p.haze > 0f) {
                    val q = 0.45f * p.haze * haze
                    r = (r - q) / (1f - q)
                    g = (g - q) / (1f - q)
                    bl = (bl - q) / (1f - q)
                } else {
                    val q = -0.5f * p.haze * (0.6f + 0.4f * haze)
                    r += (0.88f - r) * q
                    g += (0.88f - g) * q
                    bl += (0.88f - bl) * q
                }
            }
            out.data[at] = PackedImage.pack(r, g, bl)
        }
    }
    return out
}

/** What the map says at a pixel as bright as [high], from 0 to 1. */
private fun Surroundings.at(x: Int, y: Int, high: Float): Float {
    val fx = ((x + 0.5f) / cell - 0.5f).coerceIn(0f, width - 1f)
    val fy = ((y + 0.5f) / cell - 0.5f).coerceIn(0f, height - 1f)
    val x0 = fx.toInt()
    val y0 = fy.toInt()
    val x1 = minOf(x0 + 1, width - 1)
    val y1 = minOf(y0 + 1, height - 1)
    fun between(m: FloatArray): Float {
        val top = m[y0 * width + x0] + (m[y0 * width + x1] - m[y0 * width + x0]) * (fx - x0)
        val low = m[y1 * width + x0] + (m[y1 * width + x1] - m[y1 * width + x0]) * (fx - x0)
        return top + (low - top) * (fy - y0)
    }
    return (between(slope) * high + between(level)).coerceIn(0f, 1f)
}
