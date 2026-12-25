package com.xlab.core.camera

/** How much work a photo may be. */
enum class Effort { FULL, LESS, LEAST }

/**
 * @param heatStatus Android's own scale: 0 none, 1 light, 2 moderate, 3 severe
 * @param heatUsed share of the heat allowance in use, 1 is where the phone is slowed down hard, or NaN
 * @param batteryC battery temperature or NaN. Not every phone reports the other two properly.
 */
fun effortFor(heatStatus: Int, heatUsed: Float, batteryC: Float, lowMemory: Boolean): Effort = when {
    heatStatus >= 3 || batteryC >= 45f -> Effort.LEAST
    heatStatus >= 2 || heatUsed >= 0.85f || batteryC >= 41f || lowMemory -> Effort.LESS
    else -> Effort.FULL
}
