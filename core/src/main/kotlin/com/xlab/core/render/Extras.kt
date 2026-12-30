package com.xlab.core.render

import com.xlab.core.raw.PackedImage
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.util.Locale
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt

/** What belongs to a photo besides its look. Never part of the kept original. */
data class Extras(
    /** Multiplies the glow of the look. */
    val glow: Float = 1f,
    /** none, white or black. */
    val border: String = "none",
    val date: Boolean = false,
    /** off, soft or strong. */
    val leak: String = "off",
) {
    val leakStrength get() = when (leak) { "soft" -> 0.3f; "strong" -> 0.8f; else -> 0f }
}

/** What the camera adds to a photo: nothing. Glow, leak, border and date come when it is edited. */
val cameraExtras = Extras(glow = 0f)

fun extrasOf(s: Settings) = Extras(s.number(Keys.GLOW), s.text(Keys.BORDER), s.on(Keys.DATE), s.text(Keys.LEAK))

/** Pixels of one brightness, 0 to 255, around the whole picture. */
data class Border(val width: Int, val level: Int) {
    companion object { val NONE = Border(0, 0) }
}

fun borderFor(name: String, frame: Frame): Border =
    if (name != "white" && name != "black") Border.NONE
    else Border((0.02f * minOf(frame.width, frame.height)).roundToInt() * 2, if (name == "white") 255 else 0)

/** The date as cameras printed it on film: year, month, day. */
fun stampText(year: Int, month: Int, day: Int): String = String.format(Locale.US, "'%02d %02d %02d", year % 100, month, day)

/** Which of the seven lines each digit lights up: top, both on the right, bottom, both on the left, middle. */
private val digits = arrayOf(0b0111111, 0b0000110, 0b1011011, 0b1001111, 0b1100110, 0b1101101, 0b1111101, 0b0000111, 0b1111111, 0b1101111)

/** The seven lines on a field of 0.52 by 1, as x and y of both ends. */
private val lines = arrayOf(
    floatArrayOf(0.1f, 0f, 0.42f, 0f), floatArrayOf(0.52f, 0.08f, 0.52f, 0.42f), floatArrayOf(0.52f, 0.58f, 0.52f, 0.92f), floatArrayOf(0.1f, 1f, 0.42f, 1f),
    floatArrayOf(0f, 0.58f, 0f, 0.92f), floatArrayOf(0f, 0.08f, 0f, 0.42f), floatArrayOf(0.1f, 0.5f, 0.42f, 0.5f),
)

private const val THICK = 0.055f
private const val HALO = 0.25f
private const val SLANT = 0.08f

/**
 * Writes [text] into the lower right corner of [frame] as it will be shown after turning it by [rotation] degrees clockwise, runs
 * [work], and puts the pixels back. It is written before the look is applied, as the date was exposed onto the film.
 */
fun <T> PackedImage.withStamp(text: String, frame: Frame, rotation: Int, work: () -> T): T {
    val turned = rotation % 180 != 0
    val w = if (turned) frame.height else frame.width
    val h = if (turned) frame.width else frame.height
    val size = 0.032f * maxOf(w, h)
    val strokes = ArrayList<FloatArray>()
    var pen = 0f
    for (c in text) pen += when (c) {
        '\'' -> 0.3f.also { strokes += floatArrayOf(pen + 0.05f, 0f, pen + 0.02f, 0.2f) }
        in '0'..'9' -> 0.82f.also { for (k in 0..6) if (digits[c - '0'] shr k and 1 == 1) strokes += lines[k].let { l -> floatArrayOf(pen + l[0], l[1], pen + l[2], l[3]) } }
        else -> 0.42f
    }
    val margin = 0.05f * minOf(w, h)
    val right = w - margin - (pen - 0.3f + SLANT) * size
    val top = h - margin - size
    val reach = (THICK + HALO) * size
    val u0 = (right - reach).toInt().coerceIn(0, w)
    val u1 = (right + pen * size + reach).toInt().coerceIn(0, w)
    val v0 = (top - reach).toInt().coerceIn(0, h)
    val v1 = (top + size + reach).toInt().coerceIn(0, h)
    fun place(u: Int, v: Int): Int {
        val x = when (rotation) { 90 -> v; 180 -> frame.width - 1 - u; 270 -> frame.width - 1 - v; else -> u }
        val y = when (rotation) { 90 -> frame.height - 1 - u; 180 -> frame.height - 1 - v; 270 -> u; else -> v }
        return (y + frame.y) * width + x + frame.x
    }
    val before = IntArray((u1 - u0) * (v1 - v0)) { this[place(u0 + it % (u1 - u0), v0 + it / (u1 - u0))] }
    try {
        for (i in before.indices) {
            val y = (v0 + i / (u1 - u0) + 0.5f - top) / size
            val x = (u0 + i % (u1 - u0) + 0.5f - right) / size + SLANT * (y - 1f)
            val d = strokes.minOf { away(x, y, it) } - THICK
            if (d >= HALO) continue
            val ink = 0.92f * (0.5f - d * size).coerceIn(0f, 1f)
            val halo = 0.3f * (exp(-maxOf(d, 0f) / 0.07f) - exp(-HALO / 0.07f))
            val v = before[i]
            this[place(u0 + i % (u1 - u0), v0 + i / (u1 - u0))] = PackedImage.pack(
                mix((v ushr 20) / 1023f, 1f, ink) + halo, mix((v shr 10 and 1023) / 1023f, 0.52f, ink) + 0.18f * halo, mix((v and 1023) / 1023f, 0.12f, ink),
            )
        }
        return work()
    } finally {
        for (i in before.indices) this[place(u0 + i % (u1 - u0), v0 + i / (u1 - u0))] = before[i]
    }
}

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/** How far a point is from a line between two others. */
private fun away(x: Float, y: Float, l: FloatArray): Float {
    val dx = l[2] - l[0]
    val dy = l[3] - l[1]
    val t = (((x - l[0]) * dx + (y - l[1]) * dy) / (dx * dx + dy * dy)).coerceIn(0f, 1f)
    return hypot(x - l[0] - t * dx, y - l[1] - t * dy)
}
