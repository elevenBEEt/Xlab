package com.xlab.core.camera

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
