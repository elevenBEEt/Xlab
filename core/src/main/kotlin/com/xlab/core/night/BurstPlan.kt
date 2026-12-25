package com.xlab.core.night

import com.xlab.core.camera.Limits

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

/**
 * The plan for Night when the shutter is left to Xlab: as long as the phone and the scene hold still, but no longer than it takes to
 * get down to ISO [CLEAN_ISO]. Everything together stays below three seconds.
 */
fun planNight(meteredNs: Long, meteredIso: Int, limits: Limits, frames: Int, stillness: Stillness): BurstPlan {
    val light = meteredNs.toDouble() * meteredIso
    val longest = when {
        stillness.propped -> PROPPED_NS
        stillness.still -> STILL_NS
        isDim(light) -> DIM_NS
        else -> USUAL_NS
    }
    val enough = listOf(USUAL_NS, DIM_NS, STILL_NS, PROPPED_NS).filter { it <= longest && (it <= USUAL_NS || light / it >= CLEAN_ISO) }.max()
    val plan = planBurst(meteredNs, meteredIso, limits.minIso, limits.maxIso, enough, frames, minOf(15, frames * 3 / 2)).let {
        // the camera itself never meters longer than its preview allows, so there may be more to collect
        if (it.exposureNs == enough || meteredNs < USUAL_NS) it
        else it.copy(exposureNs = enough, iso = Math.round(light / enough).coerceIn(limits.minIso.toLong(), limits.maxIso.toLong()).toInt())
    }
    return plan.copy(frames = minOf(plan.frames, (NIGHT_NS / (plan.exposureNs + BETWEEN_NS)).toInt()))
}

/** Whether Night could use more [light], time times ISO, than the usual shutter collects. */
fun nightWantsMore(light: Double) = light / DIM_NS >= CLEAN_ISO

private const val CLEAN_ISO = 400
private const val NIGHT_NS = 3_000_000_000L

/** What the camera needs between two frames, at most. */
private const val BETWEEN_NS = 20_000_000L
