package com.xlab.core.night

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.BayerImage
import com.xlab.core.raw.DirectRaw
import com.xlab.core.raw.MergedRaw
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

private fun load(frame: RawSource, into: ShortArray, m: RawMeta) {
    parallelChunks(frame.height, 32) { from, until -> for (y in from until until) frame.row(y, into, y * frame.width) }
    removeStuckPixels(into, frame.width, frame.height, m)
}

/** Replaces single pixels far brighter than everything around them. No lens can draw a light that small. */
private fun removeStuckPixels(raw: ShortArray, w: Int, h: Int, m: RawMeta) {
    val range = m.white - m.black.average().toFloat()
    val found = ArrayList<Pair<Int, Short>>()
    for (y in 2 until h - 2) for (x in 2 until w - 2) {
        fun at(i: Int, j: Int) = (raw[j * w + i].toInt() and 0xffff) - m.black[(j and 1) * 2 + (i and 1)]
        val v = at(x, y)
        val sides = maxOf(at(x - 2, y), at(x + 2, y), 0f)
        if (v <= 2f * sides + 6f * sqrt(m.noiseO) * range) continue
        var top = sides
        for (j in -1..1) for (i in -1..1) if (i != 0 || j != 0) top = maxOf(top, at(x + i, y + j), at(x + 2 * i, y + 2 * j))
        if (v <= 2f * top + 6f * sqrt(m.noiseS * range * top + m.noiseO * range * range)) continue
        val i = y * w + x
        found += i to (((raw[i - 2].toInt() and 0xffff) + (raw[i + 2].toInt() and 0xffff) + (raw[i - 2 * w].toInt() and 0xffff) + (raw[i + 2 * w].toInt() and 0xffff) + 2) / 4).toShort()
    }
    for ((i, v) in found) raw[i] = v
}

/** One brightness value per 2x2 block. */
private fun gray(raw: ShortArray, width: Int, height: Int, m: RawMeta): GrayImage {
    val w = width / 2
    val h = height / 2
    val out = FloatArray(w * h)
    val black = m.black.average().toFloat()
    val scale = 1f / (m.white - black) / 4f
    parallelChunks(h, 32) { from, until ->
        for (y in from until until) for (x in 0 until w) {
            val i = 2 * y * width + 2 * x
            val sum = (raw[i].toInt() and 0xffff) + (raw[i + 1].toInt() and 0xffff) +
                (raw[i + width].toInt() and 0xffff) + (raw[i + width + 1].toInt() and 0xffff)
            out[y * w + x] = (sum - 4f * black) * scale
        }
    }
    return GrayImage(w, h, out)
}

private fun blur3(g: GrayImage): FloatArray {
    val out = FloatArray(g.data.size)
    val w = g.width
    parallelChunks(g.height, 32) { from, until ->
        for (y in from until until) {
            val a = maxOf(y - 1, 0) * w
            val b = y * w
            val c = minOf(y + 1, g.height - 1) * w
            for (x in 0 until w) {
                val l = maxOf(x - 1, 0)
                val r = minOf(x + 1, w - 1)
                out[b + x] = (g.data[a + l] + g.data[a + x] + g.data[a + r] + g.data[b + l] + g.data[b + x] + g.data[b + r] +
                    g.data[c + l] + g.data[c + x] + g.data[c + r]) / 9f
            }
        }
    }
    return out
}

/** How much neighboring 2x2 blocks differ. Reads only every eighth row of blocks, because camera memory is slow. */
private fun sharpness(frame: RawSource): Long {
    val a = ShortArray(frame.width)
    val b = ShortArray(frame.width)
    var sum = 0L
    for (y in 4 until frame.height / 2 step 8) {
        frame.row(2 * y, a, 0)
        frame.row(2 * y + 1, b, 0)
        fun block(x: Int) = (a[2 * x].toInt() and 0xffff) + (a[2 * x + 1].toInt() and 0xffff) + (b[2 * x].toInt() and 0xffff) + (b[2 * x + 1].toInt() and 0xffff)
        for (x in 1 until frame.width / 2) sum += abs(block(x) - block(x - 1))
    }
    return sum
}

/**
 * What a frame recorded compared with the darkest one of its burst: [ratio] times the light, and the noise of its own numbers.
 * A bright frame makes the picture, because it is the cleanest. The darkest one fills in what the bright ones blew out.
 */
data class FrameLight(val ratio: Float, val noiseS: Float, val noiseO: Float)

