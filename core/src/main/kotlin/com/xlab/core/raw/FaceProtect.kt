package com.xlab.core.raw

import kotlin.math.abs

/** How far around a [Spot] counts, of the picture's width. The camera measures a square of the same size. */
internal const val SPOT = 0.05f

/** Whether sample [x], [y] lies in the square the camera measures around [spot]. */
internal fun inSpot(spot: Spot, x: Int, y: Int, w: Int, h: Int) =
    abs(x - spot.x * w) <= SPOT * w && abs(y - spot.y * h) <= SPOT * w

/** By how many stops the picture gets brighter at most because something dark was tapped. A whole stop made a room glare for a bit of black wood. */
internal const val LITTLE = 0.35f

/** How much of the help for shadows is left out when the face has far more light than the rest. */
internal const val LEAVE = 0.65f

/** Between these many stops a face looks well lit, be it dark or light. */
internal const val FACE_LEAST = -2.4f
internal const val FACE_MOST = -1.7f

/**
 * How much more red than blue a place has, as a share of its light. A cream wall stays below [WALL_WARMTH]. Golden, olive, tan and
 * deeper skin have more, so they keep their color when no face was found.
 */
internal const val WALL_WARMTH = 0.40f
internal const val SKIN_WARMTH = 0.48f

/**
 * How far green sits toward blue rather than red, as a share of the light: (red + blue - 2 green) / light. A cream wall is below
 * [WALL_CAST]. Pale and very pale skin are above [SKIN_CAST]. Golden and olive skin can sit below that, and are kept by [SKIN_WARMTH].
 */
internal const val WALL_CAST = 0.00f
internal const val SKIN_CAST = 0.06f

/**
 * How much a place looks like skin beside a lamp, 0 to 1. A cream wall is low on both counts. Pale skin is kept by the cast,
 * golden and olive skin by red minus blue.
 */
internal fun skinBesideLamp(redder: Float, bluer: Float, own: Float) =
    maxOf(smooth(WALL_WARMTH, SKIN_WARMTH, (redder - bluer) / own), smooth(WALL_CAST, SKIN_CAST, (redder + bluer) / own))
