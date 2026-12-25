package com.xlab.camera

import com.xlab.camera.ui.Cue
import com.xlab.camera.ui.signalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Someone who cannot see the screen has to know when to hold still and when it is over. */
class CueTest {
    private val heard = mutableListOf<Any>()

    private fun take(block: suspend () -> Unit) = runBlocking { runCatching { signalled({ heard += it }) { block() } } }

    @Test fun saysWhenToHoldStillAndWhenItIsOver() {
        assertTrue(take { delay(5); heard += "all frames are in" }.isSuccess)
        assertEquals(listOf(Cue.START, "all frames are in", Cue.DONE), heard)
    }

    @Test fun aFailedPhotoNeverSoundsLikeATakenOne() {
        assertTrue(take { error("no camera") }.isFailure)
        assertEquals(listOf<Any>(Cue.START, Cue.FAILED), heard)
    }

    @Test fun aCameraThatDoesNotAnswerIsAFailureToo() {
        assertTrue(take { withTimeout(5) { delay(5_000) } }.isFailure)
        assertEquals(listOf<Any>(Cue.START, Cue.FAILED), heard)
    }

    @Test fun leavingTheAppMakesNoSound() {
        assertTrue(take { throw CancellationException("left") }.isFailure)
        assertEquals(listOf<Any>(Cue.START), heard)
    }
}
