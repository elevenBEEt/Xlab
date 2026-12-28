package com.xlab.core.night

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/** A tiny grey copy of the live picture, 0 to 1. */
class SmallPicture(val width: Int, val height: Int, val light: FloatArray, val timeNs: Long = 0)

/** How still things are right before a photo. Null stands for not known, which counts as not still. */
data class Stillness(
    /** How fast the phone turns, in radians per second. */
    val shake: Float?,
    /** How fast the fastest thing in the picture moves by itself, in pixels of a photo per second. */
    val moved: Float?,
) {
    /** Held still by hand. */
    val still get() = calm(BY_HAND, STILL_NS)

    /** Leaning on something or standing. No hand is that calm. */
    val propped get() = calm(PROPPED, PROPPED_NS)

    private fun calm(most: Float, shutterNs: Long) = shake != null && shake <= most && moved != null && moved * shutterNs * 1e-9f <= SMEAR
}

/** So many pixels of a photo a radian is wide. */
private const val PIXELS = 2900f

/**
 * At this speed the picture moves six pixels in a tenth of a second, of which the lens, which moves against it, should leave one or two.
 */
private const val BY_HAND = 0.02f
private const val PROPPED = 0.004f

/** How far something may move while the shutter is open. The usual shutter smears twice as fast a movement as much. */
private const val SMEAR = 8f

/** The shutter for things that hold still, in whole flickers of a lamp at 50 and at 60 Hz. */
const val STILL_NS = 100_000_000L
const val PROPPED_NS = 200_000_000L

/**
 * How fast something moves by itself between [a] and [b], in pixels of a photo per second. A hand moves the whole picture alike, but no
 * further than the phone's turning allows, [shake] in radians per second: someone who fills the picture moves all of it too.
 */
fun movement(a: SmallPicture, b: SmallPicture, shake: Float): Float {
    require(a.width == b.width && a.height == b.height)
    val w = a.width
    val h = a.height
    val seconds = maxOf((b.timeNs - a.timeNs) * 1e-9f, 0.03f)
    val pixels = LONG_SIDE / maxOf(w, h)
    // A lamp is white however long the camera exposes. So when that changes, the lamp does not get darker with the rest, which looks like
    // movement. Its edge is mixed with what is beside it.
    val lamps = BooleanArray(w * h)
    for (y in 0 until h) for (x in 0 until w) if (a.light[y * w + x] >= WHITE && b.light[y * w + x] >= WHITE) {
        for (j in maxOf(0, y - 2)..minOf(h - 1, y + 2)) for (i in maxOf(0, x - 2)..minOf(w - 1, x + 2)) lamps[j * w + i] = true
    }
    fun light(p: SmallPicture) = p.light.indices.sumOf { if (lamps[it]) 0.0 else p.light[it].toDouble() }
    val same = (maxOf(light(a), 1e-6) / maxOf(light(b), 1e-6)).toFloat()
    // the steps of hard edges would look like movement
    val before = soft(a)
    val after = soft(b)
    val across = FloatArray(w * h)
    val down = FloatArray(w * h)
    val change = FloatArray(w * h)
    for (y in 1 until h - 1) for (x in 1 until w - 1) {
        val i = y * w + x
        if (lamps[i]) continue
        across[i] = (before[i + 1] - before[i - 1] + same * (after[i + 1] - after[i - 1])) / 4
        down[i] = (before[i + w] - before[i - w] + same * (after[i + w] - after[i - w])) / 4
        change[i] = before[i] - same * after[i]
    }
    val whole = shift(across, down, change, w, 1, 1, w - 2, h - 2, 0f)
    // the hand
    val far = hypot(whole.x, whole.y)
    val most = shake * PIXELS * seconds / pixels
    val part = if (far > most) most / far else 1f
    val left = FloatArray(w * h) { change[it] - part * (whole.x * across[it] + whole.y * down[it]) }
    val inside = (1 until h - 1).flatMap { y -> (1 until w - 1).map { y * w + it } }.filter { !lamps[it] }
    if (inside.isEmpty()) return Float.POSITIVE_INFINITY // nothing to tell it from
    val noise = maxOf(1.5f * inside.map { abs(left[it]) }.sorted()[inside.size / 2], LEAST)
    var fastest = 0f
    for (y in 1..h - 1 - BLOCK step BLOCK / 2) for (x in 1..w - 1 - BLOCK step BLOCK / 2) {
        val s = shift(across, down, left, w, x, y, BLOCK, BLOCK, noise)
        fastest = maxOf(fastest, hypot(s.x, s.y) - SURE * s.unsure)
    }
    // whatever moves by more than its own edges are wide fits no shift at all
    val odd = inside.count { i -> abs(left[i]) > 5 * noise + 0.15f * hypot(across[i], down[i]) } / inside.size.toFloat()
    if (odd > ODD) fastest = maxOf(fastest, 0.5f)
    return fastest * pixels / seconds
}

