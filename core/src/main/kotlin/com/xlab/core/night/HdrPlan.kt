package com.xlab.core.night

/** @param gain how much brighter the developed photo must be made to match the metered exposure */
data class HdrPlan(val burst: BurstPlan, val gain: Float)

/** Underexposes by up to two stops, depending on how much of the picture is blown out. */
fun planHdrBurst(
    meteredExposureNs: Long,
    meteredIso: Int,
    clippedFraction: Float,
    minIso: Int,
    maxIso: Int,
    frames: Int = 6,
    maxExposureNs: Long = 33_333_333L,
): HdrPlan {
    val stops = 2f * ((clippedFraction - 0.002f) / 0.08f).coerceIn(0f, 1f)
    val metered = meteredExposureNs.toDouble() * meteredIso
    val target = metered / Math.pow(2.0, stops.toDouble())
    // Low ISO first: it holds more highlight range. Shorten the exposure only once ISO is at its floor.
    val exposure = minOf(meteredExposureNs, maxExposureNs, (target / minIso).toLong())
    val iso = Math.round(target / exposure).coerceIn(minIso.toLong(), maxIso.toLong()).toInt()
    return HdrPlan(BurstPlan(exposure, iso, frames), (metered / (exposure.toDouble() * iso)).toFloat().coerceAtLeast(1f))
}

/** Share of the picture that is blown out, from a sample of pixels. */
fun clippedFraction(frame: com.xlab.core.raw.RawSource, white: Float): Float {
    val line = ShortArray(frame.width)
    val limit = white * 0.97f
    var clipped = 0
    var total = 0
    for (y in 0 until frame.height step 9) {
        frame.row(y, line, 0)
        for (x in 0 until frame.width step 7) {
            if ((line[x].toInt() and 0xffff) >= limit) clipped++
            total++
        }
    }
    return clipped / total.toFloat()
}
