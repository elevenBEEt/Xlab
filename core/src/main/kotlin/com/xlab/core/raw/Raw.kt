package com.xlab.core.raw

import java.nio.ByteBuffer

/** Which color each pixel of the sensor sees, listed left to right, top to bottom. */
enum class Cfa(private val order: IntArray) {
    RGGB(intArrayOf(0, 1, 1, 2)),
    GRBG(intArrayOf(1, 0, 2, 1)),
    GBRG(intArrayOf(1, 2, 0, 1)),
    BGGR(intArrayOf(2, 1, 1, 0));

    /** 0 red, 1 green, 2 blue. */
    fun channel(x: Int, y: Int): Int = order[(y and 1) * 2 + (x and 1)]

    /** 0 red, 1 green beside red, 2 green beside blue, 3 blue: the order Android uses. */
    fun plane(x: Int, y: Int): Int = when (channel(x, y)) {
        0 -> 0
        2 -> 3
        else -> if (channel(x xor 1, y) == 0) 1 else 2
    }
}

interface RawSource {
    val width: Int
    val height: Int
    fun row(y: Int, out: ShortArray, offset: Int)
}

/** A frame whose memory C++ can read directly. */
interface DirectRaw : RawSource {
    val buffer: ByteBuffer
    val stride: Int
}

class ArrayRaw(override val width: Int, override val height: Int, val data: ShortArray) : RawSource {
    override fun row(y: Int, out: ShortArray, offset: Int) {
        data.copyInto(out, offset, y * width, (y + 1) * width)
    }
}

/** Lens shading gains, four per point in Android's red, green, green, blue order. */
class ShadingMap(val columns: Int, val rows: Int, val gains: FloatArray) {
    fun gain(plane: Int, u: Float, v: Float): Float {
        val x = u.coerceIn(0f, 1f) * (columns - 1)
        val y = v.coerceIn(0f, 1f) * (rows - 1)
        val x0 = minOf(x.toInt(), maxOf(columns - 2, 0))
        val y0 = minOf(y.toInt(), maxOf(rows - 2, 0))
        val x1 = minOf(x0 + 1, columns - 1)
        val y1 = minOf(y0 + 1, rows - 1)
        fun at(i: Int, j: Int) = gains[(j * columns + i) * 4 + plane]
        val top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * (x - x0)
        val bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * (x - x0)
        return top + (bottom - top) * (y - y0)
    }
}

class RawMeta(
    val cfa: Cfa,
    /** By position in the 2x2 pattern. */
    val black: FloatArray,
    val white: Float,
    val wbGains: FloatArray,
    /** Row by row, from white-balanced camera color to linear sRGB. */
    val colorMatrix: FloatArray,
    val shading: ShadingMap?,
    /** Noise variance of a pixel with signal v is noiseS * v + noiseO. */
    val noiseS: Float,
    val noiseO: Float,
) {
    fun copy(shading: ShadingMap? = this.shading, noiseS: Float = this.noiseS, noiseO: Float = this.noiseO) =
        RawMeta(cfa, black, white, wbGains, colorMatrix, shading, noiseS, noiseO)
}

/** Sensor values scaled so black is 0 and full is 1. */
class BayerImage(val width: Int, val height: Int, val data: FloatArray)

/**
 * @param frames how many frames were averaged, for the noise estimate
 * @param weights the same per 2x2 block, when it varies because something moved
 */
class MergedRaw(val image: BayerImage, val frames: Float, val weights: FloatArray? = null)

/** Finished display colors, 10 bits per channel. */
class PackedImage(val width: Int, val height: Int, val data: IntArray = IntArray(width * height)) {
    fun rgb(x: Int, y: Int): FloatArray {
        val v = data[y * width + x]
        return floatArrayOf((v ushr 20) / 1023f, (v shr 10 and 1023) / 1023f, (v and 1023) / 1023f)
    }

    companion object {
        fun pack(r: Float, g: Float, b: Float): Int =
            (level(r) shl 20) or (level(g) shl 10) or level(b)

        private fun level(v: Float) = (v * 1023f + 0.5f).toInt().coerceIn(0, 1023)
    }
}

/**
 * The noise model [s] and [o] to use: variance = s * signal + o for one frame.
 * This phone reports no noise at all in the dark (o = 0) and up to sixty times too much in daylight, so night photos kept
 * their speckle and HDR photos lost their texture. The numbers here were measured on its own frames from ISO 50 to 6400.
 */
fun noiseFor(iso: Int, s: Float, o: Float): Pair<Float, Float> =
    if (o > 0f) s to o else 2.5e-7f * iso to 5e-7f + 5e-13f * iso * iso

private const val SMALL_BLACK = 1024f
private const val SMALL_WHITE = 65535f

/** A sixteenth of the pixels, still laid out like the sensor and in 16 bits: small enough to share, exact enough to develop again. */
fun smallCopy(merged: MergedRaw, m: RawMeta): Pair<ArrayRaw, RawMeta> {
    val from = merged.image
    val w = from.width / 8 * 2
    val h = from.height / 8 * 2
    val out = ShortArray(w * h)
    com.xlab.core.parallelChunks(h, 16) { start, until ->
        for (y in start until until) for (x in 0 until w) {
            // the 16 nearest sensor pixels of the same color
            val top = (y / 2) * 8 + (y and 1)
            val left = (x / 2) * 8 + (x and 1)
            var sum = 0f
            for (j in 0..3) for (i in 0..3) sum += from.data[(top + 2 * j) * from.width + left + 2 * i]
            out[y * w + x] = (SMALL_BLACK + sum / 16f * (SMALL_WHITE - SMALL_BLACK) + 0.5f).toInt().coerceIn(0, 65535).toShort()
        }
    }
    return ArrayRaw(w, h, out) to RawMeta(m.cfa, FloatArray(4) { SMALL_BLACK }, SMALL_WHITE, m.wbGains, m.colorMatrix, m.shading, m.noiseS, m.noiseO)
}
