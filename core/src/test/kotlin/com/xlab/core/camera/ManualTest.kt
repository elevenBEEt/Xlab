package com.xlab.core.camera

import com.xlab.core.night.Shot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualTest {
    private val limits = Limits(50, 6400, 100_000L, 30_000_000_000L)
    private fun plan(ns: Long?, iso: Int?) = planManual(Manual(ns, iso), 10_000_000L, 400, limits)

    @Test fun theChosenShutterAndIsoAreUsedExactly() {
        assertEquals(listOf(Shot(1_000_000, 100), Shot(1_000_000, 400), Shot(1_000_000, 400)), plan(1_000_000, 400))
        // no lower ISO left, so the frame for the highlights gets a shorter time
        assertEquals(listOf(Shot(250_000, 50), Shot(1_000_000, 50), Shot(1_000_000, 50)), plan(1_000_000, 50))
    }

    @Test fun theDarkGetsMoreFrames() = assertEquals(5, plan(20_000_000, 1600).size)

    @Test fun longExposuresAreOneFrame() {
        assertEquals(3, plan(125_000_000, 100).size)
        assertEquals(listOf(Shot(250_000_000, 100)), plan(250_000_000, 100))
    }

    @Test fun whatIsLeftOnAutoFollowsTheMeter() {
        assertEquals(Shot(5_000_000, 800), plan(5_000_000, null).last())
        assertEquals(Shot(40_000_000, 100), plan(null, 100).last())
        // where that is out of reach, it goes as far as the sensor can
        assertEquals(Shot(100_000, 6400), plan(100_000, null).last())
    }

    @Test fun choicesOutsideTheSensorsReachAreBroughtBack() =
        assertEquals(Shot(30_000_000_000L, 6400), plan(90_000_000_000L, 99_999).last())

    @Test fun thePreviewStaysFluent() {
        assertEquals(Shot(10_000_000, 400), previewShot(Shot(10_000_000, 400), limits))
        assertEquals(Shot(66_666_667, 750), previewShot(Shot(1_000_000_000, 50), limits))
        assertEquals(Shot(66_666_667, 6400), previewShot(Shot(10_000_000_000L, 800), limits))
    }

    @Test fun aLockedExposureStillFollowsTheSlider() {
        val held = Shot(10_000_000, 100)
        assertEquals(held, held.brighter(0f, limits))
        assertEquals(Shot(10_000_000, 200), held.brighter(1f, limits))
        assertEquals(Shot(5_000_000, 50), held.brighter(-2f, limits))
        assertEquals(Shot(10_000_000, 6400), held.brighter(8f, limits))
    }

    @Test fun onlyShutterAndIsoDecideTheBrightness() {
        assertFalse(Manual().fixesBrightness)
        assertFalse(Manual(whiteBalance = 5, focus = 2f).fixesBrightness)
        assertTrue(Manual(iso = 100).fixesBrightness)
    }

    @Test fun shutterTimesReadLikeOnACamera() {
        assertEquals(listOf("1/8000", "1/60", "1/4", "0.5 s", "1 s", "15 s"), listOf(125_000L, 16_666_667L, 250_000_000L, 500_000_000L, 1_000_000_000L, 15_000_000_000L).map(::shutterText))
        val steps = shutterSteps(limits)
        assertEquals("1/8000", shutterText(steps.first()))
        assertEquals("30 s", shutterText(steps.last()))
        assertTrue(steps.zipWithNext().all { (a, b) -> b.toDouble() / a in 1.6..2.5 })
        assertEquals(listOf(50, 100, 200, 400, 800, 1600, 3200, 6400), isoSteps(limits))
    }
}
