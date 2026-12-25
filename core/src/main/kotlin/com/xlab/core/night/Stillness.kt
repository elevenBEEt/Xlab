package com.xlab.core.night

import kotlin.math.abs
import kotlin.math.sqrt

/** A tiny grey copy of the live picture, 0 to 1. */
class SmallPicture(val width: Int, val height: Int, val light: FloatArray)

/** How still things are right before a photo. Null stands for not known, which counts as not still. */
data class Stillness(
    /** How fast the phone turns, in radians per second. */
    val shake: Float?,
    /** Which part of the picture moves by itself, 0 to 1. */
    val moved: Float?,
) {
    private val sceneRests get() = moved != null && moved <= RESTS

    /** Held still by hand. */
    val still get() = sceneRests && shake != null && shake <= BY_HAND

    /** Leaning on something or standing. No hand is that calm. */
    val propped get() = sceneRests && shake != null && shake <= PROPPED
}

/**
 * One pixel of a photo sees about 1/2900 of a radian. At this speed the picture moves six pixels in a tenth of a second, of which
 * the lens, which moves against it, should leave one or two.
 */
private const val BY_HAND = 0.02f
private const val PROPPED = 0.004f
private const val RESTS = 0.004f

/** The shutter for things that hold still, in whole flickers of a lamp at 50 and at 60 Hz. */
const val STILL_NS = 100_000_000L
const val PROPPED_NS = 200_000_000L

/**
 * Which part of the picture has moved from [a] to [b] by itself. The shake of a hand moves all of it alike and does not count, and
 * neither does a change of brightness.
 */
fun movement(a: SmallPicture, b: SmallPicture): Float {
    require(a.width == b.width && a.height == b.height)
    val w = a.width
    val h = a.height
    val same = (a.light.average() / maxOf(b.light.average(), 1e-6)).toFloat()
    // the steps of hard edges would look like movement
    val before = soft(a)
    val after = soft(b)
    val inside = (1 until h - 1).flatMap { y -> (1 until w - 1).map { y * w + it } }
    val across = FloatArray(w * h)
    val down = FloatArray(w * h)
    val change = FloatArray(w * h)
    for (i in inside) {
        across[i] = (before[i + 1] - before[i - 1] + same * (after[i + 1] - after[i - 1])) / 4
        down[i] = (before[i + w] - before[i - w] + same * (after[i + w] - after[i - w])) / 4
        change[i] = same * after[i] - before[i]
    }
    // the one shift that explains most. The second time what moves by itself has no say any more
    var left = change
    var counts = inside
    var noise = 0f
    repeat(2) {
        var xx = 1e-6
        var yy = 1e-6
        var xy = 0.0
        var xt = 0.0
        var yt = 0.0
        for (i in counts) {
            xx += across[i] * across[i]
            yy += down[i] * down[i]
            xy += across[i] * down[i]
            xt += across[i] * change[i]
            yt += down[i] * change[i]
        }
        val all = maxOf(xx * yy - xy * xy, 1e-12)
        val dx = ((xt * yy - yt * xy) / all).toFloat()
        val dy = ((yt * xx - xt * xy) / all).toFloat()
        left = FloatArray(w * h).also { for (i in inside) it[i] = change[i] - dx * across[i] - dy * down[i] }
        noise = maxOf(1.5f * inside.map { abs(left[it]) }.sorted()[inside.size / 2], LEAST)
        counts = inside.filter { abs(left[it]) < 3 * noise }
    }
    // an edge is never explained completely, so it may be off by a little of its own height
    return inside.count { i -> abs(left[i]) > 5 * noise + 0.15f * sqrt(across[i] * across[i] + down[i] * down[i]) } / inside.size.toFloat()
}

/** Each point mixed with its neighbors, 1 2 1 in both directions. */
private fun soft(p: SmallPicture): FloatArray {
    fun mix(from: FloatArray, step: Int, at: (Int) -> Int, last: Int) =
        FloatArray(from.size) { i -> ((if (at(i) > 0) from[i - step] else from[i]) + 2 * from[i] + (if (at(i) < last) from[i + step] else from[i])) / 4 }
    return mix(mix(p.light, 1, { it % p.width }, p.width - 1), p.width, { it / p.width }, p.height - 1)
}

/** Noise is never taken for less than this, or a very clean picture would seem to move. */
private const val LEAST = 0.002f
