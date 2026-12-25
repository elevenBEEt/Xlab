package com.xlab.camera

import com.xlab.camera.camera.Sharpness
import com.xlab.camera.camera.focusOnce
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What happens after a tap, with a pretend lens that gives these answers one after the other. */
class SpotFocusTest {
    private var tries = 0

    private fun found(vararg answers: Sharpness?, before: Float? = 1.7f, photo: () -> Boolean = { false }) =
        runBlocking { focusOnce(before, photo) { answers[tries++] } }

    @Test fun aGoodAnswerIsTakenAtOnce() {
        assertTrue(found(Sharpness(false, 1.8f)))
        assertEquals(1, tries)
    }

    @Test fun aSurprisingOneIsTriedOnceMore() {
        assertTrue(found(Sharpness(false, 3.8f), Sharpness(false, 3.7f)))
        assertEquals(2, tries)
    }

    @Test fun twoBadOnesLeaveItToTheCamera() {
        assertFalse(found(Sharpness(true, 3.8f), Sharpness(true, 3.8f)))
        assertEquals(2, tries)
    }

    @Test fun aCameraThatSaysNothingIsLeftAlone() {
        assertTrue(found(null))
        assertEquals(1, tries)
    }

    @Test fun theLensNeverStartsAgainWhileAPhotoIsTaken() {
        // the shutter was pressed during the first try
        assertTrue(found(Sharpness(false, 3.8f), photo = { tries >= 1 }))
        assertEquals(1, tries)
        // and during the second: no switch to focusing by itself either
        tries = 0
        assertTrue(found(Sharpness(true, 3.8f), Sharpness(true, 3.8f), photo = { tries >= 2 }))
        assertEquals(2, tries)
    }
}
