package com.xlab.core.raw

import kotlin.math.log2
import kotlin.math.pow

/**
 * How much a photo may decide for itself, see [DevelopParams.auto], from what the camera measured. In the dark, dark is how
 * it should look, and lifting it shows more noise than scene.
 */
fun autoFor(exposureNs: Long, iso: Int, slider: Float = 0f): Float {
    // from an evening room to a street at night
    val dark = (log2(exposureNs * 1e-9 * iso / 16) - slider) / log2(106.0 / 16)
    return 1f - 0.5f * dark.toFloat().coerceIn(0f, 1f)
}

/**
 * How dim a place is, from a room with its lamps on, 0, to one with a single lamp, 1. There the picture may be dark: lifting the
 * background shows mostly noise and turns black grey. Whoever is in the picture comes first. Below 0 it is brighter than that room, down
 * to -2 for full daylight. The camera exposes longer when the [slider] asks for it, in stops, which says nothing about the place.
 */
fun dimFor(exposureNs: Long, iso: Int, slider: Float = 0f): Float = ((log2(exposureNs * 1e-9 * iso / 150) - slider) / log2(900.0 / 150)).toFloat().coerceIn(-2f, 1f)

/** The exposure the camera measured, for [DevelopParams.measured]. */
fun measuredFor(exposureNs: Long, iso: Int): Float = (exposureNs * 1e-9 * iso).toFloat()

internal const val MIDDLE = -2.47f // middle grey, 0.18, in stops

/**
 * How much local tone changes light whose surroundings measure [base] stops: dark comes up by [lift] per stop, bright comes down by [squeeze].
 * HDR lifts the shade by [extra] on top, but not what is black.
 */
internal fun pull(base: Float, lift: Float, extra: Float, squeeze: Float, shade: Float): Float {
    val away = MIDDLE - base
    return 2f.pow(if (away > 0f) helped(away, shade) * lift + helpedMore(away, shade) * extra else away * squeeze)
}

/**
 * How many stops of the way to middle grey count for light [away] stops below it. Shade is lifted as a whole, but what is darker than the
 * [shade] of the scene, like black hair and black cloth, is meant to be dark: the further down, the less it gets. Or every shadow turns grey.
 */
internal fun helped(away: Float, shade: Float) = maxOf(0f, minOf(away, shade + DEEP * (shade - away)))

private const val DEEP = 0.45f

/** As [helped], for what HDR lifts more than a normal photo: gone [BLACK] stops below the [shade]. */
internal fun helpedMore(away: Float, shade: Float) = maxOf(0f, minOf(away, shade * (1f - (away - shade) / BLACK)))

private const val BLACK = 1f

/** The local tone of a normal photo. What is stronger is there for the shade alone. */
const val PHOTO_TONE = 0.35f

/** How far below middle grey the shade of a scene ends whose light is [seen] stops on average. */
internal fun shadeFor(seen: Float) = (MIDDLE - seen + 1.5f).coerceIn(2.4f, 4.5f)

internal const val BRIGHT = -0.515f // 0.7, in stops: where the brightest large areas should end up

/** The brighter the bright areas of the scene, the more they have to come down to keep their color and detail. */
internal fun squeezeFor(bright: Float, localTone: Float) =
    minOf(0.8f, 2f * localTone * (1f - (BRIGHT - MIDDLE) / maxOf(bright - MIDDLE, 1e-3f)).coerceIn(0.15f, 0.55f))

/**
 * By how many stops a room by day is darker than a place outdoors or one with its lamps on. Its walls and all that is pale in it would
 * glare, while a sky or an evening room is right. Between a cloudy day outdoors and a room by a window this comes in slowly.
 */
private const val INDOORS = 0.5f

internal fun indoors(dim: Float) = INDOORS * smooth(-2f, -1.3f, dim) * (1f - smooth(-1.1f, -0.3f, dim))

/** How light a wall that fills a quarter of the picture may get in a room with its lamps on, before the display curve. About 170 of 255 in the photo. */
internal const val WALL = 0.31f

/** From this quarter of a stop on, counted from -12, light is far brighter than white: 1.7 times. */
internal const val LAMP = 51

/** So much of a picture is its lightest part, which tells how light a room is. */
internal const val PART = 0.15f
