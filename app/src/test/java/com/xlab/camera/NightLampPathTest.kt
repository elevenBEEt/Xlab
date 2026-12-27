package com.xlab.camera

import com.xlab.core.night.BurstPlan
import com.xlab.core.night.LAMP_STOPS
import com.xlab.core.night.SmallPicture
import com.xlab.core.night.nightLampOutcome
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Night lamp path Shooter takes: look only while the setting is on, then darken when the live picture shows a lamp. */
class NightLampPathTest {
    private val plan = BurstPlan(33_333_333, 1000, 10)
    private val lamp = SmallPicture(48, 64, FloatArray(48 * 64) { if (it == 20 * 48 + 10 || it == 20 * 48 + 11) 1f else 0.1f })
    private val street = SmallPicture(48, 64, FloatArray(48 * 64) { 0.1f })

    private fun outcome(settings: Settings, looking: Boolean, picture: SmallPicture?) =
        nightLampOutcome(looking && settings.on(Keys.NIGHT_LAMP), picture, plan, 33_333_333.0 * 1000, 1.23, 50, 100_000)

    @Test fun nightKeepsLampsUnlessTheSettingIsOff() {
        assertTrue(Settings().on(Keys.NIGHT_LAMP))
        val (darker, fact) = outcome(Settings(), looking = true, lamp)
        assertEquals(BurstPlan(33_333_333, 500, 10), darker)
        assertEquals("yes, $LAMP_STOPS stops darker", fact)
        assertEquals(plan to "not looked for", outcome(Settings().with(Keys.NIGHT_LAMP, "false"), looking = true, lamp))
        assertFalse(Settings().with(Keys.NIGHT_LAMP, "false").on(Keys.NIGHT_LAMP))
    }

    @Test fun nightLeavesThePlanWhenTheLivePictureHasNoLamp() {
        assertEquals(plan to "no", outcome(Settings(), looking = true, street))
        assertEquals(plan to "no", outcome(Settings(), looking = true, null))
        assertEquals(plan to "not looked for", outcome(Settings(), looking = false, lamp))
    }
}
