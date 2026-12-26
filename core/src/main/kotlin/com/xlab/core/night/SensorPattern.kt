package com.xlab.core.night

import com.xlab.core.camera.Crop
import com.xlab.core.parallelChunks
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * What every pixel of this one sensor reads too high or too low, the same in each frame. Averaging frames takes out all other noise but
 * leaves this, so in the dark it is what remains. [data] is in steps of 1/16 of the sensor's numbers at [SensorPattern.ISO], one byte each.
 * [slope] says how it grows with ISO: 1 as fast as ISO itself, 0 not at all.
 */
class SensorPattern(val width: Int, val height: Int, val data: ByteBuffer, val slope: Float, private val from: Int = 0, val stride: Int = width) {
    /** How much of [data] a frame at [iso] holds, from 0 to 256. Where there is light its own noise is far larger, so there it is left alone. */
    fun amount(iso: Int): Int = if (iso < LEAST_ISO) 0 else (256f * (iso.toFloat() / ISO).pow(slope)).roundToInt().coerceIn(0, 512)

    /**
     * What to take out of frames at these [isos] when the one at [seenAt] holds [strength] of the pattern, see [strengthIn]. ISO only says how
     * the others compare with it. Null when there is nothing to do.
     */
    fun amounts(isos: List<Int>, seenAt: Int, strength: Float?): IntArray? {
        val expected = amount(seenAt)
        if (strength == null || strength < LEAST || expected == 0) return null
        return IntArray(isos.size) { (256 * strength * amount(isos[it]) / expected).roundToInt().coerceIn(0, 512) }
    }

    fun at(x: Int, y: Int) = data.get(from + y * stride + x).toInt()

    /** The memory from the first pixel on, for C++. */
    fun direct(): ByteBuffer = data.duplicate().apply { position(from) }.slice()

    fun part(crop: Crop): SensorPattern {
        require(crop.x + crop.width <= width && crop.y + crop.height <= height) { "The cut reaches outside the pattern" }
        return SensorPattern(crop.width, crop.height, data, slope, from + crop.y * stride + crop.x, stride)
    }

    fun toBytes(): ByteArray = ByteBuffer.allocate(HEADER + width * height).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(MARK).putInt(width).putInt(height).putFloat(slope)
        put(data.duplicate().apply { position(0); limit(width * height) })
    }.array()

    companion object {
        /** The ISO the pattern is measured at, and the one it is measured at again to see how it grows. */
        const val ISO = 6400
        const val SECOND_ISO = 1600

        /** Below this the light in a photo has far more noise than the pattern. */
        const val LEAST_ISO = 800

        /** With less than this in a photo nobody sees a difference. */
        private const val LEAST = 0.1f

        /** Steps per number of the sensor. */
        const val STEPS = 16
        private const val MARK = 0x31544150
        private const val HEADER = 16

        /** Null when this is no pattern, or cut short. */
        fun of(bytes: ByteArray): SensorPattern? {
            if (bytes.size < HEADER) return null
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            if (b.getInt() != MARK) return null
            val width = b.getInt()
            val height = b.getInt()
            val slope = b.getFloat()
            if (width <= 0 || height <= 0 || width.toLong() * height != (bytes.size - HEADER).toLong() || !slope.isFinite()) return null
            return SensorPattern(width, height, ByteBuffer.allocateDirect(width * height).apply { put(b); position(0) }, slope)
        }
    }
}

/** A frame number for spreading what is lost when a whole number is taken away for a broken one: over some frames it evens out. */
internal fun spread(x: Int, y: Int, frame: Int) = (x * 1597 + y * 2584 + frame * 2531) and 4095

/** One frame without the [pattern]. As in xlab.cpp. A pixel near its limit stays, or a blown out one would no longer read as full. */
internal fun SensorPattern.takeFrom(raw: ShortArray, w: Int, h: Int, amount: Int, frame: Int, white: Int) = parallelChunks(h, 32) { from, until ->
    for (y in from until until) for (x in 0 until w) {
        val v = raw[y * w + x].toInt() and 0xffff
        if (v < white - 16) raw[y * w + x] = maxOf(0, v - ((at(x, y) * amount + spread(x, y, frame)) shr 12)).toShort()
    }
}

