package com.xlab.core.night

/** Exposure and ISO of one frame. */
data class Shot(val exposureNs: Long, val iso: Int) {
    val light get() = exposureNs.toDouble() * iso
}

/** Up to here a frame may be exposed longer than metered: it still freezes movement, and is one whole flicker of a lamp. */
private const val FREEZES_NS = 10_000_000L

/**
 * One short frame that keeps the highlights, then longer ones for the rest of the picture. This sensor loses its shadows
 * to readout noise, not to a lack of light, so one well filled frame is worth more there than many dark ones.
 *
 * @param stops how much darker than metered the short frame is
 */
fun planBracket(
    meteredNs: Long, meteredIso: Int, minIso: Int, maxIso: Int, minExposureNs: Long, frames: Int, stops: Float, maxExposureNs: Long = 33_333_333L,
): List<Shot> {
    val metered = meteredNs.toDouble() * meteredIso
    fun shot(light: Double, exposureNs: Long) = Shot(exposureNs, Math.round(light / exposureNs).coerceIn(minIso.toLong(), maxIso.toLong()).toInt())
    val target = metered / Math.pow(2.0, stops.toDouble())
    // low ISO first, it holds more highlights; the exposure is shortened only once ISO is at its floor
    val short = shot(target, minOf(meteredNs, maxExposureNs, (target / minIso).toLong()).coerceAtLeast(minExposureNs))
    val long = shot(metered, maxOf(meteredNs, minOf(2 * meteredNs, FREEZES_NS)).coerceIn(minExposureNs, maxExposureNs))
    return listOf(short) + List(frames - 1) { long }
}

/** How the frames of a burst compare, from the exposures the camera reports. */
fun frameLights(shots: List<Shot>, noise: (frame: Int) -> Pair<Float, Float>): List<FrameLight> {
    val darkest = shots.minOf { it.light }
    return shots.mapIndexed { i, s -> noise(i).let { FrameLight((s.light / darkest).toFloat(), it.first, it.second) } }
}
