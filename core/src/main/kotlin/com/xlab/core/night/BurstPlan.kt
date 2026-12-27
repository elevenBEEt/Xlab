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

/**
 * Night with a lamp in view: every frame this many stops darker than metered, so the lamp and the light around it stay below the
 * sensor's limit. Develop brightens the picture back by as much. All frames stay alike, as in HDR+ (Hasinoff et al. 2016, "Burst
 * photography for high dynamic range and low-light imaging on mobile cameras"): the merge keeps its quickest path, and nothing waits
 * for an extra frame. The price is more grain in the deepest shade.
 */
const val LAMP_STOPS = 1f

/** Develop brightens a photo at most this much, see its gain in `Shooter`. */
private const val MOST_GAIN = 32.0

/**
 * The [plan] for Night when a lamp is in view, [LAMP_STOPS] darker: the same frames and shutter at a lower ISO, or a shorter shutter once the
 * ISO is at its floor. It never takes longer or more frames. [metered] is the light the camera measured, time times ISO, and [brighter]
 * how much Night brightens on top: where develop would have to brighten more than it can, the plan stays as it is.
 */
fun darkerForLamp(plan: BurstPlan, metered: Double, brighter: Double, minIso: Int, minNs: Long): BurstPlan {
    val light = plan.exposureNs.toDouble() * plan.iso / Math.pow(2.0, LAMP_STOPS.toDouble())
    if (metered / light * brighter > MOST_GAIN) return plan
    val iso = maxOf(minIso.toDouble(), light / plan.exposureNs)
    val ns = minOf(plan.exposureNs, maxOf(minNs, Math.round(light / iso)))
    return plan.copy(exposureNs = ns, iso = Math.round(iso).toInt())
}

/**
 * Night's plan once the live picture was looked at for a lamp, or not. [looked] is false when the setting is off or there is no
 * live picture to read. A missing [picture] after looking counts as no lamp, as a timeout does. The second value is the test note.
 */
fun nightLampOutcome(
    looked: Boolean,
    picture: SmallPicture?,
    plan: BurstPlan,
    metered: Double,
    brighter: Double,
    minIso: Int,
    minNs: Long,
): Pair<BurstPlan, String> {
    if (!looked) return plan to "not looked for"
    val lamp = picture?.let(::lampIn) == true
    if (!lamp) return plan to "no"
    val darker = darkerForLamp(plan, metered, brighter, minIso, minNs)
    return darker to if (darker == plan) "yes, but too dark to take it darker" else "yes, $LAMP_STOPS stops darker"
}

/** Whether Night could use more [light], time times ISO, than the usual shutter collects. */
fun nightWantsMore(light: Double) = light / DIM_NS >= CLEAN_ISO

private const val CLEAN_ISO = 400
private const val NIGHT_NS = 3_000_000_000L

/** What the camera needs between two frames, at most. */
private const val BETWEEN_NS = 20_000_000L
