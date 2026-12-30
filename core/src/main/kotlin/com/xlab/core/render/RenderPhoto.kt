package com.xlab.core.render

import com.xlab.core.NativeImage
import com.xlab.core.NativeImage.directBytes
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import java.nio.ByteBuffer
import kotlin.math.floor
import kotlin.math.sqrt

/** The part of the picture that is saved. */
data class Frame(val x: Int, val y: Int, val width: Int, val height: Int)

fun aspectRatio(aspect: String): Float = aspect.split(":").let { it[0].toFloat() / it[1].toFloat() }

fun frameFor(width: Int, height: Int, aspect: String): Frame {
    val long = maxOf(width, height)
    val short = minOf(width, height)
    val (a, b) = aspect.split(":").map { it.toInt() }
    var l = long
    var s = short
    if (long.toLong() * b > short.toLong() * a) l = (short.toLong() * a / b).toInt() else s = (long.toLong() * b / a).toInt()
    l = l and 1.inv()
    s = s and 1.inv()
    return if (width >= height) Frame((width - l) / 2, (height - s) / 2, l, s) else Frame((width - s) / 2, (height - l) / 2, s, l)
}

/** Position on an upright picture (0..1) to position on the sensor (0..1). */
fun viewToSensor(x: Float, y: Float, sensorOrientation: Int): Pair<Float, Float> = when (sensorOrientation) {
    90 -> y to 1f - x
    180 -> 1f - x to 1f - y
    270 -> 1f - y to x
    else -> x to y
}

/** Position on the sensor (0..1) to position on an upright picture (0..1). Inverse of [viewToSensor]. */
fun sensorToView(x: Float, y: Float, sensorOrientation: Int): Pair<Float, Float> = when (sensorOrientation) {
    90 -> 1f - y to x
    180 -> 1f - x to 1f - y
    270 -> y to 1f - x
    else -> x to y
}

private fun hash(x: Int, y: Int, seed: Int): Float {
    var h = x * 374761393 + y * 668265263 + seed * 1274126177
    h = (h xor (h ushr 13)) * 1274126177
    return ((h xor (h ushr 16)) and 0xffff) / 65535f - 0.5f
}

/** Soft random specks about [cell] pixels wide. */
private fun grainAt(x: Int, y: Int, cell: Float, seed: Int): Float {
    // turned, so the specks never line up with the rows and columns of the picture
    val fx = (0.8f * x + 0.6f * y) / cell
    val fy = (0.8f * y - 0.6f * x) / cell
    val x0 = floor(fx).toInt()
    val y0 = floor(fy).toInt()
    var ax = fx - x0
    var ay = fy - y0
    ax *= ax * (3f - 2f * ax)
    ay *= ay * (3f - 2f * ay)
    val top = hash(x0, y0, seed) * (1 - ax) + hash(x0 + 1, y0, seed) * ax
    val bottom = hash(x0, y0 + 1, seed) * (1 - ax) + hash(x0 + 1, y0 + 1, seed) * ax
    return top * (1 - ay) + bottom * ay
}

private const val ROWS = 32

/** How far full grain moves a middle grey, from darkest to brightest speck. */
const val GRAIN = 0.42f

/** Speck size in pixels: big enough to survive a photo being shown at the size of a phone screen. */
fun grainCell(size: Float, longSide: Int) = maxOf(1.01f, size * longSide / 1300f)

/** The look applied and written as a JPEG file at once, much faster than one after the other. Only with [NativeImage]. */
fun encodePhoto(src: PackedImage, lut: CubeLut, look: Look, frame: Frame, sharpen: Float, seed: Int, quality: Int, light: LightMap? = null, border: Border = Border.NONE): ByteArray {
    val amount = 1.2f * (sharpen + look.sharpen)
    val cell = grainCell(look.grainSize, maxOf(frame.width, frame.height))
    val lightData = light?.data
    val lightW = light?.width ?: 0
    val lightH = light?.height ?: 0
    val lightCell = light?.cell ?: 1
    val pixels = src.direct
    return if (pixels != null) NativeImage.encodeDirect(
        pixels, src.width, src.height, lut.data, lut.size, frame.x, frame.y, frame.width, frame.height,
        amount, cell, look.vignette, look.grain, look.grainRough, seed, lightData, lightW, lightH, lightCell, border.width, border.level, quality,
    ) else NativeImage.encode(
        src.data, src.width, src.height, lut.data, lut.size, frame.x, frame.y, frame.width, frame.height,
        amount, cell, look.vignette, look.grain, look.grainRough, seed, lightData, lightW, lightH, lightCell, border.width, border.level, quality,
    )
}

