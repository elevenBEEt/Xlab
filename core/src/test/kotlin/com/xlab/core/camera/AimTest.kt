package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AimTest {
    private val none: Aim? = null

    @Test fun aTapEndsByItselfAndAHoldDoesNot() {
        val tapped = none.after(AimEvent.Tap(0.2f, 0.3f))
        assertEquals(Aim(0.2f, 0.3f, false), tapped)
        assertNull(tapped.after(AimEvent.Timeout))
        val held = none.after(AimEvent.Hold(0.2f, 0.3f))
        assertEquals(Aim(0.2f, 0.3f, true), held)
        assertEquals(held, held.after(AimEvent.Timeout))
    }

    @Test fun nothingStaysLockedByAccident() {
        val held = Aim(0.5f, 0.5f, true)
        assertNull(held.after(AimEvent.ModeChange))
        assertNull(held.after(AimEvent.Leave))
        assertEquals(Aim(0.1f, 0.1f, false), held.after(AimEvent.Tap(0.1f, 0.1f)))
        assertEquals(Aim(0.1f, 0.1f, true), held.after(AimEvent.Hold(0.1f, 0.1f)))
    }

    /** What the preview reports after a hold: the old exposure for a while, then on the way, then the new one. */
    private fun frames(old: Int, moving: Int, stays: Int, from: Double = 4.2, to: Double = 35.9) =
        List(old) { from } + List(moving) { from + (to - from) * (it + 1) / (moving + 1) } + List(stays) { to }

    @Test fun aLockWaitsUntilTheBrightnessHasSettled() {
        // the first pictures still show the exposure from before the hold. Taking that one made five photos three stops too dark
        for (n in 1..20) assertFalse("old exposure, $n", settled(frames(n, 0, 0)))
        for (n in 1..10) assertFalse("on its way, $n", settled(frames(5, n, 0)))
        assertFalse(settled(frames(5, 10, 3)))
        assertTrue(settled(frames(5, 10, 6)))
        // a short rest right after it began to move is not the end of it
        for (n in 6..9) assertFalse("rests after a jump, $n", settled(frames(2, 0, n)))
        // the last bit of flicker does not matter
        assertTrue(settled(frames(5, 10, 0) + listOf(35.9, 36.2, 35.7, 35.9, 36.1, 35.8)))
    }

    @Test fun aLockOnABrightnessThatWasRightIsNotKeptWaitingForever() = assertTrue(settled(frames(30, 0, 0)))
}