/**
 * How much of the [pattern] this [frame] holds, 1 for all of it. It changes with ISO, and maybe with heat and shutter time, and taking out
 * more than there is would add noise. Every pixel is compared with the two beside it of the same color, in the frame and in the pattern.
 * Only even places count. The pixels between tell where those are, as judging by the pixel itself would leave out the very ones that
 * the pattern moves most. Null when there are too few of them to be [sure], in the same measure.
 */
fun strengthIn(frame: RawSource, pattern: SensorPattern, m: RawMeta, sure: Float = 0.05f): Float? {
    val range = m.white - m.black.average().toFloat()
    val w = minOf(frame.width, pattern.width)
    var both = 0.0
    var own = 0.0
    var noise = 0.0
    var count = 0L
    val lock = Any()
    // one row in eight, in turn from both kinds, is plenty, and camera memory is slow to read
    parallelChunks(minOf(frame.height, pattern.height) / 8, 16) { from, until ->
        val row = ShortArray(frame.width)
        val apart = FloatArray(w)
        var ab = 0.0
        var bb = 0.0
        var aa = 0.0
        var n = 0L
        for (k in from until until) {
            val y = 8 * k + (k and 1)
            frame.row(y, row, 0)
            fun at(x: Int) = (row[x].toInt() and 0xffff).toFloat()
            for (x in 2 until w - 2) apart[x] = at(x) - (at(x - 2) + at(x + 2)) / 2f
            for (x in 3 until w - 3) {
                val light = maxOf(0f, (at(x - 1) + at(x + 1)) / 2f - m.black[0])
                val most = EVEN * (m.noiseS * light * range + m.noiseO * range * range)
                if (apart[x - 1] * apart[x - 1] > most || apart[x + 1] * apart[x + 1] > most || apart[x] * apart[x] > 10f * most) continue
                val p = (pattern.at(x, y) - (pattern.at(x - 2, y) + pattern.at(x + 2, y)) / 2f) / SensorPattern.STEPS
                ab += apart[x] * p
                bb += p * p
                aa += apart[x] * apart[x]
                n++
            }
        }
        synchronized(lock) { both += ab; own += bb; noise += aa; count += n }
    }
    if (count < 100 || own <= 0.0) return null
    if (kotlin.math.sqrt(noise / count / own) > sure) return null
    return (both / own).toFloat()
}

/** Three times the noise of a pixel less its two neighbors, squared. */
private const val EVEN = 9f * 1.5f

/** What went wrong while measuring, in words for the person holding the phone. */
class NotDark(message: String) : Exception(message)

/** Adds up frames taken with the lens covered. [frames] is limited by the 16 bits of each sum. */
class DarkSum(val width: Int, val height: Int) {
    private val sum = ShortArray(width * height)
    var frames = 0
        private set

    fun add(frame: RawSource) {
        require(frame.width == width && frame.height == height) { "Frames differ in size" }
        check(frames < 64) { "Too many frames for one sum" }
        parallelChunks(height, 32) { from, until ->
            val line = ShortArray(width)
            for (y in from until until) {
                frame.row(y, line, 0)
                val at = y * width
                for (x in 0 until width) sum[at + x] = minOf(65535, (sum[at + x].toInt() and 0xffff) + (line[x].toInt() and 0xffff)).toShort()
            }
        }
        frames++
    }

    fun mean(i: Int) = (sum[i].toInt() and 0xffff).toFloat() / frames
}

/** The averages of a pixel's own color over the 64x64 pixels around: what light, or a slope of the sensor's black, adds. */
private class Ground(private val s: DarkSum) {
    private val columns = (s.width + CELL - 1) / CELL
    private val rows = (s.height + CELL - 1) / CELL
    val level = FloatArray(columns * rows * 4)

