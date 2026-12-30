package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoPathTest {
    @Test fun normalAndRawKeepThePhonesOwnPicture() {
        assertTrue(keepsThePhonesPicture("photo"))
        assertTrue(keepsThePhonesPicture("raw"))
        assertFalse(keepsThePhonesPicture("hdr"))
        assertFalse(keepsThePhonesPicture("night"))
        assertFalse(keepsThePhonesPicture("manual"))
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
