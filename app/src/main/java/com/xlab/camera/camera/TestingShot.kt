package com.xlab.camera.camera

/** What the last HDR spare decided about the short frame. */
enum class ShortFrame { NONE, KEPT, REPLACED, LOST }

/** Last shot facts kept only while test mode is on. */
data class TestingShot(
    val short: ShortFrame = ShortFrame.NONE,
    val noiseS: Float? = null,
    val noiseO: Float? = null,
    val iso: Int? = null,
)

/** Which of the two dark HDR frames was kept, from [com.xlab.core.night.leftOut]. */
fun shortFrameOf(drop: Int?, lights: List<Double>): ShortFrame {
    if (lights.size < 3) return ShortFrame.NONE
    if (drop == null) return ShortFrame.LOST
    val short = lights.indices.sortedBy { lights[it] }.getOrNull(1) ?: return ShortFrame.NONE
    return if (drop == short) ShortFrame.REPLACED else ShortFrame.KEPT
}
