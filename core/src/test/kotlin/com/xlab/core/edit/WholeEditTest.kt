package com.xlab.core.edit

import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WholeEditTest {
    private fun r(v: Float) = Math.round(v * 4095f) / 4095f
    private val stroke = Stroke(listOf(Spot(r(0.1f), r(0.2f)), Spot(r(0.7f), r(1f))), 0.03f, 0.4f, 0.8f, 0.9f, erase = true, auto = true)
    private val adjust = maskSliders.entries.fold(Adjust(grey = true, greys = List(8) { it / 8f }, grading = Grading(Shade(200f, 0.3f, -0.1f), Shade(20f, 0.2f), Shade(40f, 1f, 1f), Shade(300f, 0.1f), 0.8f, -0.3f), regions = Regions(0.1f, 0.2f, -0.3f, 0.4f, 0.2f, 0.4f, 0.9f))) { a, (_, s) -> s.set(a, 0.4f) }
    private val whole = PhotoEdit(
        "classic-chrome", 1.6f, adjust.copy(vignette = -0.5f, vignetteMiddle = 0.2f, vignetteFeather = 0.9f, vignetteRound = 0.3f, vignetteLights = 0.7f, grain = 0.4f, grainSize = 0.8f, grainRough = 0.1f, sharpRadius = 2f, sharpDetail = 0.6f, sharpMasking = 0.7f, noiseDetail = 0.1f, noiseContrast = 0.2f, colorNoise = 0.3f, colorNoiseDetail = 0.4f, colorNoiseSmooth = 0.6f),
        Edit(1, 2f, "full", 1.2f, 0.4f, 0.6f, 0.1f, -0.2f, 0.3f, -0.4f, 1.2f, 0.05f, -0.06f, false),
        patches = listOf(Patch(PatchKind.CLONE, stroke, 0.1f, -0.2f, 0.7f), Patch(PatchKind.REMOVE, stroke.copy(erase = false))),
        masks = listOf(
            Mask("Sky; a=b|ü", listOf(Piece(PieceKind.BRUSH, strokes = listOf(stroke, stroke.copy(auto = false))), Piece(PieceKind.COLOR, listOf(0.3f, 0.1f, 0.2f, 0.3f), join = Join.SUBTRACT, inverted = true)), adjust, shown = false, inverted = true, amount = 0.6f),
            Mask("Two", listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.3f, 45f, 0.5f), join = Join.INTERSECT))),
        ),
        blur = Blur(0.5f, Bokeh.CAT, 0.7f, false, listOf(0.1f, 0.2f, 0.3f, 0.4f), listOf(0f, 0.2f, 0.3f, 0.9f), listOf(stroke), listOf(stroke, stroke)),
    )

    @Test fun everythingComesBackFromAFile() {
        val back = parsePhotoEdit(whole.toText())!!
        assertEquals(whole.adjust, back.adjust)
        assertEquals(whole.cut, back.cut)
        assertEquals(whole.patches, back.patches)
        assertEquals(whole.masks, back.masks)
        assertEquals(whole.blur, back.blur)
        assertEquals(whole, back)
        assertTrue(whole.toText().all { it in ' '..'~' })
    }

    @Test fun aBrokenLineLosesOnlyWhatIsBroken() {
        val r = Random(1)
        val text = whole.toText()
        repeat(400) {
            val at = r.nextInt(12, text.length)
            // whatever a damaged file holds, it is read or refused, but never stops the editor
            parsePhotoEdit(text.substring(0, at) + "x;=|:,9e99"[r.nextInt(10)] + text.substring(minOf(text.length, at + r.nextInt(6))))
        }
        assertEquals(0, parsePhotoEdit("Xlab edit 1;patch.0=HEAL|0|0|1|bad;blur=2;region.low=0.9")!!.patches.size)
        assertEquals(PhotoEdit(), parsePhotoEdit("Xlab edit 1;patch.0=HEAL|0|0|1|bad;blur=2;region.low=0.9"))
        assertNull(parsePhotoEdit("Xlab edit 2"))
    }

    private fun paint(a: Adjust, r: Float, g: Float, b: Float) = floatArrayOf(r, g, b).also { EditColor(PhotoEdit(adjust = a), Films(null, null)).paint(it) }

    @Test fun aRegionMovesItsOwnPartAndNeverTurnsLightAround() {
        val lights = regionCurve(Regions(lights = 1f))
        assertTrue(lights(0.65f) > 0.72f)
        assertEquals(0.1f, lights(0.1f), 0.005f)
        val shadows = regionCurve(Regions(shadows = -1f))
        assertTrue(shadows(0.12f) < 0.08f)
        assertEquals(0.8f, shadows(0.8f), 0.005f)
        val rand = Random(2)
        repeat(300) {
            fun v() = rand.nextInt(-10, 11) / 10f
            val c = regionCurve(Regions(v(), v(), v(), v(), 0.1f + 0.2f * rand.nextFloat(), 0.45f, 0.6f + 0.3f * rand.nextFloat()))
            assertEquals(0f, c(0f), 1e-4f)
            assertEquals(1f, c(1f), 1e-4f)
            for (i in 1..100) assertTrue(c(i / 100f) >= c((i - 1) / 100f) - 1e-5f)
        }
    }

    @Test fun aWheelColorsItsOwnPartAndLeavesBlackBlack() {
        val blue = Adjust(grading = Grading(shadows = Shade(220f, 1f)))
        val dark = paint(blue, 0.2f, 0.2f, 0.2f)
        assertTrue(dark[2] - dark[0] > 0.1f)
        val bright = paint(blue, 0.9f, 0.9f, 0.9f)
        assertEquals(bright[0], bright[2], 0.01f)
        for (v in listOf(0f, 1f)) paint(blue.copy(grading = Grading(all = Shade(220f, 1f, 1f))), v, v, v).forEach { assertEquals(v, it, 0.003f) }
        // the light stays the same when only color is added
        assertEquals(0.2f, 0.2126f * dark[0] + 0.7152f * dark[1] + 0.0722f * dark[2], 0.02f)
        for (l in 0..20) for (g in listOf(Grading(blending = 0f), Grading(blending = 1f, balance = -1f), Grading(balance = 1f))) assertEquals(1f, gradingShares(l / 20f, g).sum(), 0.001f)
        assertTrue(gradingShares(0.4f, Grading(balance = 0.8f))[2] > gradingShares(0.4f, Grading())[2])
    }

    @Test fun blackAndWhiteHasNoColorAndItsMixDecidesHowBright() {
        val grey = Adjust(grey = true)
        val p = paint(grey, 0.8f, 0.3f, 0.2f)
        assertTrue(p[0] == p[1] && p[1] == p[2])
        val red = paint(grey.copy(greys = List(8) { if (it == 0) 1f else 0f }), 0.8f, 0.2f, 0.2f)[0]
        val before = paint(grey, 0.8f, 0.2f, 0.2f)[0]
        assertTrue("$before $red", red > before + 0.1f)
        assertEquals(paint(grey, 0.2f, 0.3f, 0.8f)[0], paint(grey.copy(greys = List(8) { if (it == 0) 1f else 0f }), 0.2f, 0.3f, 0.8f)[0], 0.01f)
    }

    @Test fun hueTurnsColorsAndLeavesGrey() {
        val p = paint(Adjust(hue = 2 / 3f), 0.6f, 0.3f, 0.3f)
        assertTrue("${p.toList()}", p[1] > p[0] + 0.1f && p[1] > p[2] + 0.1f)
        paint(Adjust(hue = 1f), 0.5f, 0.5f, 0.5f).forEach { assertEquals(0.5f, it, 0.01f) }
    }

    @Test fun thePlaceThatWasTouchedBecomesGrey() {
        for (c in listOf(floatArrayOf(0.57f, 0.5f, 0.43f), floatArrayOf(0.4f, 0.45f, 0.55f), floatArrayOf(0.5f, 0.55f, 0.48f))) {
            val (warmth, tint) = balanceFor(c[0], c[1], c[2])
            val p = paint(Adjust(temperature = warmth, tint = tint), c[0], c[1], c[2])
            assertTrue("${p.toList()}", p.max() - p.min() < 0.012f)
        }
        // more than the slider can do still gets as close as it can
        val (warmth, tint) = balanceFor(0.8f, 0.5f, 0.2f)
        assertEquals(-1f, warmth, 0f)
        assertTrue(tint in -0.6f..0.6f)
    }

    private fun photo(v: (Int) -> FloatArray) = PackedImage(100, 100, IntArray(10_000) { i -> v(i).let { PackedImage.pack(it[0], it[1], it[2]) } })

    @Test fun autoFindsTheLightAndLeavesALittleOfIt() {
        val r = Random(4)
        val warm = photo { val v = 0.2f + 0.6f * r.nextFloat(); floatArrayOf(v * 1.1f, v, v * 0.75f) }
        val (t, _) = autoBalance(warm)
        assertTrue("$t", t < -0.1f)
        val p = paint(Adjust(temperature = t), 0.55f, 0.5f, 0.375f)
        // better, but a lamp still looks like a lamp
        assertTrue("${p.toList()}", p[0] - p[2] in 0.03f..0.15f)
        val grey = photo { val v = 0.2f + 0.6f * r.nextFloat(); floatArrayOf(v, v, v) }
        assertEquals(0f to 0f, autoBalance(grey))
    }

    @Test fun autoLightHelpsADarkPhotoAndLeavesAGoodOne() {
        val r = Random(5)
        val dark = photo { val v = 0.25f * r.nextFloat(); floatArrayOf(v, v, v) }
        val a = autoLight(dark, Adjust(temperature = 0.3f))
        assertTrue("$a", a.exposure in 0.5f..1.5f && a.temperature == 0.3f)
        val good = photo { val v = it / 10_000f; floatArrayOf(v, v, v) }
        assertTrue("${autoLight(good, Adjust())}", abs(autoLight(good, Adjust()).exposure) < 0.25f)
        val night = photo { val v = if (it < 9_000) 0.03f else 0.8f; floatArrayOf(v, v, v) }
        assertTrue(autoLight(night, Adjust()).exposure <= 1.5f)
    }
}
