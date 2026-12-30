package com.xlab.core.save

import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import com.xlab.core.look.Look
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

    @Test fun labelComesFromTheName() {
        assertEquals("HDR" to "Fuji Classic Neg", labelOf("${shot}_HDR_Fuji-Classic-Neg.jpg"))
        assertEquals("Night" to "Neutral", labelOf("${shot}_Night_Neutral (1).jpg"))
        // older photos do not say, and a wrong label is worse than none
        assertNull(labelOf("$shot.jpg"))
        assertNull(labelOf("${shot}_velvia.jpg"))
    }

    @Test fun copiesRememberHowThePhotoWasTaken() {
        assertEquals("Night", kindOf("${shot}_Night_Original.jpg"))
        // photos from before version 0.5 do not say
        assertEquals("Photo", kindOf("$shot.jpg"))
        assertEquals("Photo", kindOf("${shot}_velvia.jpg"))
    }

    @Test fun theNameSaysHowAPhotoCameToItsColors() {
        val shot = "XLAB_20261225_064056_123"
        // the camera chip's own picture, since the camera has a choice of kinds
        assertFalse(wasDeveloped("${shot}_Photo_Normal.jpg"))
        assertFalse(wasDeveloped("${shot}_Photo_Normal (1).jpg"))
        for (name in listOf("${shot}_Photo_Neutral.jpg", "${shot}_Photo_Fuji-Velvia.jpg", "${shot}_HDR_Neutral.jpg", "${shot}_HDR_Normal.jpg", "$shot.jpg")) assertTrue(name, wasDeveloped(name))
        val looks = listOf(Look("neutral", "Neutral"), Look("velvia", "Velvia", "Fuji"), Look("mine-1", "My Gold & more", "Mine"))
        assertEquals("velvia", filmOf("${shot}_Photo_Fuji-Velvia.jpg", looks)?.id)
        assertEquals("velvia", filmOf("${shot}_Night_Fuji-Velvia (2).jpg", looks)?.id)
        assertEquals("mine-1", filmOf(photoName(shot, "HDR", "Mine My Gold & more") + ".jpg", looks)?.id)
        for (label in listOf("Neutral", "Normal", "Edited", "Kodak-Gone")) assertNull(label, filmOf("${shot}_Photo_$label.jpg", looks))
    }
}
