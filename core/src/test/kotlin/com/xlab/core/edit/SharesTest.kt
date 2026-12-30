package com.xlab.core.edit

import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharesTest {
    private val a = Adjust(
        exposure = 1f, highlights = -0.4f, temperature = 0.2f, texture = 0.3f, vignette = -0.5f, vignetteMiddle = 0.2f, grain = 0.4f, sharpness = 0.5f, sharpRadius = 2f, noise = 0.3f,
        curves = Curves(all = listOf(0f to 0.1f, 1f to 1f)), mixer = List(8) { Mix(0.1f) }, grading = Grading(all = Shade(100f, 0.4f)), regions = Regions(darks = 0.2f), grey = true,
    )
    private val full = PhotoEdit(
        "gold", 0.8f, a, Edit(1), Extras(border = "white"), false,
        listOf(Patch(PatchKind.HEAL, Stroke(listOf(Spot(0f, 0f))))), listOf(Mask("m")), Blur(0.3f),
    )

    @Test fun eachPartIsCarriedOnItsOwnAndAllTogetherMakeTheWhole() {
        assertEquals(full, PhotoEdit().taking(full, Share.entries.toSet()))
        for (s in Share.entries) {
            val one = PhotoEdit().taking(full, setOf(s))
            assertEquals("$s", setOf(s), one.changed(PhotoEdit()))
        }
        assertEquals(Share.entries.toSet(), full.changed(PhotoEdit()))
        assertTrue(PhotoEdit(neutral = true, extras = Extras(glow = 0.3f)).changed().isEmpty())
    }

    @Test fun anAmountScalesWhatChangesAndLeavesWhatSaysHow() {
        val half = PhotoEdit().withPreset(full, Share.entries.toSet(), 0.5f)
        assertEquals(0.5f, half.adjust.exposure, 1e-5f)
        assertEquals(0.4f, half.strength, 1e-5f)
        assertEquals(0.05f, half.adjust.curves.all[0].second, 1e-5f)
        assertEquals(2f, half.adjust.sharpRadius, 0f)
        assertEquals(0.2f, half.adjust.vignetteMiddle, 0f)
        assertEquals(0.2f, half.adjust.grading.all.saturation, 1e-5f)
        // what belongs to a place in the other photo stays there
        assertEquals(Edit(), half.cut)
        assertTrue(half.masks.isEmpty() && half.patches.isEmpty())
        val none = PhotoEdit().withPreset(full.copy(adjust = a.copy(grey = false)), Share.colors, 0f).adjust
        assertEquals(Adjust(sharpRadius = 2f, vignetteMiddle = 0.2f, grading = Grading(all = Shade(100f))), none)
        val twice = a.scaled(2f)
        assertEquals(-0.8f, twice.highlights, 1e-5f)
        assertEquals(1f, twice.sharpness, 0f)
        assertEquals(a, a.scaled(1f))
    }
}
