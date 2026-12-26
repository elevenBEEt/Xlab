package com.xlab.core.camera

/**
 * How long a photo waited before the camera was measured, in milliseconds: until the camera was free ([busyMs]), for the lens [tapMs] after
 * a tap, for the camera's own focusing ([ownMs]) and for a second try [faceMs] on a face. [state] is Android's number for the focus at
 * the end, and [cut] tells that the time was up before the camera was done.
 */
data class FocusWait(val busyMs: Long = 0, val tapMs: Long = 0, val ownMs: Long = 0, val faceMs: Long = 0, val state: Int? = null, val cut: Boolean = false) {
    override fun toString(): String {
        val total = busyMs + tapMs + ownMs + faceMs
        if (total < A_LOOK && !cut) return "$total ms, " + when (state) {
            in SHARP -> "was sharp already"
            in BLURRED -> "was not sharp and not looking"
            else -> "was not looking"
        }
        val parts = listOf("for the camera" to busyMs, "after a tap" to tapMs, "by itself" to ownMs, "on a face" to faceMs).filter { it.second >= A_LOOK }
        val end = when {
            cut -> "the time was up"
            state in SHARP -> "it was sharp"
            state in BLURRED -> "the camera gave up"
            else -> "the camera stopped looking"
        }
        return "$total ms, ${parts.joinToString("") { (what, ms) -> "$what $ms ms, " }}until $end"
    }

    private companion object {
        /** Shorter than this nothing was waited for: live pictures are 33 ms apart. */
        const val A_LOOK = 5L

        /** PASSIVE_FOCUSED and FOCUSED_LOCKED. */
        val SHARP = setOf(2, 4)

        /** NOT_FOCUSED_LOCKED and PASSIVE_UNFOCUSED. */
        val BLURRED = setOf(5, 6)
    }
}
