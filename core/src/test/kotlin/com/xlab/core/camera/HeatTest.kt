package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatTest {
    private val unknown = Float.NaN

    @Test fun aWarmPhoneStillWorksAtFullSpeed() {
        assertEquals(Heat.FINE, heatFor(0, 0.5f, 35f))
        // what the phone showed on an ordinary day of taking photos
        assertEquals(Heat.FINE, heatFor(2, 0.88f, 41f))
    }

    @Test fun missingReadingsDoNotSlowThePhone() = assertEquals(Heat.FINE, heatFor(0, unknown, unknown, Heat.HOT))

    @Test fun anySignOfRealHeatCounts() {
        assertEquals(Heat.HOT, heatFor(3, unknown, unknown))
        assertEquals(Heat.HOT, heatFor(0, 1.02f, 35f))
        assertEquals(Heat.HOT, heatFor(0, unknown, 45.2f))
        assertEquals(Heat.VERY_HOT, heatFor(4, unknown, unknown))
        assertEquals(Heat.VERY_HOT, heatFor(3, 1.1f, 48f))
    }

    @Test fun theWarningDoesNotComeAndGo() {
        assertEquals(Heat.HOT, heatFor(2, 0.97f, 44.5f, Heat.HOT))
        assertEquals(Heat.FINE, heatFor(2, 0.97f, 44.5f, Heat.FINE))
        assertEquals(Heat.FINE, heatFor(2, 0.9f, 43f, Heat.HOT))
        assertEquals(Heat.VERY_HOT, heatFor(3, unknown, 47.5f, Heat.VERY_HOT))
    }

    @Test fun itStaysHotUntilBothHaveCooledDown() {
        assertEquals(Heat.HOT, heatFor(2, 0.97f, 40f, Heat.HOT))
        assertEquals(Heat.HOT, heatFor(2, 0.8f, 44.5f, Heat.HOT))
        assertEquals(Heat.HOT, heatFor(2, unknown, 44.5f, Heat.HOT))
        assertEquals(Heat.HOT, heatFor(2, 0.97f, unknown, Heat.HOT))
    }

    @Test fun hotterMeansGentler() {
        assertEquals(0, Heat.FINE.threads)
        assertTrue(!Heat.FINE.gentle && Heat.HOT.gentle && Heat.VERY_HOT.gentle)
        assertTrue(Heat.HOT.threads > Heat.VERY_HOT.threads && Heat.VERY_HOT.threads > 0)
    }
}
