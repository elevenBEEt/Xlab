package com.xlab.core.night

import org.junit.Assert.assertEquals
import org.junit.Test

class ClippedTest {
    @Test fun countsBlownPixels() {
        val f = raw(320, 240, 1, noise = false) { x, _ -> if (x < 80) 1f else 0.3f }
        assertEquals(0.25f, clippedFraction(f, 1023f), 0.02f)
    }
}
