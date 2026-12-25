package com.xlab.core.save

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoNamesTest {
    private val shot = "XLAB_20261224_230509_555"

    @Test fun everyFileOfAShotIsRecognised() {
        for (name in listOf("$shot.jpg", "${shot}_velvia.jpg", "${shot}_velvia (1).jpg", "$shot.dng", "${shot}_HDR_Fuji-Velvia.jpg")) assertEquals(shot, shotOf(name))
        assertNull(shotOf("1798126252030_a_phone.jpg"))
    }

    @Test fun nameSaysHowThePhotoWasTakenAndWhichLookItHas() {
        assertEquals("${shot}_HDR_Fuji-Classic-Neg", photoName(shot, "HDR", "Fuji Classic Neg"))
        assertEquals("${shot}_Photo_Original", photoName(shot, "Photo", "Original"))
    }

    @Test fun ownLookNamesCannotBreakAFileName() {
        assertEquals("${shot}_Photo_a-b-c", photoName(shot, "Photo", "  a/b: c? "))
        assertEquals("${shot}_Photo_Café", photoName(shot, "Photo", "Café"))
        assertEquals("${shot}_Photo_Look", photoName(shot, "Photo", "///"))
        assertEquals(40, photoName(shot, "Photo", "x".repeat(300)).substringAfter("Photo_").length)
    }

    @Test fun copiesRememberHowThePhotoWasTaken() {
        assertEquals("Night", kindOf("${shot}_Night_Original.jpg"))
        // photos from before version 0.5 do not say
        assertEquals("Photo", kindOf("$shot.jpg"))
        assertEquals("Photo", kindOf("${shot}_velvia.jpg"))
    }
}