/** Light by which the worth of frames is compared: deep shade, as seen by the darkest frame. */
private const val SHADE = 0.002f

/** Edges may differ this much of their own steepness before a frame counts as out of place. */
private const val SLACK = 0.1f

/** Inverse of the noise. Only the proportion between frames matters. */
private fun worth(l: FrameLight) = 1e-6f / (l.noiseS * SHADE / l.ratio + l.noiseO / (l.ratio * l.ratio))

/** Fades a brighter frame out before it is blown out. [value] is the brightest of four pixels, of the sensor's range. */
private fun open(value: Float) = ((0.95f - value) * 10f).coerceIn(0f, 1f)


/** For comparing positions, every frame is shown as bright as the brightest one. */
private fun matched(g: GrayImage, times: Float) = if (times == 1f) g else GrayImage(g.width, g.height, FloatArray(g.data.size) { minOf(g.data[it] * times, 1f) })

/** Lowest value within two blocks, then the average within two: a frame takes over for a whole area, not for single pixels. */
private fun spread(a: FloatArray, w: Int, h: Int): FloatArray {
    fun pass(from: FloatArray, dx: Int, dy: Int, join: (List<Float>) -> Float) = FloatArray(a.size) { i ->
        join((-2..2).map { from[(i / w + it * dy).coerceIn(0, h - 1) * w + (i % w + it * dx).coerceIn(0, w - 1)] })
    }
    val low = pass(pass(a, 1, 0) { it.min() }, 0, 1) { it.min() }
    return pass(pass(low, 1, 0) { it.sum() / 5f }, 0, 1) { it.sum() / 5f }
}

/** The brightness of [alt] over that of [ref], measured where both can see. The camera does not always do exactly what it reports. */
private fun measuredRatio(ref: GrayImage, alt: GrayImage, motion: MotionField, claimed: Float): Float {
    var a = 0.0
    var r = 0.0
    for (y in 2 until ref.height - 2 step 4) for (x in 2 until ref.width - 2 step 4) {
        val t = minOf(y / motion.tile, motion.rows - 1) * motion.columns + minOf(x / motion.tile, motion.columns - 1)
        val ax = x + motion.x[t]
        val ay = y + motion.y[t]
        if (ax < 0 || ay < 0 || ax >= ref.width || ay >= ref.height) continue
        val v = alt.data[ay * ref.width + ax]
        val u = ref.data[y * ref.width + x]
        // two greens alone make half of a block, so above that one of them may be cut off
        if (minOf(v, u) < 0.02f || maxOf(v, u) > 0.48f) continue
        a += v
        r += u
    }
    val measured = if (r > 1.0) (a / r).toFloat() else claimed
    return if (measured / claimed in 0.8f..1.25f) measured else claimed
}

/**
 * Averages a burst onto its sharpest early frame, leaving out whatever moved or does not line up to the pixel.
 * With [light] the frames may differ in brightness. The result then is as bright as the darkest one.
 */
