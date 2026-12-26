package com.xlab.core.camera

import com.xlab.core.face.Area
import com.xlab.core.night.Shot
import com.xlab.core.raw.Spot
import kotlin.math.abs

/** The place on the upright picture, 0 to 1 each, that focus and brightness are taken from. Null stands for the whole picture. */
data class Aim(val x: Float, val y: Float, val locked: Boolean)

sealed interface AimEvent {
    data class Tap(val x: Float, val y: Float) : AimEvent
    data class Hold(val x: Float, val y: Float) : AimEvent
    /** A few seconds have passed since the tap. */
    data object Timeout : AimEvent
    data object ModeChange : AimEvent
    data object Leave : AimEvent
}

/** A tap lasts a few seconds. A lock lasts until it is replaced, or the person does something else. */
fun Aim?.after(event: AimEvent): Aim? = when (event) {
    is AimEvent.Tap -> Aim(event.x, event.y, false)
    is AimEvent.Hold -> Aim(event.x, event.y, true)
    AimEvent.Timeout -> this?.takeIf { it.locked }
    AimEvent.ModeChange, AimEvent.Leave -> null
}

/**
 * Whether the camera has finished measuring, going by how much light (time times ISO) each preview picture since the request took.
 * This phone never says that it is still searching, and the first pictures still show the exposure from before.
 */
fun settled(light: List<Double>): Boolean {
    if (light.size < STEADY) return false
    val last = light.takeLast(STEADY)
    if (last.max() > 1.03 * last.min()) return false
    // nothing has moved yet: either it was right from the start, or the camera has not begun
    val moved = light.max() > 1.03 * light.min()
    return light.size >= if (moved) 12 else 30
}

/** So many pictures in a row have to agree. */
private const val STEADY = 6

/** How much [light] the photo is to be made for, and the place that has to come out well lit, if any. */
data class Metering(val light: Shot, val spot: Spot?)

/**
 * The reading that counts as the one before a tap: the one of [now], or the [older] one, taken [age] ms ago, if the last tap ended only
 * [sinceTap] ms ago. The camera may still show the brightness of that place then.
 */
fun <T> readingBeforeTap(now: T?, older: T?, sinceTap: Long?, age: Long): T? =
    if (older != null && sinceTap != null && sinceTap < LETS_GO && age <= TOO_OLD) older else now

/** So long the camera may take to let go of what was tapped, in milliseconds. */
private const val LETS_GO = 2_000L

/** After this many milliseconds a reading says nothing about the place any more. */
const val TOO_OLD = 10_000L

/**
 * The reading a photo is planned by after a tap. The camera then looks at that one place only, so something black makes it ask for
 * several times the light and the whole room glares. A tap mostly means focus: it never asks for more light than there was [before] it.
 * Less is fine, that keeps a sky or a lamp. What was tapped comes up a little when the photo is developed.
 */
fun readingFor(now: Shot, before: Shot?): Shot = if (before != null && before.light < now.light) before else now

/**
 * After a tap the camera reads that one place and takes skin for grey, which washes out a face and the room around it. Xlab knows
 * how light a face has to be, so a tap on one only focuses: the reading from [before] it counts, not the one of [now].
 */
fun meteringFor(now: Shot, before: Shot?, spot: Spot?, face: Area?): Metering =
    if (spot != null && face != null && spot.isOn(face)) Metering(before ?: now, null) else Metering(now, spot)

/** [face] is only the skin in the middle. Forehead, ears and chin belong to it too, and a finger is not that exact. */
private fun Spot.isOn(face: Area): Boolean {
    val across = (face.right - face.left) / 3 + 0.02f
    val along = (face.bottom - face.top) / 3 + 0.02f
    return x in face.left - across..face.right + across && y in face.top - along..face.bottom + along
}

/**
 * Whether to believe where the lens stopped after a tap. All distances are in diopters, one divided by meters: [before] the tap, and
 * in an [earlier] try. In a dim room the camera sometimes stops far too near and calls that sharp.
 */
fun trusted(failed: Boolean, distance: Float?, before: Float?, earlier: Float?): Boolean = when {
    failed -> false
    distance == null || before == null -> true
    abs(distance - before) <= 1f -> true
    else -> earlier != null && abs(distance - earlier) <= 0.5f
}
