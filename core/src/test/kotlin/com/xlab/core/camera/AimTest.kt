package com.xlab.core.camera

import com.xlab.core.face.Area
import com.xlab.core.night.Shot
import com.xlab.core.raw.Spot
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

    private val face = Area(0.4f, 0.4f, 0.52f, 0.56f)
    private val room = Shot(50_000_000, 3200)
    private val onSkin = Shot(50_000_000, 6400)

    @Test fun aTapOnAFaceIsLitAsIfNobodyHadTapped() {
        for ((x, y) in listOf(0.46f to 0.48f, 0.41f to 0.55f, 0.37f to 0.36f)) // cheek, jaw and hairline
            assertEquals("$x $y", Metering(room, null), meteringFor(onSkin, room, Spot(x, y), face))
        // nothing is known from before, right after the app was opened
        assertEquals(Metering(onSkin, null), meteringFor(onSkin, null, Spot(0.46f, 0.48f), face))
    }

    @Test fun aTapOnAnythingElseCountsAsBefore() {
        for (s in listOf(Spot(0.46f, 0.75f), Spot(0.9f, 0.48f), Spot(0.46f, 0.1f))) assertEquals("$s", Metering(onSkin, s), meteringFor(onSkin, room, s, face))
        assertEquals(Metering(onSkin, Spot(0.46f, 0.48f)), meteringFor(onSkin, room, Spot(0.46f, 0.48f), null))
        // without a tap the reading is that of now, whatever there was before
        assertEquals(Metering(onSkin, null), meteringFor(onSkin, room, null, face))
    }

    @Test fun aTapOnSomethingDarkAsksForNoMoreLightThanBefore() {
        assertEquals(room, readingFor(onSkin, room))
        // something bright, like a window, still counts, and so does the tap when nothing is known from before
        assertEquals(room, readingFor(room, onSkin))
        assertEquals(onSkin, readingFor(onSkin, null))
        // less light does not have to mean a lower ISO
        val short = Shot(10_000_000, 4000)
        assertEquals(short, readingFor(Shot(40_000_000, 2000), short))
    }

    @Test fun aFocusThatFailedOrSurprisesIsTriedAgain() {
        assertTrue(trusted(failed = false, distance = 1.9f, before = 1.6f, earlier = null))
        assertTrue("nothing to compare with", trusted(failed = false, distance = 3.8f, before = null, earlier = null))
        assertFalse("the camera says itself that it is not sharp", trusted(failed = true, distance = 1.6f, before = 1.6f, earlier = null))
        assertFalse("and again", trusted(failed = true, distance = 1.6f, before = 1.6f, earlier = 1.6f))
        // a face half a meter away was once locked at 26 cm
        assertFalse(trusted(failed = false, distance = 3.8f, before = 1.7f, earlier = null))
        assertFalse(trusted(failed = false, distance = 1.7f, before = 5f, earlier = 3.8f))
        assertTrue("a flower close by gives the same answer twice", trusted(failed = false, distance = 3.7f, before = 1.7f, earlier = 3.8f))
        assertTrue("the second try found what was sharp before", trusted(failed = false, distance = 1.8f, before = 1.7f, earlier = 3.8f))
    }

    /** The camera needs a moment to let go of a dark place. Whoever taps again within it must not make the room glare. */
    @Test fun aTapRightAfterAnotherKeepsTheReadingFromBeforeBoth() {
        assertEquals("first", readingBeforeTap("now", "first", sinceTap = 500, age = 5_500))
        assertEquals("now", readingBeforeTap("now", "first", sinceTap = 2_500, age = 7_500))
        assertEquals("nobody tapped yet", "now", readingBeforeTap("now", null, sinceTap = null, age = 0))
        assertEquals("nothing older is known", "now", readingBeforeTap("now", null, sinceTap = 500, age = 0))
        assertEquals("too old to tell of this place", "now", readingBeforeTap("now", "first", sinceTap = 500, age = 11_000))
        assertEquals("the camera tells nothing now", "first", readingBeforeTap(null, "first", sinceTap = 500, age = 5_500))
    }
}
