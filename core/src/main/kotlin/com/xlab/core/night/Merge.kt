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

private fun load(frame: RawSource, into: ShortArray) =
    parallelChunks(frame.height, 32) { from, until -> for (y in from until until) frame.row(y, into, y * frame.width) }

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

private fun sharpness(g: GrayImage): Double {
    var sum = 0.0
    for (y in 1 until g.height step 2) for (x in 1 until g.width) {
        sum += abs(g.data[y * g.width + x] - g.data[y * g.width + x - 1])
    }
    return sum
}

/** Averages a burst onto its sharpest early frame, leaving out whatever moved. */
fun mergeBurst(
    frames: List<RawSource>,
    meta: RawMeta,
    reference: Int? = null,
    native: Boolean = NativeImage.available,
): MergedRaw {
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
        )
        return MergedRaw(BayerImage(width, height, sum), weight.average().toFloat(), weight)
    }
    val raw = ShortArray(frames[0].width * frames[0].height)
    val refIndex = reference ?: (0 until minOf(3, frames.size)).maxBy {
        load(frames[it], raw)
        sharpness(gray(raw, width, height, meta))
    }
    load(frames[refIndex], raw)
    val refGray = gray(raw, width, height, meta)
    val refBlur = blur3(refGray)
    val refPyramid = pyramid(refGray)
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
    val weight = FloatArray(w * h) { 1f }

    for ((index, frame) in frames.withIndex()) {
        if (index == refIndex) continue
        load(frame, raw)
        val altGray = gray(raw, width, height, meta)
        val motion = align(refPyramid, pyramid(altGray))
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

                    val q = y * w + x
                    val here = refBlur[q]
                    val slope = abs(refBlur[y * w + minOf(x + 1, w - 1)] - refBlur[y * w + maxOf(x - 1, 0)]) +
                        abs(refBlur[down + x] - refBlur[up + x])
                    val expected = (meta.noiseS * maxOf(here, 0f) + meta.noiseO) / 18f
                    val allowed = 6f * expected + (0.1f * slope) * (0.1f * slope)
                    for (k in 0 until if (same) 1 else 4) {
                        val ax = x + motion.x[tileAt[k]]
                        val ay = y + motion.y[tileAt[k]]
                        if (ax < 0 || ay < 0 || ax >= w || ay >= h) continue
                        val d = altBlur[ay * w + ax] - here
                        val trust = (1.5f - 0.5f * d * d / allowed).coerceIn(0f, 1f) * part[k]
                        if (trust <= 0f) continue
                        weight[q] += trust
                        val to = 2 * y * width + 2 * x
                        val at = 2 * ay * width + 2 * ax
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
        for (y in from until until) for (x in 0 until width) sum[y * width + x] /= weight[(y / 2) * w + x / 2]
    }
    return MergedRaw(BayerImage(width, height, sum), weight.average().toFloat(), weight)
}
