package com.xlab.core.camera

import kotlin.math.hypot

/** Where a camera looks. In the order in which Xlab would take one when it has the choice. */
enum class Side { BACK, FRONT, EXTERNAL }

/** What a lens is beside the main one of its side. [OTHER] shows about as much as that one, or does not tell. */
enum class LensKind { MAIN, ULTRA_WIDE, TELEPHOTO, OTHER }

/** What a phone tells of a camera: [mm] is its focal length as on film, [parts] the lenses that it puts together to one camera. */
class CameraFacts(val id: String, val side: Side, val mm: Float?, val parts: List<CameraFacts> = emptyList())

/** A camera that can be opened by its [id]. Its [parts] may only be reached by zooming. */
data class Lens(val id: String, val side: Side, val kind: LensKind, val mm: Float?, val parts: List<Lens> = emptyList())

/** From this share of the main lens's focal length down a lens counts as ultra-wide, and from the other up as telephoto. */
private const val ULTRA_WIDE_UP_TO = 0.75f
private const val TELEPHOTO_FROM = 1.5f

/** The diagonal of a picture on 35 mm film. */
private const val FILM_DIAGONAL_MM = 43.27f

/** The focal length that shows as much on film, or null for numbers that cannot be true. */
fun filmLength(focalMm: Float, sensorWidthMm: Float, sensorHeightMm: Float): Float? =
    (focalMm * FILM_DIAGONAL_MM / hypot(sensorWidthMm, sensorHeightMm)).takeIf { it.isFinite() && it > 0f }

/** Names all [cameras]. Phones list the main one of each side first. */
fun lensesOf(cameras: List<CameraFacts>): List<Lens> {
    val mains = cameras.groupBy { it.side }.mapValues { (_, all) -> all.first() }
    return cameras.map { camera ->
        val main = mains.getValue(camera.side)
        val parts = camera.parts.map { Lens(it.id, it.side, kindOf(it.mm, main.mm) ?: LensKind.MAIN, it.mm) }
        val kind = if (camera === main) LensKind.MAIN else kindOf(camera.mm, main.mm) ?: LensKind.OTHER
        Lens(camera.id, camera.side, kind, camera.mm, parts)
    }
}

/** Null for a lens that shows about as much as the main one. */
private fun kindOf(mm: Float?, mainMm: Float?): LensKind? {
    if (mm == null || mainMm == null) return LensKind.OTHER
    return when {
        mm <= mainMm * ULTRA_WIDE_UP_TO -> LensKind.ULTRA_WIDE
        mm >= mainMm * TELEPHOTO_FROM -> LensKind.TELEPHOTO
        else -> null
    }
}