/** A small copy of the middle square, for the last-photo button. */
fun smallSquare(src: PackedImage, side: Int): PackedImage {
    val short = minOf(src.width, src.height)
    val out = minOf(side, short)
    val left = (src.width - short) / 2
    val top = (src.height - short) / 2
    return PackedImage(out, out, IntArray(out * out) { i ->
        val x = left + (i % out * short.toLong() / out).toInt()
        val y = top + (i / out * short.toLong() / out).toInt()
        // four pixels spread over the spot, enough at this size
        val step = short / out / 2
        var r = 0
        var g = 0
        var b = 0
        for (k in 0..3) {
            val v = src[(y + k / 2 * step) * src.width + x + k % 2 * step]
            r += v shr 20 and 1023
            g += v shr 10 and 1023
            b += v and 1023
        }
        r / 4 shl 20 or (g / 4 shl 10) or b / 4
    })
}

/** Applies the look to the picture, or to [rows] of it. [sink] gets finished bands of ARGB rows, from several threads, with their place in the frame. */
fun renderPhoto(
    src: PackedImage,
    lut: CubeLut,
    look: Look,
    frame: Frame,
    sharpen: Float,
    seed: Int,
    native: Boolean = NativeImage.available,
    light: LightMap? = null,
    rows: IntRange = 0 until frame.height,
    sink: (y: Int, rows: Int, pixels: IntArray) -> Unit,
) {
    val amount = 1.2f * (sharpen + look.sharpen)
    val cell = grainCell(look.grainSize, maxOf(frame.width, frame.height))
    val halfW = frame.width / 2f
    val halfH = frame.height / 2f
    fun level(v: Int, shift: Int) = v shr shift and 1023
    fun light(v: Int) = 0.2126f * level(v, 20) + 0.7152f * level(v, 10) + 0.0722f * level(v, 0)

    parallelChunks(rows.last + 1 - rows.first, ROWS) { start, end ->
        val from = rows.first + start
        val until = rows.first + end
        val pixels = IntArray(frame.width * (until - from))
        if (native) {
            val pixelsIn = src.direct
            if (pixelsIn != null) NativeImage.renderRowsDirect(
                pixelsIn, src.width, src.height, lut.data, lut.size, frame.x, frame.y, frame.width, frame.height,
                amount, cell, look.vignette, look.grain, look.grainRough, seed, light?.data, light?.width ?: 0, light?.height ?: 0, light?.cell ?: 1, from, until, pixels,
            ) else NativeImage.renderRows(
                src.data, src.width, src.height, lut.data, lut.size, frame.x, frame.y, frame.width, frame.height,
                amount, cell, look.vignette, look.grain, look.grainRough, seed, light?.data, light?.width ?: 0, light?.height ?: 0, light?.cell ?: 1, from, until, pixels,
            )
            sink(from, until - from, pixels)
            return@parallelChunks
        }
        val c = FloatArray(3)
        for (row in from until until) {
            val sy = row + frame.y
            val up = maxOf(sy - 1, 0) * src.width
            val mid = sy * src.width
            val down = minOf(sy + 1, src.height - 1) * src.width
            for (col in 0 until frame.width) {
                val sx = col + frame.x
                val v = src.data[mid + sx]
                c[0] = level(v, 20) / 1023f
                c[1] = level(v, 10) / 1023f
                c[2] = level(v, 0) / 1023f
                if (amount > 0f) {
                    val l = maxOf(sx - 1, 0)
                    val r = minOf(sx + 1, src.width - 1)
                    val around = (light(src.data[up + sx]) + light(src.data[down + sx]) + light(src.data[mid + l]) + light(src.data[mid + r])) * 2f +
                        light(src.data[up + l]) + light(src.data[up + r]) + light(src.data[down + l]) + light(src.data[down + r])
                    // limited, so strong edges do not grow bright outlines
                    val detail = ((light(v) - around / 12f) / 1023f * amount).coerceIn(-0.06f, 0.06f)
                    for (k in 0..2) c[k] += detail
                }
                if (light != null) for (k in 0..2) {
                    // squares are close enough to linear light
                    val more = light.at(k, col, row)
                    if (more > 0f) c[k] = maxOf(c[k], 0f).let { sqrt(it * it + more) }
                }
                lut.sample(c[0], c[1], c[2], c)
                if (look.vignette > 0f) {
                    val dx = (col + 0.5f - halfW) / halfW
                    val dy = (row + 0.5f - halfH) / halfH
                    val d = (dx * dx + dy * dy) / 2f
                    val k = 1f - 0.55f * look.vignette * d * d
                    for (i in 0..2) c[i] *= k
                }
                // a hair of noise hides steps in smooth skies
                var add = hash(sx, sy, seed) / 255f
                if (look.grain > 0f) {
                    val l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
                    val rough = look.grainRough
                    val speck = grainAt(col, row, cell, seed + 1).let { if (rough == 0f) it else it * (1f - 0.5f * rough) + 0.9f * rough * grainAt(col, row, 2.7f * cell, seed + 7) }
                    add += speck * GRAIN * look.grain * sqrt(maxOf(0f, 4f * l * (1f - l)))
                }
                var argb = 255
                for (i in 0..2) argb = (argb shl 8) or ((c[i] + add) * 255f + 0.5f).toInt().coerceIn(0, 255)
                pixels[(row - from) * frame.width + col] = argb
            }
        }
        sink(from, until - from, pixels)
    }
}

