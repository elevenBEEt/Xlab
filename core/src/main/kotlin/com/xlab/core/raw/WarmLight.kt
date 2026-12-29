package com.xlab.core.raw

import kotlin.math.log2
import kotlin.math.pow

/** How much of a lamp's warmth beyond even gains stays in the photo. */
private const val KEPT = 0.5f

/**
 * The camera makes white white in any light. Under warm lamps alone that takes away all of their warmth, and light a little colder than
 * the rest turns blue. So a part of it stays. [gains] are red, green, green and blue. By day and under cold lamps red needs more help
 * than blue, and those stay as they are. In this phone's photos the two were 0.14 to 0.68 stops apart there, and 0.65 to 0.97 stops
 * the other way round under warm lamps.
 */
fun keepWarm(gains: FloatArray): FloatArray {
    val warm = log2(gains[3] / gains[0])
    if (!(warm > 0f)) return gains
    val part = 2f.pow(KEPT * warm / 2)
    return floatArrayOf(gains[0] * part, gains[1], gains[2], gains[3] / part)
}

/** How many times more red, and less blue, [kept] holds than the camera's own [gains]. The skin of a known person gets most of it back. */
fun warmthKept(gains: FloatArray, kept: FloatArray): Float = kept[0] / gains[0]
