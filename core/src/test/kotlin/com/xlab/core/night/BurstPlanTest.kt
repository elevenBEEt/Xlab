package com.xlab.core.night

import org.junit.Assert.assertEquals
import org.junit.Test

class BurstPlanTest {
    @Test fun dimSceneShortensExposureAndRaisesIso() =
        assertEquals(BurstPlan(33_333_333, 2400, 10), planBurst(100_000_000, 800, 50, 6400))

    @Test fun brightSceneKeepsMetering() =
        assertEquals(BurstPlan(5_000_000, 100, 10), planBurst(5_000_000, 100, 50, 6400))

    @Test fun veryDarkClampsIsoAndTakesMoreFrames() =
        assertEquals(BurstPlan(33_333_333, 6400, 15), planBurst(500_000_000, 3200, 50, 6400))
}
