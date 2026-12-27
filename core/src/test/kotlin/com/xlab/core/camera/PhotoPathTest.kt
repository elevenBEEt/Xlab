package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoPathTest {
    private fun why(
        detail: String = "full",
        lowMemory: Boolean = false,
        hasRaw: Boolean = true,
        hasRoom: Boolean = true,
        wantsFlash: Boolean = false,
        measured: Boolean = true,
    ) = fastPhotoWhy(detail, lowMemory, hasRaw, hasRoom, wantsFlash, measured)

    @Test fun aNormalPhotoKeepsTheSensorBurst() {
        assertNull(why())
        assertNull(why(detail = "full"))
        // anything other than the Fast setting stays on the full path when the rest is fine
        assertNull(why(detail = "Full 12 MP"))
        assertNull(why(detail = ""))
    }

    @Test fun eachReasonForFastEightMpIsTold() {
        assertEquals("chosen in the settings", why(detail = "fast"))
        assertEquals("the phone is low on memory", why(lowMemory = true))
        assertEquals("no room for sensor frames", why(hasRaw = false))
        assertEquals("no room for sensor frames", why(hasRoom = false))
        assertEquals("no room for sensor frames", why(hasRaw = false, hasRoom = false))
        assertEquals("flash", why(wantsFlash = true))
        assertEquals("nothing measured yet", why(measured = false))
    }

    @Test fun theFirstReasonWins() {
        assertEquals("chosen in the settings", why(detail = "fast", lowMemory = true, hasRaw = false, hasRoom = false, wantsFlash = true, measured = false))
        assertEquals("the phone is low on memory", why(lowMemory = true, hasRaw = false, wantsFlash = true, measured = false))
        assertEquals("no room for sensor frames", why(hasRaw = false, wantsFlash = true, measured = false))
        assertEquals("no room for sensor frames", why(hasRoom = false, wantsFlash = true, measured = false))
        assertEquals("flash", why(wantsFlash = true, measured = false))
    }

    @Test fun aNormalPhotoTakesThreeFramesOrFiveInTheDark() {
        assertEquals(3, PHOTO_FRAMES)
        assertEquals(2, DARK_FRAMES)
        assertEquals(800, DARK_ISO)
        assertEquals(3, photoFrames(50))
        assertEquals(3, photoFrames(100))
        assertEquals(3, photoFrames(400))
        assertEquals(3, photoFrames(799))
        assertEquals(5, photoFrames(800))
        assertEquals(5, photoFrames(801))
        assertEquals(5, photoFrames(1600))
        assertEquals(5, photoFrames(6400))
    }

    @Test fun roomIsReservedForTheDarkFramesEvenInGoodLight() {
        assertEquals(5, photoRawSlots())
        assertEquals(PHOTO_FRAMES + DARK_FRAMES, photoRawSlots())
        // good light still takes three frames, but Fast 8 MP asks whether five RAW slots are free
        assertEquals(3, photoFrames(100))
        assertTrue(photoRawSlots() > photoFrames(100))
        assertEquals(photoRawSlots(), photoFrames(800))
    }

    @Test fun flashFiresWhenOnOrWhenAutoAsksForIt() {
        assertTrue(wantsFlash("on", flashRequired = false))
        assertTrue(wantsFlash("on", flashRequired = true))
        assertTrue(wantsFlash("auto", flashRequired = true))
        assertFalse(wantsFlash("auto", flashRequired = false))
        assertFalse(wantsFlash("off", flashRequired = true))
        assertFalse(wantsFlash("off", flashRequired = false))
        assertFalse(wantsFlash("", flashRequired = true))
        assertFalse(wantsFlash("torch", flashRequired = true))
    }

    @Test fun isoBoundariesDoNotMove() {
        for (iso in 1..799) assertEquals("ISO $iso", 3, photoFrames(iso))
        for (iso in 800..6400) assertEquals("ISO $iso", 5, photoFrames(iso))
        // ISO 0 and below are not metered values, but the same rule still holds
        assertEquals(3, photoFrames(0))
        assertEquals(3, photoFrames(-1))
    }
}
