package com.xlab.core.camera

import kotlin.math.atan2
import kotlin.math.hypot

/** Works out how the phone is held from the pull of gravity. */
class PhoneTilt {
    private var x = 0f
    private var y = 0f
    private var z = 0f

    /** Clockwise turn from upright, in quarter turns. Keeps its last value when the phone lies flat. */
    var degrees = 0
        private set

    /** Clockwise lean from the nearest quarter turn, or null when lying flat. */
    var lean: Float? = null
        private set

    fun update(ax: Float, ay: Float, az: Float) {
        x += (ax - x) * 0.25f
        y += (ay - y) * 0.25f
        z += (az - z) * 0.25f
        if (hypot(x, y) < 3f) {
            lean = null
            return
        }
        val angle = (Math.toDegrees(atan2(-x, y).toDouble()).toFloat() + 360f) % 360f
        // past 45 degrees by a margin before switching, so it does not flicker
        val away = (angle - degrees + 540f) % 360f - 180f
        if (away > 52f || away < -52f) degrees = Math.round(angle / 90f) % 4 * 90
        lean = (angle - degrees + 540f) % 360f - 180f
    }
}
