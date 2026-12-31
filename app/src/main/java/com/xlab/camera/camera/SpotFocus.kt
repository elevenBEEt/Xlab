package com.xlab.camera.camera

import com.xlab.core.camera.Compared
import com.xlab.core.camera.FAR
import com.xlab.core.camera.misses
import com.xlab.core.camera.trusted

/** Where the lens stopped, in diopters, and whether the camera says that it [failed] to get it sharp there. */
data class Sharpness(val failed: Boolean, val distance: Float?)

/** Whether the lens may stay where it stopped for a face that is [near] by its size. Without an [answer] nobody knows. */
fun hits(answer: Sharpness?, near: Float): Boolean = answer != null && !answer.failed && !misses(answer.distance, near)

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

/** What [look] found. When it found nothing, failed or was stopped, [leave] gives the lens free. */
suspend fun <T : Any> foundOrLeft(leave: suspend () -> Unit, look: suspend () -> T?): T? {
    var seen: T? = null
    try {
        seen = look()
        return seen
    } finally {
        if (seen == null) leave()
    }
}

/**
 * Leaves the lens far away when that is sharper, and else where it was, [near]. [move] ends once the lens rests, [take] takes a frame and
 * [compare] looks at the one from near and the one from far. The first one too is taken with the lens held, or it could start to look in between.
 */
suspend fun <T : AutoCloseable> farWhenSharper(near: Float, move: suspend (Float) -> Unit, take: suspend () -> T, compare: suspend (T, T) -> Compared): Compared {
    move(near)
    val seen = take().use { a ->
        move(FAR)
        take().use { b -> compare(a, b) }
    }
    if (!seen.far) move(near)
    return seen
}

/** What becomes of a tapped place while photos are taken. The camera says what happens, this remembers what is still to do. */
class TapFocus {
    /** The shutter was pressed, so the lens must not start again. */
    @Volatile var photoWaits = false
        private set

    /** Where the lens was before the tap. */
    @Volatile var stoodAt: Float? = null
        private set
    @Volatile private var cutOff = false

    /** Someone tapped, or a tap ended. What was before no longer matters. */
    @Synchronized fun tapped(lens: Float?) {
        photoWaits = false
        cutOff = false
        stoodAt = lens
    }

    @Synchronized fun photoStarts() {
        photoWaits = true
    }

    @Synchronized fun came(of: Found) {
        cutOff = of == Found.CUT_OFF
    }

    /** The photo is taken or given up. */
    @Synchronized fun photoEnds() {
        photoWaits = false
    }

    /** Whether to look for the tapped place again. Says so only once. */
    @Synchronized fun takeUnfinished(): Boolean = (cutOff && !photoWaits).also { if (it) cutOff = false }
}

/**
 * After an order to the lens, the pictures that were on their way already still tell of the time before. Pictures are counted here, while
 * [carried] gets the camera's own number for the one with the order.
 */
class FocusNews {
    @Volatile private var carrier = 0L
    @Volatile private var atLatest = 0L

    fun ordered(pictures: Long) {
        carrier = Long.MAX_VALUE
        // in case the camera never answers
        atLatest = pictures + 15
    }

    fun carried(number: Long) {
        carrier = number
    }

    /** Whether picture [number], the [pictures]th, tells of the time after the order. */
    fun isNew(pictures: Long, number: Long?): Boolean = pictures >= atLatest || number != null && carrier != Long.MAX_VALUE && number > carrier + 2
}