/** [unsure] is how far off [x] and [y] may be on average. */
private class Shift(val x: Float, val y: Float, val unsure: Float)

/** The shift that explains the change in a part of the picture best. Only the direction across its edges can be seen. */
private fun shift(across: FloatArray, down: FloatArray, change: FloatArray, w: Int, x0: Int, y0: Int, wide: Int, high: Int, noise: Float): Shift {
    var xx = 0f
    var yy = 0f
    var xy = 0f
    var xt = 0f
    var yt = 0f
    var tt = 0f
    for (y in y0 until y0 + high) for (x in x0 until x0 + wide) {
        val i = y * w + x
        xx += across[i] * across[i]
        yy += down[i] * down[i]
        xy += across[i] * down[i]
        xt += across[i] * change[i]
        yt += down[i] * change[i]
        tt += change[i] * change[i]
    }
    // the stronger of the two directions edges run in
    val strong = (xx + yy) / 2 + sqrt((xx - yy) * (xx - yy) / 4 + xy * xy)
    // without a real edge it would only follow the noise
    if (strong < maxOf(1e-6f, EDGE * noise * noise * wide * high)) return Shift(0f, 0f, 1f)
    // a little resistance keeps the weak direction from running away with noise
    val a = xx + 0.1f * strong
    val d = yy + 0.1f * strong
    val all = a * d - xy * xy
    val dx = (xt * d - yt * xy) / all
    val dy = (yt * a - xt * xy) / all
    val rest = maxOf(0f, tt - dx * xt - dy * yt) / (wide * high)
    // neighbors were mixed, so their noise is alike
    return Shift(dx, dy, 1.7f * maxOf(noise, sqrt(rest)) / sqrt(strong))
}

private const val LONG_SIDE = 4080f
private const val BLOCK = 8
private const val SURE = 3f
private const val EDGE = 10f
private const val ODD = 0.004f

/**
 * Whether the live picture shows a lamp: at least [LAMP_POINTS] points as good as white, which one faulty or glinting point is not, and
 * at most [LAMP_MOST] of the picture, which a white wall or a bright sky is not.
 */
fun lampIn(p: SmallPicture): Boolean {
    val white = p.light.count { it >= WHITE }
    return white >= LAMP_POINTS && white <= LAMP_MOST * p.light.size
}

private const val LAMP_POINTS = 2
private const val LAMP_MOST = 0.15f

/** From here on a point of the live picture is as good as white. */
private const val WHITE = 0.95f

/** Each point mixed with its neighbors, 1 2 1 in both directions. */
private fun soft(p: SmallPicture): FloatArray {
    fun mix(from: FloatArray, step: Int, at: (Int) -> Int, last: Int) =
        FloatArray(from.size) { i -> ((if (at(i) > 0) from[i - step] else from[i]) + 2 * from[i] + (if (at(i) < last) from[i + step] else from[i])) / 4 }
    return mix(mix(p.light, 1, { it % p.width }, p.width - 1), p.width, { it / p.width }, p.height - 1)
}

/** Noise is never taken for less than this, or a very clean picture would seem to move. */
private const val LEAST = 0.001f