/** Android's camera YUV (full range, BT.601) to display colors, with smooth color upsampling. */
fun yuvToPacked(
    width: Int, height: Int,
    y: ByteBuffer, yRowStride: Int,
    u: ByteBuffer, v: ByteBuffer, uvRowStride: Int, uvPixelStride: Int,
    native: Boolean = NativeImage.available,
): PackedImage {
    val cw = width / 2
    val ch = height / 2
    if (native && y.isDirect && u.isDirect && v.isDirect) {
        val out = directBytes(width * height * 4)
        parallelChunks(height, ROWS) { from, until -> NativeImage.yuvRowsDirect(y, yRowStride, u, v, uvRowStride, uvPixelStride, width, height, from, until, out) }
        return PackedImage(width, height, null, out)
    }
    val out = PackedImage(width, height)
    parallelChunks(height, ROWS) { from, until ->
        val luma = y.duplicate()
        val line = ByteArray(width)
        val us = FloatArray(cw)
        val vs = FloatArray(cw)
        for (row in from until until) {
            luma.position(row * yRowStride)
            luma.get(line, 0, width)
            val fy = ((row - 0.5f) / 2f).coerceIn(0f, ch - 1f)
            val c0 = fy.toInt()
            val c1 = minOf(c0 + 1, ch - 1)
            val ay = fy - c0
            for (i in 0 until cw) {
                val a = c0 * uvRowStride + i * uvPixelStride
                val b = c1 * uvRowStride + i * uvPixelStride
                us[i] = (u.get(a).toInt() and 255) * (1 - ay) + (u.get(b).toInt() and 255) * ay - 128f
                vs[i] = (v.get(a).toInt() and 255) * (1 - ay) + (v.get(b).toInt() and 255) * ay - 128f
            }
            for (x in 0 until width) {
                val fx = ((x - 0.5f) / 2f).coerceIn(0f, cw - 1f)
                val x0 = fx.toInt()
                val x1 = minOf(x0 + 1, cw - 1)
                val ax = fx - x0
                val cb = us[x0] + (us[x1] - us[x0]) * ax
                val cr = vs[x0] + (vs[x1] - vs[x0]) * ax
                val l = (line[x].toInt() and 255).toFloat()
                out.data[row * width + x] = PackedImage.pack(
                    (l + 1.402f * cr) / 255f,
                    (l - 0.344136f * cb - 0.714136f * cr) / 255f,
                    (l + 1.772f * cb) / 255f,
                )
            }
        }
    }
    return out
}

fun argbToPacked(width: Int, height: Int, argb: IntArray): PackedImage {
    val out = PackedImage(width, height)
    parallelChunks(height, ROWS) { from, until ->
        for (i in from * width until until * width) {
            val v = argb[i]
            out.data[i] = PackedImage.pack((v shr 16 and 255) / 255f, (v shr 8 and 255) / 255f, (v and 255) / 255f)
        }
    }
    return out
}
