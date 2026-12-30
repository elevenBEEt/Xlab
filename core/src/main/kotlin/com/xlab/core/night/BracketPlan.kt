package com.xlab.core.night

import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource

/** Exposure and ISO of one frame. */
data class Shot(val exposureNs: Long, val iso: Int) {
    val light get() = exposureNs.toDouble() * iso
}

/** Up to here a frame may be exposed longer than metered: it still freezes movement, and is one whole flicker of a lamp. */
private const val FREEZES_NS = 10_000_000L

/** The shutter while there is light enough. */
internal const val USUAL_NS = 33_333_333L

/**
 * The shutter in a dim room, where the usual one would need more than [DIM_ISO]. Half as much light again takes away a third of the
 * noise, and more than that of what is left in the shadows. Five or six whole flickers of a lamp, whether at 50 or 60 Hz.
 */
internal const val DIM_NS = 50_000_000L
private const val DIM_ISO = 4800

/** Whether a place is so dim that a longer shutter is worth it, from the light the camera measured, time times ISO. */
fun isDim(light: Double) = light / USUAL_NS > DIM_ISO

/** The shutter for people, who never hold quite still: two whole flickers of a lamp at 50 Hz, where 1/60 s would leave stripes. */
private const val PEOPLE_NS = 20_000_000L

/** So many times the light the sensor's highest ISO can make up for may be missing. It costs a fifth of the light at most. */
private const val MISSING = 1.25

/**
 * The longest shutter for a photo of people, from the [light] the camera measured, time times ISO. Null in the dark, where the picture
 * needs the light more. A face that moves is smeared for good, while a little more noise can be cleaned.
 */
fun shutterForPeople(light: Double, maxIso: Int): Long? = listOf(PEOPLE_NS, USUAL_NS).firstOrNull { light / it <= MISSING * maxIso }

/**
 * One short frame that keeps the highlights, then longer ones for the rest of the picture. This sensor loses its shadows
 * to readout noise, not to a lack of light, so one well filled frame is worth more there than many dark ones.
 *
 * @param frames one means a single frame as bright as metered, without a short one
 * @param stops how much darker than metered the short frame is
 * @param spare comes first and is this many stops darker still, for when the short one is not dark enough, see [needsDarker].
 * Left out when the sensor cannot expose that little
 * @param still whether the phone and the scene hold still, which allows [STILL_NS] in a dim place
 * @param longest no frame may take longer than this, see [shutterForPeople]
 */
fun planBracket(
    meteredNs: Long, meteredIso: Int, minIso: Int, maxIso: Int, minExposureNs: Long, frames: Int, stops: Float, spare: Float = 0f, still: Boolean = false,
    longest: Long? = null,
): List<Shot> {
    val metered = meteredNs.toDouble() * meteredIso
    fun shot(light: Double, exposureNs: Long) = Shot(exposureNs, Math.round(light / exposureNs).coerceIn(minIso.toLong(), maxIso.toLong()).toInt())
    val target = metered / Math.pow(2.0, stops.toDouble())
    // low ISO first, it holds more highlights; the exposure is shortened only once ISO is at its floor
    fun dark(light: Double) = shot(light, minOf(meteredNs, longest ?: USUAL_NS, (light / minIso).toLong()).coerceAtLeast(minExposureNs))
    val short = dark(target)
    val darker = dark(target / Math.pow(2.0, spare.toDouble()))
    val long = shot(metered, when {
        longest == null && isDim(metered) -> if (still) STILL_NS else DIM_NS
        else -> maxOf(meteredNs, minOf(2 * meteredNs, FREEZES_NS)).coerceIn(minExposureNs, longest ?: USUAL_NS)
    })
    // alone it has no darker frame beside it to keep the highlights, so it is never brighter than metered
    if (frames == 1) return listOf(if (long.light > 1.02 * metered) shot(metered, meteredNs) else long)
    // too dark for a frame that is much darker, so it does more good as one of the others
    if (short.light > 0.6 * long.light) return List(frames) { long }
    return listOf(darker).filter { it.light < 0.6 * short.light } + short + List(frames - 1) { long }
}

/** How much of a [frame] is too bright for the sensor. Looks at a few rows only. */
fun fullShare(frame: RawSource, m: RawMeta): Float {
    val row = ShortArray(frame.width)
    val step = maxOf(2, frame.height / 128 and 1.inv())
    // every row has green in it, which fills up first
    val offset = m.black.average().toFloat().let { it + FULL * (m.white - it) }
    var full = 0
    var seen = 0
    for (y in step / 2 until frame.height step step) {
        frame.row(y, row, 0)
        for (x in 0 until frame.width / 2 step 4) {
            seen++
            if (maxOf(row[2 * x].toInt() and 0xffff, row[2 * x + 1].toInt() and 0xffff) >= offset) full++
        }
    }
    return full / maxOf(seen, 1).toFloat()
}

private const val FULL = 0.95f

/**
 * Whether the spare frame should take the place of the short one, given how much of each is full. Either it saves a good part of that, or
 * enough of the picture to be seen: the roofs in a window are worth it even if the sky above them stays white.
 */
fun needsDarker(short: Float, spare: Float): Boolean = short > 0.005f && (spare < 0.7f * short || short - spare > WORTH)

/** Of the picture. A window often fills only two percent of it. The sun and its glare differ by less. */
private const val WORTH = 0.0033f

/**
 * Which of the two dark frames is not needed, or null when one of them got lost. [lights] says how much light each frame received,
 * [full] how much of it is too bright for the sensor. The merge then works on as many frames as without a spare.
 */
fun leftOut(lights: List<Double>, full: (frame: Int) -> Float): Int? {
    if (lights.size < 3) return null
    val (spare, short) = lights.indices.sortedBy { lights[it] }
    // the short one gets at most four times the spare's light, and the long ones more than five times the short one's
    if (lights[short] > 5 * lights[spare]) return null
    return if (needsDarker(full(short), full(spare))) short else spare
}

/** How the frames of a burst compare, from the exposures the camera reports. */
fun frameLights(shots: List<Shot>, noise: (frame: Int) -> Pair<Float, Float>): List<FrameLight> {
    val darkest = shots.minOf { it.light }
    return shots.mapIndexed { i, s -> noise(i).let { FrameLight((s.light / darkest).toFloat(), it.first, it.second) } }
}
