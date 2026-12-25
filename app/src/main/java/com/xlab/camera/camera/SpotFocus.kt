package com.xlab.camera.camera

import com.xlab.core.camera.trusted

/** Where the lens stopped, in diopters, and whether the camera says that it [failed] to get it sharp there. */
data class Sharpness(val failed: Boolean, val distance: Float?)

/** What came of a tap. */
enum class Found {
    SHARP,

    /** The camera had better focus by itself. */
    NOTHING,

    /** Not to be believed, but a photo came first. It has to be looked at again after that. */
    CUT_OFF,
}

/**
 * Focuses with [attempt], once more when the answer is not to be believed, see [trusted]. [before] is where the lens stood.
 * Once a [photo] waits or is taken the lens has to rest, sharp or not: starting again would blur it for certain.
 */
suspend fun focusOnce(before: Float?, photo: () -> Boolean, attempt: suspend () -> Sharpness?): Found {
    var earlier: Float? = null
    repeat(2) {
        val answer = attempt() ?: return Found.SHARP
        if (trusted(answer.failed, answer.distance, before, earlier)) return Found.SHARP
        if (photo()) return Found.CUT_OFF
        earlier = answer.distance
    }
    return Found.NOTHING
}
