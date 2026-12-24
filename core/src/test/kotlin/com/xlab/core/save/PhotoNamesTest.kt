package com.xlab.core.save

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoNamesTest {
    @Test fun copiesBelongToTheirShot() {
        val shot = "XLAB_20261224_230509_555"
        for (name in listOf("$shot.jpg", "${shot}_velvia.jpg", "${shot}_velvia (1).jpg", "$shot.dng")) assertEquals(shot, shotOf(name))
        assertNull(shotOf("1798126252030_a_phone.jpg"))
    }
}
