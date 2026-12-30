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
        "gold", 0.8f, a, Edit(1), Extras(border = "white"),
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
        assertEquals(Extras(), half.extras)
        val none = PhotoEdit().withPreset(full.copy(adjust = a.copy(grey = false)), Share.colors, 0f).adjust
        assertEquals(Adjust(sharpRadius = 2f, vignetteMiddle = 0.2f, grading = Grading(all = Shade(100f))), none)
        val twice = a.scaled(2f)
        assertEquals(-0.8f, twice.highlights, 1e-5f)
        assertEquals(1f, twice.sharpness, 0f)
        assertEquals(a, a.scaled(1f))
    }

    @Test fun aBlackAndWhiteFilmStaysSoHoweverStrong() {
        val film = com.xlab.core.look.Look("mono", "Mono", contrast = 0.3f, mono = listOf(0.5f, 0.4f, 0.1f))
        fun paint(strength: Float, r: Float, g: Float, b: Float) = floatArrayOf(r, g, b).also { EditColor(PhotoEdit("mono", strength), Films(null, film)).paint(it) }
        for (s in listOf(1f, 1.001f, 1.5f, 2f)) for (c in listOf(Triple(0.75f, 0.55f, 0.45f), Triple(0.2f, 0.4f, 0.9f), Triple(0f, 1f, 0f))) {
            val p = paint(s, c.first, c.second, c.third)
            assertTrue("$s $c ${p.toList()}", p.max() - p.min() < 0.004f)
        }
        // no jump past 100, and its light goes on
        val at = listOf(1f, 1.001f, 2f).map { paint(it, 0.75f, 0.55f, 0.45f)[1] }
        assertEquals(at[0], at[1], 0.002f)
        assertTrue("$at", kotlin.math.abs(at[2] - at[0]) > 0.004f)
    }

    @Test fun anAmountOfNothingIsNoChangeAndNoFilmHasNoStrength() {
        val grey = PhotoEdit(strength = 0.5f, adjust = Adjust(grey = true, greys = List(8) { 0.4f }))
        assertEquals(PhotoEdit(), PhotoEdit().withPreset(grey, Share.colors, 0f))
        val half = PhotoEdit().withPreset(grey, Share.colors, 0.5f)
        assertTrue(half.adjust.grey)
        assertEquals(List(8) { 0.2f }, half.adjust.greys)
        assertEquals(1f, half.strength, 0f)
    }

    @Test fun aFilmCanBeTwiceAsStrong() {
        val film = com.xlab.core.look.Look("warm", "Warm", saturation = 1.3f)
        fun paint(strength: Float, r: Float, g: Float, b: Float) = floatArrayOf(r, g, b).also { EditColor(PhotoEdit("warm", strength), Films(null, film)).paint(it) }
        val at = listOf(0f, 1f, 2f).map { paint(it, 0.5f, 0.4f, 0.35f) }
        for (c in 0..2) {
            assertTrue("${at.map { it.toList() }}", kotlin.math.abs(at[1][c] - at[0][c]) > 0.004f)
            assertEquals(at[1][c] - at[0][c], at[2][c] - at[1][c], 0.002f)
        }
        // strong colors stay within what can be shown, and black and white where they are
        for (r in 0..4) for (g in 0..4) for (b in 0..4) assertTrue(paint(2f, r / 4f, g / 4f, b / 4f).all { it in 0f..1f })
        assertEquals("gold" to 1.7f, parsePhotoEdit(PhotoEdit("gold", 1.7f).toText())!!.let { it.film to it.strength })
    }

    @Test fun aStepIsCalledWhatAPersonWouldCallIt() {
        val e = PhotoEdit()
        fun name(to: PhotoEdit) = e.stepTo(to).also { assertEquals("back is called the same", it, to.stepTo(e)) }
        fun of(a: Adjust) = name(e.copy(adjust = a))
        assertEquals("Contrast", of(Adjust(contrast = 0.1f)))
        assertEquals("Highlights", of(Adjust(highlights = 0.1f)))
        assertEquals("Light", of(Adjust(contrast = 0.1f, blacks = 0.1f)))
        assertEquals("Light and color", of(Adjust(exposure = 1f, tint = 0.1f)))
        assertEquals("Warmth", of(Adjust(temperature = 0.1f)))
        assertEquals("Radius", of(Adjust(sharpRadius = 2f)))
        // there are two of these, and three called Highlights
        assertEquals("Detail", of(Adjust(noiseDetail = 0.1f)))
        assertEquals("Effects", of(Adjust(vignetteLights = 0.1f)))
        assertEquals("Curve", of(Adjust(regions = Regions(highlights = 0.1f))))
        assertEquals("Grading", of(Adjust(grading = Grading(balance = 0.1f))))
        assertEquals("Mixer", of(Adjust(grey = true)))
        assertEquals("Film", name(PhotoEdit("gold", 0.5f)))
        assertEquals("Strength", PhotoEdit("gold").stepTo(PhotoEdit("gold", 0.5f)))
        assertEquals("Straighten", name(PhotoEdit(cut = Edit(angle = 3f))))
        assertEquals("Vertical", name(PhotoEdit(cut = Edit(vertical = 0.3f))))
        assertEquals("Crop", name(PhotoEdit(cut = Edit(1))))
        assertEquals("Extras", name(PhotoEdit(extras = Extras(date = true))))
        assertEquals("Several changes", name(full))
    }
}
