package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a photo's note says about the wait for the focus. The numbers are Android's own for the state of the focus. */
class FocusWaitTest {
    @Test fun aCameraThatIsReadyCostsNothing() {
        assertEquals("0 ms, was sharp already", FocusWait(state = 2).toString())
        assertEquals("0 ms, was sharp already", FocusWait(state = 4).toString())
        assertEquals("0 ms, was not sharp and not looking", FocusWait(state = 6).toString())
        assertEquals("0 ms, was not looking", FocusWait(state = 0).toString())
    }

    @Test fun aWaitTellsWhatEndedIt() {
        assertEquals("230 ms, by itself 230 ms, until it was sharp", FocusWait(ownMs = 230, state = 2).toString())
        assertEquals("310 ms, by itself 310 ms, until the camera gave up", FocusWait(ownMs = 310, state = 6).toString())
        assertEquals("700 ms, by itself 700 ms, until the time was up", FocusWait(ownMs = 700, state = 1, cut = true).toString())
    }

    /** The lens can be sharp in the very picture after the last one that was waited for. The time was up all the same. */
    @Test fun theTimeLimitCountsEvenIfTheStateSaysSharp() {
        assertEquals("700 ms, by itself 700 ms, until the time was up", FocusWait(ownMs = 700, state = 2, cut = true).toString())
    }

    @Test fun eachPartIsNamed() {
        assertEquals(
            "2090 ms, for the camera 40 ms, after a tap 650 ms, on a face 1400 ms, until it was sharp",
            FocusWait(busyMs = 40, tapMs = 650, faceMs = 1400, state = 4).toString(),
        )
    }

    /** Taking a look without waiting takes a moment too, but that is no wait. */
    @Test fun aMillisecondOrTwoIsNoWait() = assertEquals("2 ms, was sharp already", FocusWait(ownMs = 2, state = 2).toString())
}
