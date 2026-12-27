package com.xlab.core.camera

import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.night.mergeBurst
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.DevelopParams
import com.xlab.core.raw.DirectRaw
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.ShadingMap
import com.xlab.core.raw.develop
import com.xlab.core.render.Frame
import com.xlab.core.render.encodePhoto
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.Random
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/** One photo's worth of work in the heat test, and how warm the phone was just before it. */
data class HeatRound(val round: Int, val mergeMs: Long, val developMs: Long, val jpegMs: Long, val jpegBytes: Int, val phone: String) {
    val totalMs get() = mergeMs + developMs + jpegMs
}

/**
 * Works on the same made-up burst [rounds] times in a row, with no pause, as a photo is worked on: merge, develop, look and JPEG.
 * It shows whether photos take longer once the phone has warmed up. Nothing is saved. [phone] reads the heat before each round,
 * and sets the pace of the work as the camera does. [each] hears of every round as soon as it is done.
 */
fun heatTest(rounds: Int, phone: () -> String, each: (HeatRound) -> Unit, width: Int = 4080, height: Int = 3060, frames: Int = 6): List<HeatRound> {
    val meta = RawMeta(
        Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(1.9f, 1f, 1.02f, 1.6f), floatArrayOf(1.6f, -0.5f, -0.1f, -0.2f, 1.4f, -0.2f, 0f, -0.5f, 1.5f),
        ShadingMap(5, 4, FloatArray(80) { 1f + 0.08f * (it / 4 % 5 - 2) * (it / 4 % 5 - 2) + 0.02f * (it % 4) }), 4e-4f, 2e-5f,
    )
    val burst = List(frames) { madeUpFrame(width, height, it) }
    val lut = CubeLut.identity(33)
    val look = Look("heat", "Heat test")
    val done = mutableListOf<HeatRound>()
    for (n in 1..rounds) {
        val warm = phone()
        var t = System.nanoTime()
        fun lap() = ((System.nanoTime() - t) / 1_000_000).also { t = System.nanoTime() }
        val merged = mergeBurst(burst, meta)
        val merge = lap()
        val picture = develop(merged, meta, DevelopParams(1.5f, 0.3f))
        merged.releaseDirect(keepPixels = false)
        val developing = lap()
        val jpeg = encodePhoto(picture, lut, look, Frame(0, 0, width, height), 0.25f, 1, 92)
        done += HeatRound(n, merge, developing, lap(), jpeg.size, warm).also(each)
    }
    return done
}

/** What the heat test found, first in one line and then round by round, for the log. */
fun heatReport(rounds: List<HeatRound>): String {
    val part = maxOf(1, minOf(3, rounds.size / 2))
    val first = rounds.take(part).map { it.totalMs }.average()
    val last = rounds.takeLast(part).map { it.totalMs }.average()
    val change = ((last / first - 1) * 100).roundToLong()
    val verdict = if (change >= 0) "$change % slower" else "${-change} % faster"
    return buildString {
        append("Heat test, ${rounds.size} photos: the first $part took ${first.roundToLong()} ms each, the last $part took ${last.roundToLong()} ms each, $verdict.")
        for (r in rounds) append(String.format(Locale.ROOT, "\n%d: %d ms (merge %d, develop %d, JPEG %d), %s", r.round, r.totalMs, r.mergeMs, r.developMs, r.jpegMs, r.phone))
    }
}

/** A drawn scene with grain and a hand that moves a little from frame to frame, in memory as the camera hands it over. */
private fun madeUpFrame(width: Int, height: Int, n: Int): DirectRaw {
    val rnd = Random(3L + n)
    // a small piece is drawn and repeated, so that building the frames takes little time next to the work on them
    val tileW = minOf(width, 512)
    val tileH = minOf(height, 384)
    val piece = ShortArray(tileW * tileH) {
        val x = it % tileW + 2 * n
        val y = it / tileW - 3 * n
        val v = 0.02f + 0.4f * (0.5f + 0.5f * sin(x * 0.07f) * sin(y * 0.05f + x * 0.01f)) + if ((x / 40 + y / 40) % 5 == 0) 0.3f else 0f
        (64f + (v + rnd.nextGaussian().toFloat() * sqrt(4e-4f * v + 2e-5f)) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
    }
    return object : DirectRaw {
        override val width = width
        override val height = height
        override val stride = width * 2
        override val buffer: ByteBuffer = ByteBuffer.allocateDirect(stride * height).order(ByteOrder.nativeOrder()).also { b ->
            val s = b.asShortBuffer()
            for (y in 0 until height) {
                var x = 0
                while (x < width) {
                    val n = minOf(tileW, width - x)
                    s.put(piece, (y % tileH) * tileW, n)
                    x += n
                }
            }
        }
        override fun row(y: Int, out: ShortArray, offset: Int) {
            buffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer().position(y * width).get(out, offset, width)
        }
    }
}
