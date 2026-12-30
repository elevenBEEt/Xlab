package com.xlab.core.edit

import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GradingTest {
    @Test fun wheelsRegionsAndBlackAndWhiteStayAsTheyWereWritten() {
        val line = "Xlab edit 1;region.highlights=0.4;region.lights=-0.3;region.darks=0.2;region.shadows=0.1;region.low=0.2;region.middle=0.4;region.high=0.9;blending=0.8;balance=-0.3;" +
            "wheel.shadows=200.0,0.3,-0.1;wheel.middle=20.0,0.2,0.0;wheel.highlights=40.0,1.0,1.0;wheel.all=300.0,0.1,0.0;grey=true;greys=0.0,0.1,0.2,0.3,0.4,0.5,-0.6,1.0"
        val a = Adjust(
            regions = Regions(0.1f, 0.2f, -0.3f, 0.4f, 0.2f, 0.4f, 0.9f), grading = Grading(Shade(200f, 0.3f, -0.1f), Shade(20f, 0.2f), Shade(40f, 1f, 1f), Shade(300f, 0.1f), 0.8f, -0.3f),
            grey = true, greys = listOf(0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f, -0.6f, 1f),
        )
        assertEquals(PhotoEdit(adjust = a), parsePhotoEdit(line))
        assertEquals(line, PhotoEdit(adjust = a).toText())
        // what is broken is as if it was not there
        assertEquals(PhotoEdit(), parsePhotoEdit("Xlab edit 1;wheel.all=400,0.1,0;wheel.middle=1,2;greys=1,1;region.low=0.9;grey=yes"))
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
        // what is nearly black gets no colored veil, and what is nearly white none either
        for (v in listOf(0.03f, 0.97f)) paint(Adjust(grading = Grading(all = Shade(220f, 1f))), v, v, v).let { assertTrue("$v ${it.toList()}", it.max() - it.min() < 0.07f) }
        // the light stays the same when only color is added
        assertEquals(0.2f, 0.2126f * dark[0] + 0.7152f * dark[1] + 0.0722f * dark[2], 0.02f)
        for (l in 0..20) for (g in listOf(Grading(blending = 0f), Grading(blending = 1f, balance = -1f), Grading(balance = 1f))) assertEquals(1f, gradingShares(l / 20f, g).sum(), 0.001f)
        assertTrue(gradingShares(0.4f, Grading(balance = 0.8f))[2] > gradingShares(0.4f, Grading())[2])
    }

    @Test fun wheelsNeverTurnLightUpsideDown() {
        val r = Random(3)
        fun v() = r.nextInt(-10, 11) / 10f
        val ends = listOf(-1f, 0f, 1f).let { e -> e.flatMap { a -> e.flatMap { b -> e.flatMap { c -> listOf(0f, 0.5f, 1f).map { Grading(Shade(light = a), Shade(light = b), Shade(light = c), blending = it) } } } } }
        for (g in ends + List(300) { Grading(Shade(light = v()), Shade(light = v()), Shade(light = v()), Shade(light = v()), r.nextFloat(), v()) }) {
            val grey = (0..255).map { paint(Adjust(grading = g), it / 255f, it / 255f, it / 255f)[1] }
            assertEquals(0f, grey[0], 0f)
            assertTrue("$g is lost to white", gradingLight(g)(1f) <= 1f)
            assertTrue("$g", grey.zipWithNext().all { (a, b) -> b >= a - 1e-5f } && grey.last() <= 1f)
            assertTrue("$g keeps a difference", g.all.light < 0f || grey[255] - grey[215] > 0.012f)
        }
        // and each still does its own work
        fun one(g: Grading, at: Float) = paint(Adjust(grading = g), at, at, at)[1]
        assertTrue("${one(Grading(highlights = Shade(light = -1f)), 0.9f)}", one(Grading(highlights = Shade(light = -1f)), 0.9f) < 0.65f)
        assertEquals(0.2f, one(Grading(highlights = Shade(light = -1f)), 0.2f), 0.005f)
        assertTrue(one(Grading(shadows = Shade(light = 1f)), 0.2f) > 0.3f)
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
        // a white wall with someone small and dark in front of it stays white
        val wall = photo { val v = if (it < 700) 0.1f + it / 7_000f else 0.86f + 0.04f * r.nextFloat(); floatArrayOf(v, v, v) }
        val lit = autoLight(wall, Adjust())
        val after = Worked(wall).of(PhotoEdit(adjust = lit))[9_000].let { floatArrayOf((it ushr 20) / 1023f, (it shr 10 and 1023) / 1023f, (it and 1023) / 1023f) }.also { EditColor(PhotoEdit(adjust = lit), Films(null, null)).paint(it) }
        assertTrue("$lit makes ${after.toList()}", after[1] > 0.84f)
        val night = photo { val v = if (it < 9_000) 0.03f else 0.8f; floatArrayOf(v, v, v) }
        assertTrue(autoLight(night, Adjust()).exposure <= 1.5f)
    }

    /** What Auto makes of a photo that is as bright as [v] nearly everywhere, with a few lamps in it. */
    private fun after(v: Float): Float {
        val r = Random(7)
        val from = photo { i -> (if (i < 9_500) v * (0.2f + 1.6f * r.nextFloat()) else 0.95f).let { floatArrayOf(it, it, it) } }
        val e = PhotoEdit(adjust = autoLight(from, Adjust()))
        val lit = Worked(from).of(e)
        val color = EditColor(e, Films(null, null))
        return lit.data.take(9_500).map { floatArrayOf((it ushr 20) / 1023f, (it shr 10 and 1023) / 1023f, (it and 1023) / 1023f).also(color::paint)[1] }.average().toFloat()
    }

    @Test fun aNightStaysANightAndADimRoomGetsBrighter() {
        // as dark as 31 of 255: a street at night
        assertTrue("${after(0.12f)}", after(0.12f) in 0.13f..0.21f)
        assertTrue("${after(0.05f)}", after(0.05f) < 0.12f)
        assertTrue("${after(0.27f)}", after(0.27f) > 0.34f)
        // a little brighter before is never darker after
        val all = (2..40).map { after(it / 100f) }
        for ((a, b) in all.zipWithNext()) assertTrue("$all", b > a - 0.004f)
    }
}
