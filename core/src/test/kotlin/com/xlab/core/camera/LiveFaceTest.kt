package com.xlab.core.camera

import com.xlab.core.face.Area
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFaceTest {
    /** A face half a meter away is 870 pixels wide and higher than that, whichever way the phone is held. */
    @Test fun aFaceTellsHowNearItIs() {
        val upright = Area(0.4f, 0.4f, 0.4f + 1100f / 4080, 0.4f + 870f / 3060)
        val sideways = Area(0.4f, 0.4f, 0.4f + 870f / 4080, 0.4f + 1100f / 3060)
        assertEquals(2f, nearnessOf(upright, 1f), 0.05f)
        assertEquals(2f, nearnessOf(sideways, 1f), 0.05f)
        assertEquals("zoom only makes it larger", 1f, nearnessOf(upright, 2f), 0.05f)
    }

    @Test fun onlyALensThatIsFarOffMissesAFace() {
        assertTrue("14 cm instead of 47", misses(7.06f, 2.12f))
        assertTrue("the wall far behind", misses(0.3f, 2f))
        for (ratio in listOf(0.43f, 0.7f, 1f, 1.4f, 1.71f)) assertFalse("$ratio", misses(2f * ratio, 2f))
        assertFalse("far away everything is sharp alike", misses(0.1f, 0.5f))
        assertFalse(misses(null, 2f))
    }

    @Test fun skinIsTheMiddleOfAFace() {
        val s = skinOf(Area(0.2f, 0.4f, 0.4f, 0.8f))
        assertEquals(0.24f, s.left, 1e-4f)
        assertEquals(0.48f, s.top, 1e-4f)
        assertEquals(0.36f, s.right, 1e-4f)
        assertEquals(0.72f, s.bottom, 1e-4f)
    }
}
