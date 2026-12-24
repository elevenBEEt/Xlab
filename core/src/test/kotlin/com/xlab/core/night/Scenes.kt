package com.xlab.core.night

import com.xlab.core.raw.ArrayRaw
import com.xlab.core.raw.BayerImage
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.RawMeta
import java.util.Random
import kotlin.math.sqrt

const val S = 4e-4f
const val O = 2e-5f

fun meta(cfa: Cfa = Cfa.RGGB, gains: FloatArray = floatArrayOf(1f, 1f, 1f, 1f)) = RawMeta(
    cfa, FloatArray(4) { 64f }, 1023f, gains, floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), null, S, O,
)

/** Builds a noisy 10-bit RAW frame from a scene given as signal 0..1 at each pixel. */
fun raw(w: Int, h: Int, seed: Long, noise: Boolean = true, scene: (Int, Int) -> Float): ArrayRaw {
    val rnd = Random(seed)
    return ArrayRaw(w, h, ShortArray(w * h) {
        val v = scene(it % w, it / w)
        val n = if (noise) rnd.nextGaussian().toFloat() * sqrt(S * v + O) else 0f
        (64f + (v + n) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
    })
}

fun texture(w: Int, h: Int): GrayImage {
    val rnd = Random(7)
    val coarse = FloatArray((w / 4 + 2) * (h / 4 + 2)) { rnd.nextFloat() }
    val cw = w / 4 + 2
    return GrayImage(w, h, FloatArray(w * h) {
        val x = (it % w) / 4f; val y = (it / w) / 4f
        val i = x.toInt(); val j = y.toInt(); val a = x - i; val b = y - j
        (coarse[j * cw + i] * (1 - a) + coarse[j * cw + i + 1] * a) * (1 - b) +
            (coarse[(j + 1) * cw + i] * (1 - a) + coarse[(j + 1) * cw + i + 1] * a) * b
    })
}

fun shifted(g: GrayImage, dx: Int, dy: Int) = GrayImage(g.width, g.height, FloatArray(g.width * g.height) {
    val x = (it % g.width - dx).coerceIn(0, g.width - 1); val y = (it / g.width - dy).coerceIn(0, g.height - 1)
    g.data[y * g.width + x]
})

fun std(b: BayerImage): Float {
    val m = b.data.average()
    return sqrt(b.data.sumOf { (it - m) * (it - m) } / b.data.size).toFloat()
}