    init {
        parallelChunks(rows, 1) { r, _ ->
            for (c in 0 until columns) {
                val total = DoubleArray(4)
                val count = IntArray(4)
                for (y in r * CELL until minOf(s.height, (r + 1) * CELL)) for (x in c * CELL until minOf(s.width, (c + 1) * CELL)) {
                    val p = (y and 1) * 2 + (x and 1)
                    total[p] += s.mean(y * s.width + x).toDouble()
                    count[p]++
                }
                for (p in 0..3) level[(r * columns + c) * 4 + p] = (total[p] / maxOf(1, count[p])).toFloat()
            }
        }
    }

    fun at(x: Int, y: Int) = level[(y / CELL * columns + x / CELL) * 4 + (y and 1) * 2 + (x and 1)]

    companion object { const val CELL = 64 }
}

private fun checkDark(ground: Ground, black: FloatArray) {
    if (ground.level.indices.any { ground.level[it] - black[it % 4] > MOST_LIGHT }) throw NotDark("Light got in. Cover the lens completely and try again.")
}

/** Throws [NotDark] when light reached the sensor. */
fun checkDark(sum: DarkSum, black: FloatArray) = checkDark(Ground(sum), black)

/** What was found, for the log. [share] is how much of the averaged frames was the pattern and not leftover noise. */
class Measured(val pattern: SensorPattern, val share: Float, val strength: Float)

/**
 * The pattern from two halves [a] and [b] of the frames at [SensorPattern.ISO], and [low] at [SensorPattern.SECOND_ISO]. What both halves
 * agree on is the pattern, the rest is noise that is left, and every pixel is trusted only that far.
 */
fun patternFrom(a: DarkSum, b: DarkSum, low: DarkSum, black: FloatArray): Measured {
    val w = a.width
    val h = a.height
    val grounds = listOf(a, b, low).map(::Ground)
    grounds.forEach { checkDark(it, black) }
    var both = 0.0
    var alone = 0.0
    var lower = 0.0
    val lock = Any()
    parallelChunks(h, 32) { from, until ->
        var ab = 0.0
        var aa = 0.0
        var al = 0.0
        for (y in from until until) for (x in 0 until w) {
            val i = y * w + x
            // a few pixels far off would decide everything alone
            val u = (a.mean(i) - grounds[0].at(x, y)).coerceIn(-4f, 4f)
            val v = (b.mean(i) - grounds[1].at(x, y)).coerceIn(-4f, 4f)
            val l = (low.mean(i) - grounds[2].at(x, y)).coerceIn(-4f, 4f)
            ab += u * v
            aa += (u * u + v * v) / 2.0
            al += (u + v) / 2.0 * l
        }
        synchronized(lock) { both += ab; alone += aa; lower += al }
    }
    if (both < 0.05 * alone) throw NotDark("This sensor shows no pattern worth removing.")
    // the mean of both halves has half of the noise of one
    val share = (both / (both + (alone - both) / 2)).toFloat()
    val slope = (log2((lower / both).coerceIn(0.01, 1.0)) / log2(SensorPattern.SECOND_ISO.toDouble() / SensorPattern.ISO)).toFloat()
    val data = ByteBuffer.allocateDirect(w * h)
    parallelChunks(h, 32) { from, until ->
        for (y in from until until) for (x in 0 until w) {
            val i = y * w + x
            val v = (a.mean(i) - grounds[0].at(x, y) + b.mean(i) - grounds[1].at(x, y)) / 2f
            data.put(i, (v * share * SensorPattern.STEPS).roundToInt().coerceIn(-127, 127).toByte())
        }
    }
    return Measured(SensorPattern(w, h, data, slope), share, kotlin.math.sqrt(both / (w.toDouble() * h)).toFloat())
}

/** More than this above black, anywhere, is light and not the sensor. */
private const val MOST_LIGHT = 3f
