package com.xlab.core.raw

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Direct checks of the helpers split out of Develop.kt. Breaking one of them has to fail here. */
class DevelopHelpersTest {
    @Test fun exposureHelpersKeepTheirKnownValues() {
        assertEquals(1f, autoFor(2_000_000, 50), 0f)
        assertEquals(0.5f, autoFor(33_333_333, 6400), 1e-6f)
        assertEquals(1f, dimFor(69_998_000, 16187), 0f)
        assertEquals(1792f, measuredFor(70_000_000, 25600), 0.1f)
        assertEquals(0.35f, PHOTO_TONE, 0f)
        // middle grey stays put, whatever the lift and squeeze
        assertEquals(1f, pull(MIDDLE, 0.35f, 0.2f, 0.4f, 3f), 1e-6f)
        // two stops below middle grey, with shade ending three stops down, all of the lift counts
        assertEquals(2f, pull(MIDDLE - 2f, 0.5f, 0f, 0f, 3f), 1e-5f)
        assertEquals(3.03f, shadeFor(-4f), 1e-5f)
        assertTrue(squeezeFor(-0.2f, 0.35f) in 0.1f..0.8f)
        assertEquals(0f, indoors(-2f), 0f)
        assertEquals(0f, indoors(0f), 0f)
        assertTrue(indoors(-1.2f) > 0.4f)
    }

    @Test fun toneHelpersKeepEndsAndTheKnee() {
        assertEquals(0f, bendFor(1f), 0f)
        assertTrue(bendFor(4f) > 0f)
        assertEquals(0f, displayTone(0f, 1f, 0.3f), 1e-5f)
        assertEquals(1f, displayTone(1f, 1f, 0.3f), 1e-4f)
        assertTrue(displayTone(0.05f, 1f, 0.3f) > 0.05f)
        assertEquals(0.45559412f, displayTone(0.18f, 1f, 0.3f), 1e-7f)
        assertEquals(0.9668594f, displayTone(2f, 4f, 0.3f), 1e-7f)
        assertEquals(8.492518f, bendFor(4f), 1e-6f)
        assertEquals(1.5f, crispFor(4f, bendFor(4f)), 0f)
        // at the knee the squeezed curve meets the straight part
        val white = 4f
        val bend = bendFor(white)
        assertEquals(displayTone(0.6f, white, 0f, 0f), displayTone(0.6f, white, 0f, bend), 1e-5f)
        assertEquals(0f, crispFor(white, 0f), 0f)
        assertTrue(crispFor(white, bend) > 0f)
        val c = floatArrayOf(0.2f, 0.3f, 0.4f)
        displayColor(c, 1f, 0.3f, 0f)
        assertEquals(displayTone(0.2f, 1f, 0.3f, 0f), c[0], 1e-6f)
        assertEquals(displayTone(0.3f, 1f, 0.3f, 0f), c[1], 1e-6f)
        assertEquals(displayTone(0.4f, 1f, 0.3f, 0f), c[2], 1e-6f)
    }

    @Test fun denoiseHelpersLeaveAFlatFieldAndCalmANoisyOne() {
        val w = 16
        val h = 16
        val flat = FloatArray(w * h) { 0.2f }
        val kept = cleanLuma(flat, w, h, 0, h, 0, 1f) { _, _, _ -> 1e-6f }
        for (v in kept) assertEquals(0.2f, v, 1e-5f)

        val noisy = FloatArray(w * h) { if ((it + it / w) % 2 == 0) 0.18f else 0.22f }
        val cleaned = cleanLuma(noisy, w, h, 0, h, 0, 1f) { _, _, _ -> 0.01f }
        fun spread(a: FloatArray) = a.max() - a.min()
        assertTrue("spread ${spread(cleaned)} of ${spread(noisy)}", spread(cleaned) < spread(noisy))

        val red = FloatArray(w * h) { 0.05f }
        val blue = FloatArray(w * h) { -0.04f }
        val blotches = Blotches(MergedRaw(BayerImage(w, h, FloatArray(w * h) { 0.2f }), 1f), metaQuiet(), floatArrayOf(1f, 1f, 1f, 1f), 1f)
        cleanColor(flat, red, blue, blotches, w, h, 0, h, 0, 1f, 1f, { _, _, _ -> 1e-6f }) { _, _ -> 1f }
        for (v in red) assertEquals(0.05f, v, 0.02f)
        for (v in blue) assertEquals(-0.04f, v, 0.02f)
    }

    @Test fun faceAndSpotHelpersKeepSkinAndTheTapSquare() {
        val spot = Spot(0.5f, 0.5f)
        assertTrue(inSpot(spot, 50, 50, 100, 100))
        assertTrue(inSpot(spot, 54, 50, 100, 100))
        assertFalse(inSpot(spot, 60, 50, 100, 100))
        assertFalse(inSpot(spot, 50, 10, 100, 100))

        // a cream wall: low warmth and low cast
        assertEquals(0f, skinBesideLamp(0.10f, -0.10f, 1f), 1e-5f)
        // golden skin: red minus blue is high
        assertEquals(1f, skinBesideLamp(0.40f, -0.20f, 1f), 1e-5f)
        // pale skin: the cast toward blue is high even when warmth is low
        assertEquals(1f, skinBesideLamp(0.02f, 0.08f, 1f), 1e-5f)
        assertEquals(0.35f, LITTLE, 0f)
        assertEquals(-2.4f, FACE_LEAST, 0f)
        assertEquals(-1.7f, FACE_MOST, 0f)
    }

    private fun metaQuiet() = com.xlab.core.night.meta().copy(noiseS = 1e-7f, noiseO = 1e-9f)
}
