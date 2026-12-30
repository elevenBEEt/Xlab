package com.xlab.core.camera

import com.xlab.core.night.Shot
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/** What the person set by hand. Null is left to the camera. */
data class Manual(
    val exposureNs: Long? = null,
    val iso: Int? = null,
    /** One of Android's white balance modes. */
    val whiteBalance: Int? = null,
    /** In diopters, one over the distance in meters: 0 is far away. */
    val focus: Float? = null,
    /** One sensor frame, and nothing merged. */
    val oneFrame: Boolean = false,
) {
    /** The photo is then exactly as bright as this makes it. */
    val fixesBrightness get() = exposureNs != null || iso != null
}

/** What the sensor can do. */
data class Limits(val minIso: Int, val maxIso: Int, val minNs: Long, val maxNs: Long) {
    /** The nearest possible frame. */
    fun fit(exposureNs: Double, iso: Double) =
        Shot(Math.round(exposureNs).coerceIn(minNs, maxNs), Math.round(iso).coerceIn(minIso.toLong(), maxIso.toLong()).toInt())
}

/** Nobody holds a phone still for several frames longer than this. */
private const val LONGEST_IN_A_BURST = 125_000_000L

/** The same frame, this many stops brighter. The time stays as long as the ISO can do it, or movement would look different. */
fun Shot.brighter(stops: Float, limits: Limits): Shot {
    if (stops == 0f) return this
    val wanted = light * 2.0.pow(stops.toDouble())
    val iso = (wanted / exposureNs).coerceIn(limits.minIso.toDouble(), limits.maxIso.toDouble())
    return limits.fit(minOf(exposureNs.toDouble(), wanted / iso), iso)
}

/** At least fifteen pictures a second, or the preview turns into a slide show. */
private const val PREVIEW_NS = 66_666_667L

/** How much darker the frame is that keeps the highlights: two stops. */
private const val DARKER = 4.0

/** The frames for a photo with shutter time or ISO set by hand. What is left on automatic makes up for the other as the meter says. */
fun planManual(m: Manual, meteredNs: Long, meteredIso: Int, limits: Limits): List<Shot> {
    val metered = meteredNs.toDouble() * meteredIso
    val ns = m.exposureNs?.coerceIn(limits.minNs, limits.maxNs)?.toDouble()
    val iso = m.iso?.coerceIn(limits.minIso, limits.maxIso)?.toDouble()
    val main = when {
        ns != null -> limits.fit(ns, iso ?: (metered / ns))
        iso != null -> limits.fit(metered / iso, iso)
        else -> limits.fit(meteredNs.toDouble(), meteredIso.toDouble())
    }
    if (m.oneFrame || main.exposureNs > LONGEST_IN_A_BURST) return listOf(main)
    // lower ISO first, so that movement looks the same in every frame
    val low = maxOf(main.iso / DARKER, limits.minIso.toDouble())
    val dark = limits.fit(main.light / DARKER / low, low)
    val dim = main.iso >= 800 && main.exposureNs <= PREVIEW_NS
    return listOf(dark) + List(if (dim) 4 else 2) { main }
}

/** The same brightness for the live picture, with a time short enough to stay fluent. */
fun previewShot(shot: Shot, limits: Limits): Shot =
    if (shot.exposureNs <= PREVIEW_NS) shot else limits.fit(PREVIEW_NS.toDouble(), shot.light / PREVIEW_NS)

private val times = longArrayOf(
    125_000, 250_000, 500_000, 1_000_000, 2_000_000, 4_000_000, 8_000_000, 16_666_667, 33_333_333, 66_666_667, 125_000_000, 250_000_000, 500_000_000,
    1_000_000_000, 2_000_000_000, 4_000_000_000, 8_000_000_000, 15_000_000_000, 30_000_000_000,
)

/** Shutter times one stop apart, as far as the sensor goes. */
fun shutterSteps(limits: Limits): List<Long> = times.filter { it in limits.minNs..limits.maxNs }

fun isoSteps(limits: Limits): List<Int> =
    generateSequence(limits.minIso) { it * 2 }.takeWhile { it < limits.maxIso }.toList() + limits.maxIso

fun shutterText(ns: Long): String {
    val s = ns / 1e9
    return if (s < 0.4) "1/${(1 / s).roundToInt()}" else if (abs(s - s.roundToInt()) < 0.05) "${s.roundToInt()} s" else "${(s * 10).roundToInt() / 10.0} s"
}
