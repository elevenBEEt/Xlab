package com.xlab.core.raw

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

private const val KNEE = 0.6f

/** How hard highlights are squeezed so that [white] just fits: the bend that continues the straight part smoothly. */
internal fun bendFor(white: Float): Float {
    if (white <= 1.001f) return 0f
    var low = 1e-4f
    var high = 1e4f
    repeat(60) {
        val a = sqrt(low * high)
        if ((1f - KNEE) * a < ln(1f + a * (white - KNEE))) low = a else high = a
    }
    return low
}

/** The squeezed part of the curve: logarithmic, so every stop of highlights gets its share. */
private fun roll(v: Float, white: Float, bend: Float) = KNEE + (1f - KNEE) * ln(1f + bend * (v - KNEE)) / ln(1f + bend * (white - KNEE))

/** Linear light to display value. [white] is the brightest light that still shows detail. */
fun displayTone(x: Float, white: Float, contrast: Float, bend: Float = bendFor(white)): Float {
    val v = x.coerceIn(0f, white)
    val rolled = if (bend == 0f || v <= KNEE) minOf(1f, v / minOf(white, 1f)) else roll(v, white, bend)
    val s = if (rolled <= 0.0031308f) 12.92f * rolled else 1.055f * rolled.pow(1f / 2.4f) - 0.055f
    return (s + (s * s * (3f - 2f * s) - s) * contrast).coerceIn(0f, 1f)
}

/** How much of the bright colors keeps its hue. The rest washes out toward white, as very bright light does to the eye. */
private const val KEEP = 0.7f

/** Turns linear light into display values, in place. */
internal fun displayColor(c: FloatArray, white: Float, contrast: Float, bend: Float) {
    val top = minOf(white, maxOf(c[0], c[1], c[2]))
    // squeezing each color alone would pull them together and turn a bright blue sky white
    val k = if (bend == 0f || top <= KNEE) 0f else roll(top, white, bend) / top
    for (i in 0..2) {
        val alone = displayTone(c[i], white, contrast, bend)
        c[i] = if (k == 0f) alone else alone + (displayTone(c[i] * k, 1f, contrast, 0f) - alone) * KEEP
    }
}

/** How much of the texture that squeezed highlights lose is given back. */
private const val TEXTURE = 0.6f

/** How flat the curve is near [white] compared with a straight one, turned into how much fine differences must grow there. */
internal fun crispFor(white: Float, bend: Float): Float {
    if (bend == 0f) return 0f
    val a = 1f + bend * (white - KNEE)
    val slope = white * (1f - KNEE) * bend / (a * ln(a))
    return (TEXTURE * (1f / slope - 1f)).coerceIn(0f, 1.5f)
}
