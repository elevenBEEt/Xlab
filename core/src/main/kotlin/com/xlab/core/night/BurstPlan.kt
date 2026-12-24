package com.xlab.core.night

data class BurstPlan(val exposureNs: Long, val iso: Int, val frames: Int)

/**
 * Keeps the metered brightness while capping exposure time so handheld frames stay sharp.
 * When the ISO limit leaves frames underexposed, more of them are taken.
 */
fun planBurst(
    meteredExposureNs: Long,
    meteredIso: Int,
    minIso: Int,
    maxIso: Int,
    maxExposureNs: Long = 33_333_333L,
    baseFrames: Int = 10,
    maxFrames: Int = 15,
): BurstPlan {
    val exposure = minOf(meteredExposureNs, maxExposureNs)
    val wanted = Math.round(meteredExposureNs.toDouble() * meteredIso / exposure)
    val iso = wanted.coerceIn(minIso.toLong(), maxIso.toLong()).toInt()
    return BurstPlan(exposure, iso, if (wanted > maxIso) maxFrames else baseFrames)
}
