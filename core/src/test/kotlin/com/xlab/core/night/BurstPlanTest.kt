package com.xlab.core.night

import com.xlab.core.camera.Limits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BurstPlanTest {
    @Test fun dimSceneShortensExposureAndRaisesIso() =
        assertEquals(BurstPlan(33_333_333, 2400, 10), planBurst(100_000_000, 800, 50, 6400))

    @Test fun brightSceneKeepsMetering() =
        assertEquals(BurstPlan(5_000_000, 100, 10), planBurst(5_000_000, 100, 50, 6400))

    @Test fun veryDarkClampsIsoAndTakesMoreFrames() =
        assertEquals(BurstPlan(33_333_333, 6400, 15), planBurst(500_000_000, 3200, 50, 6400))

    private val limits = Limits(50, 6400, 100_000L, 32_000_000_000L)
    private val moving = Stillness(0.1f, 0f)
    private val byHand = Stillness(0.012f, 0f)
    private val propped = Stillness(0.001f, 0f)

    @Test fun nightCollectsLightFromWhatHoldsStill() {
        // a room with one lamp
        assertEquals(BurstPlan(50_000_000, 6400, 15), planNight(69_998_000, 16700, limits, 10, moving))
        assertEquals(BurstPlan(100_000_000, 6400, 15), planNight(69_998_000, 16700, limits, 10, byHand))
        assertEquals(BurstPlan(200_000_000, 5845, 13), planNight(69_998_000, 16700, limits, 10, propped))
        // a well lit room: longer frames than ISO 400 needs only blur
        assertEquals(BurstPlan(33_333_333, 1000, 10), planNight(33_333_333, 1000, limits, 10, moving))
        assertEquals(BurstPlan(50_000_000, 667, 10), planNight(33_333_333, 1000, limits, 10, byHand))
        assertEquals(BurstPlan(5_000_000, 100, 10), planNight(5_000_000, 100, limits, 10, propped))
    }

    @Test fun nightOnlyLooksForStillnessWhereItHelps() {
        for (iso in listOf(50, 100, 300, 500, 590, 610, 1000, 6400)) {
            val helps = planNight(33_333_333, iso, limits, 10, byHand) != planNight(33_333_333, iso, limits, 10, moving)
            assertEquals("ISO $iso", helps, nightWantsMore(33_333_333.0 * iso))
        }
    }

    @Test fun nightNeverTakesLongerThanThreeSeconds() {
        for (light in listOf(16700, 60_000, 200_000)) for (s in listOf(moving, byHand, propped)) for (frames in 4..15) {
            val p = planNight(69_998_000, light, limits, frames, s)
            assertTrue("$light $s $frames: $p", p.frames * (p.exposureNs + 20_000_000) <= 3_000_000_000L && p.frames >= 4)
        }
    }

    @Test fun aLampTakesNightOneStopDarkerWithTheSameFramesAndShutter() {
        val plan = BurstPlan(33_333_333, 1000, 10)
        assertEquals(BurstPlan(33_333_333, 500, 10), darkerForLamp(plan, 33_333_333.0 * 1000, 1.23, 50, 100_000))
    }

    @Test fun atTheIsoFloorALampShortensTheShutter() {
        val plan = BurstPlan(33_333_333, 60, 10)
        val darker = darkerForLamp(plan, 33_333_333.0 * 60, 1.23, 50, 100_000)
        assertEquals(50, darker.iso)
        assertEquals(20_000_000.0, darker.exposureNs.toDouble(), 1.0)
        assertEquals(10, darker.frames)
    }

    @Test fun aLampNeverMakesNightLongerOrBrighterOrTakeMoreFrames() {
        for (ns in listOf(5_000_000L, 33_333_333L, 50_000_000L, 100_000_000L, 200_000_000L)) for (iso in listOf(50, 51, 64, 100, 400, 3200, 6400)) for (frames in 4..15) {
            val plan = BurstPlan(ns, iso, frames)
            val darker = darkerForLamp(plan, ns.toDouble() * iso, 1.23, 50, 100_000)
            val light = darker.exposureNs.toDouble() * darker.iso
            assertTrue("$plan -> $darker", darker.frames == frames && darker.exposureNs <= ns && darker.iso <= iso && darker.iso >= 50)
            assertTrue("$plan -> $darker", darker == plan || light <= 0.55 * ns * iso)
        }
    }

    @Test fun aLampLeavesNightAsItIsWhereDevelopCouldNotBrightenItBack() {
        // the frames already got far less light than the camera measured, as at ISO 6400 in the dark
        val plan = BurstPlan(100_000_000, 6400, 15)
        assertEquals(plan, darkerForLamp(plan, 100_000_000.0 * 6400 * 14, 1.23, 50, 100_000))
        assertEquals(plan, darkerForLamp(plan, 100_000_000.0 * 6400 * 4.5, 4.0, 50, 100_000))
        assertTrue(darkerForLamp(plan, 100_000_000.0 * 6400 * 12, 1.23, 50, 100_000) != plan)
    }

    private fun night(lit: (Int, Int) -> Float) = SmallPicture(48, 64, FloatArray(48 * 64) { lit(it % 48, it / 48) })
    private val lampPicture = night { x, y -> if (y == 20 && (x == 10 || x == 11)) 1f else 0.1f }
    private val darkStreet = night { _, _ -> 0.1f }
    private val room = BurstPlan(33_333_333, 1000, 10)

    @Test fun nightLooksForALampOnlyWhenAskedAndAPictureIsThere() {
        assertEquals(room to "not looked for", nightLampOutcome(false, lampPicture, room, 33_333_333.0 * 1000, 1.23, 50, 100_000))
        assertEquals(room to "no", nightLampOutcome(true, null, room, 33_333_333.0 * 1000, 1.23, 50, 100_000))
        assertEquals(room to "no", nightLampOutcome(true, darkStreet, room, 33_333_333.0 * 1000, 1.23, 50, 100_000))
    }

    @Test fun aLampInTheLivePictureTakesNightOneStopDarker() {
        val (plan, fact) = nightLampOutcome(true, lampPicture, room, 33_333_333.0 * 1000, 1.23, 50, 100_000)
        assertEquals(BurstPlan(33_333_333, 500, 10), plan)
        assertEquals("yes, $LAMP_STOPS stops darker", fact)
    }

    @Test fun aLampTooDarkToBrightenBackLeavesThePlanAndSaysSo() {
        val dark = BurstPlan(100_000_000, 6400, 15)
        val (plan, fact) = nightLampOutcome(true, lampPicture, dark, 100_000_000.0 * 6400 * 14, 1.23, 50, 100_000)
        assertEquals(dark, plan)
        assertEquals("yes, but too dark to take it darker", fact)
    }
}
