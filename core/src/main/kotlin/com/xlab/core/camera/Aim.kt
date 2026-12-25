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