fun mergeBurst(
    frames: List<RawSource>,
    meta: RawMeta,
    reference: Int? = null,
    native: Boolean = NativeImage.available,
    light: List<FrameLight>? = null,
): MergedRaw {
    require(light == null || light.size == frames.size) { "Every frame needs its light" }
    require(frames.isNotEmpty()) { "The burst is empty" }
    val width = frames[0].width and 1.inv()
    val height = frames[0].height and 1.inv()
    require(frames.all { it.width == frames[0].width && it.height == frames[0].height }) { "Frames differ in size" }
    require(width == frames[0].width) { "Odd RAW width is not supported" }
    val direct = frames.filterIsInstance<DirectRaw>()
    if (native && direct.size == frames.size && direct.all { it.stride == direct[0].stride && it.buffer.isDirect }) {
        val sum = FloatArray(width * height)
        val weight = FloatArray((width / 2) * (height / 2))
        NativeImage.merge(
            Array(direct.size) { direct[it].buffer }, direct[0].stride, width, height, meta.black, meta.white, meta.noiseS, meta.noiseO, reference ?: -1, sum, weight,
            light?.let { l -> FloatArray(3 * l.size) { l[it / 3].run { if (it % 3 == 0) ratio else if (it % 3 == 1) noiseS else noiseO } } },
        )
        return MergedRaw(BayerImage(width, height, sum), weight.average().toFloat(), weight)
    }
    val raw = ShortArray(frames[0].width * frames[0].height)
    val brightest = light?.maxOf { it.ratio } ?: 1f
    val early = frames.indices.filter { light == null || light[it].ratio > 0.9f * brightest }.take(3)
    val refIndex = reference ?: early.maxBy { sharpness(frames[it]) }
    val ref = light?.get(refIndex) ?: FrameLight(1f, meta.noiseS, meta.noiseO)
    // all sums are in the light of the darkest frame
    val refS = ref.noiseS / ref.ratio
    val refO = ref.noiseO / (ref.ratio * ref.ratio)
    load(frames[refIndex], raw, meta.copy(noiseS = ref.noiseS, noiseO = ref.noiseO))
    val refGray = gray(raw, width, height, meta)
    val refBlur = blur3(refGray)
    val refPyramid = pyramid(matched(refGray, brightest / ref.ratio))
    val w = refGray.width
    val h = refGray.height
    val scale = FloatArray(4) { 1f / (meta.white - meta.black[it]) }

    val sum = FloatArray(width * height)
    parallelChunks(height, 32) { from, until ->
        for (y in from until until) for (x in 0 until width) {
            val p = (y and 1) * 2 + (x and 1)
            sum[y * width + x] = ((raw[y * width + x].toInt() and 0xffff) - meta.black[p]) * scale[p]
        }
    }
    // where the reference is blown out it counts for next to nothing, and only the darkest frame is asked
    val clear = if (light == null) FloatArray(w * h) { 1f } else spread(FloatArray(w * h) { q ->
        val i = 2 * (q / w) * width + 2 * (q % w)
        open((maxOf(raw[i].toInt() and 0xffff, raw[i + 1].toInt() and 0xffff, maxOf(raw[i + width].toInt() and 0xffff, raw[i + width + 1].toInt() and 0xffff)) - meta.black[0]) * scale[0])
    }, w, h)
    val refWorth = if (light == null) 1f else worth(ref)
    val weight = FloatArray(w * h) { maxOf(clear[it] * refWorth, 1e-6f) }
    for (y in 0 until height) for (x in 0 until width) sum[y * width + x] *= weight[(y / 2) * w + x / 2] / ref.ratio
    // the noise that adds up in each block, needed only when the frames are not alike
    val noise = light?.let { FloatArray(w * h) { weight[it] * weight[it] * (refS * maxOf(refBlur[it] / ref.ratio, 0f) + refO) } }

    // the darkest frame keeps its own numbers, or its blown out places would no longer read as full
    var anchor = 1f
    for ((index, frame) in frames.withIndex()) {
        if (index == refIndex) continue
        val own = light?.get(index)
        load(frame, raw, if (own == null) meta else meta.copy(noiseS = own.noiseS, noiseO = own.noiseO))
        val altGray = gray(raw, width, height, meta)
        val motion = align(refPyramid, pyramid(matched(altGray, brightest / (own?.ratio ?: brightest))))
        val ratio = if (own == null) 1f else ref.ratio * measuredRatio(refGray, altGray, motion, own.ratio / ref.ratio)
        val worth = if (own == null) 1f else worth(own)
        val darkest = own != null && own.ratio <= 1f
        if (darkest) anchor = ratio
        // the reported light is exact enough for judging noise, and the same for frames taken alike
        val altS = (own?.noiseS ?: meta.noiseS) / (own?.ratio ?: 1f)
        val altO = (own?.noiseO ?: meta.noiseO) / (own?.let { it.ratio * it.ratio } ?: 1f)
        val altBlur = blur3(altGray)
        val tile = motion.tile
        val fade = FloatArray(tile) { 0.5f - 0.5f * cos(Math.PI.toFloat() * (it + 0.5f) / tile) }
        parallelChunks(h, 32) { from, until ->
            val part = FloatArray(4)
            val tileAt = IntArray(4)
            for (y in from until until) {
                val ty = Math.floorDiv(y - tile / 2, tile)
                val fy = fade[y - tile / 2 - ty * tile]
                val ty0 = ty.coerceIn(0, motion.rows - 1)
                val ty1 = (ty + 1).coerceIn(0, motion.rows - 1)
                val up = maxOf(y - 1, 0) * w
                val down = minOf(y + 1, h - 1) * w
                for (x in 0 until w) {
                    val tx = Math.floorDiv(x - tile / 2, tile)
                    val fx = fade[x - tile / 2 - tx * tile]
                    val tx0 = tx.coerceIn(0, motion.columns - 1)
                    val tx1 = (tx + 1).coerceIn(0, motion.columns - 1)
                    tileAt[0] = ty0 * motion.columns + tx0
                    tileAt[1] = ty0 * motion.columns + tx1
                    tileAt[2] = ty1 * motion.columns + tx0
                    tileAt[3] = ty1 * motion.columns + tx1
                    part[0] = (1 - fx) * (1 - fy)
                    part[1] = fx * (1 - fy)
                    part[2] = (1 - fx) * fy
                    part[3] = fx * fy
                    val same = (1..3).all { motion.x[tileAt[it]] == motion.x[tileAt[0]] && motion.y[tileAt[it]] == motion.y[tileAt[0]] }
                    if (same) part[0] = 1f
                    val nearest = if (same) 0 else (if (fx > 0.5f) 1 else 0) + (if (fy > 0.5f) 2 else 0)

                    val q = y * w + x
                    val here = refBlur[q] / ref.ratio
                    val slope = abs(refBlur[y * w + minOf(x + 1, w - 1)] - refBlur[y * w + maxOf(x - 1, 0)]) +
                        abs(refBlur[down + x] - refBlur[up + x])
                    val steep = SLACK * slope / ref.ratio
                    val expected = (refS + altS) * maxOf(here, 0f) + refO + altO
                    val allowed = 6f * expected / 36f + steep * steep
                    val allowedAlone = 6f * expected / 4f
                    for (k in 0 until if (same) 1 else 4) {
                        var ax = x + motion.x[tileAt[k]]
                        var ay = y + motion.y[tileAt[k]]
                        val outside = ax < 0 || ay < 0 || ax >= w || ay >= h
                        if (outside && !darkest) continue
                        // beyond its border the darkest frame still knows better what a blown out place looks like
                        ax = ax.coerceIn(0, w - 1)
                        ay = ay.coerceIn(0, h - 1)
                        val d = altBlur[ay * w + ax] / ratio - here
                        // the average of 3x3 blocks shows what moved, one block alone shows fine texture that does not line up
                        val e = altGray.data[ay * w + ax] / ratio - refGray.data[q] / ref.ratio
                        val at = 2 * ay * width + 2 * ax
                        var trust = (1.5f - 0.5f * maxOf(d * d / allowed, e * e / allowedAlone)).coerceIn(0f, 1f)
                        if (outside) trust = 0f
                        if (own != null) {
                            val top = maxOf(maxOf(raw[at].toInt() and 0xffff, raw[at + 1].toInt() and 0xffff), maxOf(raw[at + width].toInt() and 0xffff, raw[at + width + 1].toInt() and 0xffff))
                            val opening = open((top - meta.black[0]) * scale[0])
                            // a brighter frame has nothing to say where it is blown out, nor where the reference is and cannot check it
                            if (!darkest) trust *= minOf(opening, clear[q])
                            // what is full in the darkest frame but not in the reference lies elsewhere. Where nothing can be checked and
                            // tiles disagree, the nearest one alone decides. Mixing full and not full gives a false color.
                            else if (k == nearest) trust += (1f - trust) * (1f - clear[q]) * (if (clear[q] > 0f) opening else 1f)
                        }
                        trust *= part[k] * worth
                        if (trust <= 0f) continue
                        weight[q] += trust
                        if (noise != null) noise[q] += trust * trust * (altS * maxOf(here, 0f) + altO)
                        val to = 2 * y * width + 2 * x
                        trust /= ratio
                        sum[to] += trust * ((raw[at].toInt() and 0xffff) - meta.black[0]) * scale[0]
                        sum[to + 1] += trust * ((raw[at + 1].toInt() and 0xffff) - meta.black[1]) * scale[1]
                        sum[to + width] += trust * ((raw[at + width].toInt() and 0xffff) - meta.black[2]) * scale[2]
                        sum[to + width + 1] += trust * ((raw[at + width + 1].toInt() and 0xffff) - meta.black[3]) * scale[3]
                    }
                }
            }
        }
    }
    parallelChunks(height, 32) { from, until ->
        for (y in from until until) for (x in 0 until width) sum[y * width + x] *= anchor / weight[(y / 2) * w + x / 2]
    }
    // from here on a weight means: as clean as this many of the darkest frame
    if (noise != null) for (q in weight.indices) weight[q] = weight[q] * weight[q] * (meta.noiseS * maxOf(refBlur[q] / ref.ratio, 0f) + meta.noiseO) / noise[q]
    return MergedRaw(BayerImage(width, height, sum), weight.average().toFloat(), weight)
}
