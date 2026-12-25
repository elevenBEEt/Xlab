package com.xlab.camera.camera

import com.xlab.core.camera.trusted

/** Where the lens stopped, in diopters, and whether the camera says that it [failed] to get it sharp there. */
data class Sharpness(val failed: Boolean, val distance: Float?)

/**
 * Focuses with [attempt], once more when the answer is not to be believed, see [trusted]. [before] is where the lens stood.
 * Returns false if the camera had better focus by itself. Once a [photo] waits or is taken the lens has to rest, sharp or not:
 * starting again would blur it for certain.
 */
suspend fun focusOnce(before: Float?, photo: () -> Boolean, attempt: suspend () -> Sharpness?): Boolean {
    var earlier: Float? = null
    repeat(2) {
        val answer = attempt() ?: return true
        if (photo() || trusted(answer.failed, answer.distance, before, earlier)) return true
        earlier = answer.distance
    }
    return false
}
