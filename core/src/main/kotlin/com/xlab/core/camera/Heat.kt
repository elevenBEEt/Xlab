package com.xlab.core.camera

/**
 * How hot the phone is, and how gently photos are worked on because of it. Heat never changes a photo: it always gets
 * all its frames and its full size, and only the work on it slows down.
 *
 * @param threads how many threads the work may use, 0 for all
 * @param gentle keeps the work on the processor's economical cores, which make far less heat for the same work
 */
enum class Heat(val threads: Int, val gentle: Boolean) {
    FINE(0, false),
    HOT(6, true),
    VERY_HOT(3, true),
}

/**
 * @param status Android's own scale: 0 none, 1 light, 2 moderate, 3 severe, 4 critical
 * @param used share of the heat allowance in use, 1 is where Android calls it severe, or NaN
 * @param batteryC battery temperature or NaN. Not every phone reports the other two properly.
 * @param before the last answer: the phone must cool down a little further before it counts as fine again
 */
fun heatFor(status: Int, used: Float, batteryC: Float, before: Heat = Heat.FINE): Heat = when {
    status >= 4 || batteryC >= if (before == Heat.VERY_HOT) 47f else 48f -> Heat.VERY_HOT
    status >= 3 || used >= 1f || batteryC >= 45f -> Heat.HOT
    before != Heat.FINE && (used >= 0.95f || batteryC >= 44f) -> Heat.HOT
    else -> Heat.FINE
}
