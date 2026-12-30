package com.xlab.core.edit

import com.xlab.core.look.Correction
import com.xlab.core.look.CubeLut
import com.xlab.core.look.HueRule
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import com.xlab.core.look.luma
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditColorTest {
    private val none = PhotoEdit()
    private val gold = Look("gold", "Gold", "Kodak", warmth = 0.2f, curve = listOf(0f to 0.03f, 0.5f to 0.55f, 1f to 0.97f), hues = mapOf("green" to HueRule(-12f, 0.85f, -0.02f)), grain = 0.3f, glow = 0.4f)
    private val mono = Look("grey", "Grey", mono = listOf(0.3f, 0.6f, 0.1f))
    private val neutral = Look("neutral", "Neutral", warmth = 0.045f)

    private fun after(adjust: Adjust, vararg p: Float, film: Look? = null, strength: Float = 1f): FloatArray =
        p.copyOf().also { EditColor(PhotoEdit(film?.id.orEmpty(), strength, adjust), Films(null, film)).paint(it) }

    private fun light(v: Float) = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
    private fun hue(p: FloatArray): Float {
        val max = p.max()
        val c = max - p.min()
        val h = 60f * when (max) { p[0] -> (p[1] - p[2]) / c; p[1] -> (p[2] - p[0]) / c + 2f; else -> (p[0] - p[1]) / c + 4f }
        return (h + 360f) % 360f
    }

    private fun wild(r: Random): Adjust {
        fun any() = r.nextFloat() * 2f - 1f
        return Adjust(5f * any(), any(), any(), any(), any(), any())
    }

    @Test fun withoutAnyChangeThePhotoIsExactlyAsTaken() {
        val table = bakeEdit(none, Films(null, null))
        assertArrayEquals(CubeLut.identity(table.size).data, table.data, 1e-6f)
    }

    @Test fun aPhotoXlabDevelopedStartsWithTheColorsItWasSavedWith() {
        val correction = Correction(red = 0.1f)
        assertArrayEquals(bakeLook(neutral, correction, null, 33).data, bakeEdit(none, Films(neutral, null, correction), 33).data, 1e-6f)
    }

    @Test fun aFilmAloneLooksAsItAlwaysDid() {
        val correction = Correction(blue = -0.1f)
        assertArrayEquals(bakeLook(gold, correction, null, 33).data, bakeEdit(PhotoEdit("gold"), Films(null, gold, correction), 33).data, 1e-6f)
    }

    @Test fun strengthGoesFromNoFilmToAllOfIt() {
        val all = after(Adjust(), 0.6f, 0.4f, 0.3f, film = gold)
        val half = after(Adjust(), 0.6f, 0.4f, 0.3f, film = gold, strength = 0.5f)
        assertArrayEquals(floatArrayOf(0.6f, 0.4f, 0.3f), after(Adjust(), 0.6f, 0.4f, 0.3f, film = gold, strength = 0f), 1e-6f)
        assertArrayEquals(FloatArray(3) { (floatArrayOf(0.6f, 0.4f, 0.3f)[it] + all[it]) / 2 }, half, 1e-5f)
        assertEquals(0.15f, PhotoEdit("gold", 0.5f).finish(gold).grain, 1e-6f)
        assertEquals(0.2f, PhotoEdit("gold", 0.5f).finish(gold).glow, 1e-6f)
        assertEquals(0f, none.finish(null).grain, 0f)
    }

    @Test fun oneStopIsTwiceTheLight() {
        for (v in listOf(0.1f, 0.2f, 0.35f)) {
            assertEquals(2f, light(after(Adjust(exposure = 1f), v, v, v)[1]) / light(v), 0.02f)
            assertEquals(0.5f, light(after(Adjust(exposure = -1f), v, v, v)[1]) / light(v), 0.02f)
        }
    }

    @Test fun brighteningKeepsBlackBlackAndStepsInTheSky() {
        for (stops in listOf(0.5f, 1f, 3f, 5f)) {
            val a = Adjust(exposure = stops)
            assertEquals(0f, after(a, 0f, 0f, 0f)[0], 1e-6f)
            assertEquals(1f, after(a, 1f, 1f, 1f)[0], 1e-4f)
            assertTrue("$stops", after(a, 0.9f, 0.9f, 0.9f)[0] < after(a, 0.97f, 0.97f, 0.97f)[0] - 0.002f)
        }
    }

    @Test fun lightNeverTurnsOver() {
        val r = Random(3)
        val ends = listOf(-1f, 0f, 1f)
        val corners = ends.flatMap { c -> ends.flatMap { h -> ends.flatMap { s -> ends.flatMap { w -> ends.map { b -> Adjust(0f, c, h, s, w, b) } } } } }
        for (a in corners + List(300) { wild(r) }) {
            val color = EditColor(PhotoEdit(adjust = a), Films(null, null))
            var last = -1f
            for (i in 0..200) {
                val p = FloatArray(3) { i / 200f }.also(color::paint)
                assertTrue("$a at $i", p[0] >= last - 1e-5f && p[0] in 0f..1f)
                last = p[0]
            }
        }
    }

    @Test fun eachLightSliderWorksWhereItSays() {
        fun change(a: Adjust, v: Float) = after(a, v, v, v)[0] - v
        assertTrue(change(Adjust(shadows = 1f), 0.25f) > 0.1f)
        assertTrue(change(Adjust(shadows = -1f), 0.25f) < -0.05f)
        assertTrue(abs(change(Adjust(shadows = 1f), 0.85f)) < 0.02f)
        assertTrue(change(Adjust(highlights = -1f), 0.75f) < -0.05f)
        assertTrue(change(Adjust(highlights = 1f), 0.75f) > 0.05f)
        assertTrue(abs(change(Adjust(highlights = -1f), 0.15f)) < 0.02f)
        assertTrue(change(Adjust(blacks = -1f), 0.08f) < -0.03f && abs(change(Adjust(blacks = -1f), 0.5f)) < 0.02f)
        assertTrue(change(Adjust(whites = 1f), 0.92f) > 0.03f && abs(change(Adjust(whites = 1f), 0.5f)) < 0.02f)
        assertTrue(change(Adjust(contrast = 1f), 0.2f) < -0.05f && change(Adjust(contrast = 1f), 0.8f) > 0.05f)
        assertTrue(change(Adjust(contrast = -1f), 0.2f) > 0.05f && change(Adjust(contrast = -1f), 0.8f) < -0.05f)
    }

    @Test fun skinKeepsItsHueInAnyLight() {
        val r = Random(5)
        for (skin in listOf(floatArrayOf(0.88f, 0.72f, 0.62f), floatArrayOf(0.72f, 0.52f, 0.38f), floatArrayOf(0.36f, 0.24f, 0.18f))) repeat(60) {
            val a = wild(r).let { it.copy(exposure = it.exposure * 0.3f) }
            val p = after(a, *skin)
            if (p.max() - p.min() > 0.03f) assertEquals("$a", hue(skin), hue(p), 0.5f)
        }
    }

    @Test fun liftedShadowsKeepTheirColor() {
        // how colorful it is for how bright it is, as the eye sees it
        fun color(p: FloatArray) = (p.max() - p.min()) / p.max()
        for (p in listOf(floatArrayOf(0.3f, 0.12f, 0.1f), floatArrayOf(0.12f, 0.25f, 0.1f), floatArrayOf(0.1f, 0.15f, 0.3f))) {
            val lifted = after(Adjust(shadows = 1f), *p)
            assertTrue("${lifted.toList()}", color(lifted) > 0.85f * color(p))
        }
        for (p in listOf(floatArrayOf(0.85f, 0.6f, 0.5f), floatArrayOf(0.5f, 0.65f, 0.85f))) {
            val held = after(Adjust(highlights = -1f), *p)
            assertTrue("${held.toList()}", color(held) > 0.85f * color(p))
        }
    }

    @Test fun temperatureAndTintLeaveBlackAndWhiteAlone() {
        for (a in listOf(Adjust(temperature = 1f), Adjust(temperature = -1f), Adjust(tint = 1f), Adjust(tint = -1f))) for (v in listOf(0f, 1f)) {
            assertArrayEquals("$a", floatArrayOf(v, v, v), after(a, v, v, v), 1e-4f)
        }
        after(Adjust(temperature = 0.5f), 0.5f, 0.5f, 0.5f).let { assertTrue(it[0] > it[1] && it[1] > it[2]) }
        after(Adjust(temperature = -0.5f), 0.5f, 0.5f, 0.5f).let { assertTrue(it[0] < it[1] && it[1] < it[2]) }
        // right is magenta, left is green
        after(Adjust(tint = 0.5f), 0.5f, 0.5f, 0.5f).let { assertTrue(it[1] < it[0] && it[1] < it[2]) }
        // a change of color is no change of light
        for (a in listOf(Adjust(temperature = -1f), Adjust(temperature = 1f), Adjust(tint = -1f), Adjust(tint = 1f))) assertEquals("$a", 0.3f, luma(after(a, 0.3f, 0.3f, 0.3f)), 0.006f)
    }

    @Test fun vibranceSparesSkinAndWhatIsColorfulAlready() {
        fun gain(vararg p: Float) = after(Adjust(vibrance = 1f), *p).let { (it.max() - it.min()) / (p.max() - p.min()) }
        val pale = gain(0.45f, 0.5f, 0.6f)
        assertTrue(pale > 1.4f)
        assertTrue(gain(0.1f, 0.2f, 0.8f) < 1.2f)
        assertTrue(gain(0.8f, 0.65f, 0.55f) < pale - 0.2f)
        after(Adjust(saturation = -1f), 0.7f, 0.3f, 0.2f).let { assertEquals(it[0], it[2], 1e-5f) }
    }

    @Test fun oneColorOfTheMixerLeavesTheOthersAndGreyAlone() {
        val blue = Adjust(mixer = List(8) { if (it == 5) Mix(1f, 1f, -1f) else Mix() })
        for (p in listOf(floatArrayOf(0.8f, 0.6f, 0.47f), floatArrayOf(0.3f, 0.6f, 0.2f), floatArrayOf(0.5f, 0.5f, 0.5f), floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 1f, 1f))) {
            assertArrayEquals(p, after(blue, *p), 1e-4f)
        }
        val sky = floatArrayOf(0.3f, 0.45f, 0.8f)
        assertTrue(luma(after(Adjust(mixer = blue.mixer.map { it.copy(hue = 0f, saturation = 0f) }), *sky)) < luma(sky) - 0.05f)
    }

    @Test fun theMixerDoesNotPaintTheNoiseInTheDark() {
        val a = Adjust(mixer = List(8) { Mix(1f, 1f, 1f) })
        val dark = floatArrayOf(0.034f, 0.03f, 0.03f)
        after(a, *dark).forEachIndexed { c, v -> assertEquals(dark[c], v, 0.004f) }
    }

    @Test fun hueOfTheMixerTurnsByUpToThirtyDegreesAndKeepsTheLight() {
        for (k in 0..7) for (turn in listOf(-1f, 1f)) {
            val a = Math.toRadians(families[k].center.toDouble())
            val p = FloatArray(3) { (0.45f + 0.18f * kotlin.math.cos(a - it * 2 * Math.PI / 3)).toFloat() }
            val q = after(Adjust(mixer = List(8) { if (it == k) Mix(hue = turn) else Mix() }), *p)
            val away = (hue(q) - hue(p) + 540f) % 360f - 180f
            assertTrue("${families[k].name} $away", away * turn in 18f..31f)
            assertEquals(luma(p), luma(q), 0.01f)
        }
    }

    @Test fun allEightTogetherIsAsOneChangeOfColor() {
        val a = Adjust(mixer = List(8) { Mix(saturation = -1f) })
        val r = Random(7)
        repeat(200) {
            val p = FloatArray(3) { r.nextFloat() }
            if (p.max() - p.min() > 0.05f) after(a, *p).let { q -> assertTrue("${p.toList()} ${q.toList()}", q.max() - q.min() < 0.001f) }
        }
    }

    @Test fun theMixerDecidesHowBrightAColorIsInBlackAndWhite() {
        val red = Adjust(mixer = List(8) { if (it == 0) Mix(lightness = 1f) else Mix() })
        val plain = after(Adjust(), 0.7f, 0.2f, 0.2f, film = mono)
        val lit = after(red, 0.7f, 0.2f, 0.2f, film = mono)
        assertTrue(lit[0] > plain[0] + 0.05f)
        assertEquals(lit[0], lit[2], 1e-5f)
    }

    @Test fun aTouchedColorFindsItsPlaceInTheMixer() {
        val color = EditColor(none, Films(null, null))
        assertEquals("Orange", color.familyOf(PackedImage.pack(0.8f, 0.6f, 0.45f))?.let { families[it].name })
        assertEquals("Blue", color.familyOf(PackedImage.pack(0.2f, 0.4f, 0.8f))?.let { families[it].name })
        assertNull(color.familyOf(PackedImage.pack(0.5f, 0.5f, 0.5f)))
        // also after that color was turned into another one
        val turned = EditColor(PhotoEdit(adjust = Adjust(mixer = List(8) { Mix(hue = if (it == 5) 1f else 0f) })), Films(null, null))
        assertEquals("Blue", turned.familyOf(PackedImage.pack(0.2f, 0.4f, 0.8f))?.let { families[it].name })
    }

    @Test fun curvesBendAllColorsOrOne() {
        val lift = listOf(0f to 0f, 0.5f to 0.7f, 1f to 1f)
        assertEquals(0.7f, after(Adjust(curves = Curves(all = lift)), 0.5f, 0.5f, 0.5f)[2], 0.002f)
        assertArrayEquals(floatArrayOf(0.7f, 0.5f, 0.5f), after(Adjust(curves = Curves(red = lift)), 0.5f, 0.5f, 0.5f), 0.002f)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f, 0.7f), after(Adjust(curves = Curves(blue = lift)), 0.5f, 0.5f, 0.5f), 0.002f)
        // turned over, as on a negative
        assertEquals(1f, after(Adjust(curves = Curves(all = listOf(0f to 1f, 1f to 0f))), 0f, 0f, 0f)[0], 1e-4f)
    }

    /** The photo is made with a table, so that has to be fine enough even for strong changes. */
    @Test fun theTableKeepsStrongChangesWithinOneLevel() {
        val r = Random(11)
        val strong = PhotoEdit("gold", 0.8f, Adjust(2f, 0.6f, -0.8f, 0.7f, 0.3f, -0.4f, 0.4f, -0.2f, 0.5f, 0.2f))
        val table = bakeEdit(strong, Films(null, gold))
        val exact = EditColor(strong, Films(null, gold))
        val errors = FloatArray(6000) {
            val base = r.nextFloat()
            val p = FloatArray(3) { (base + 0.25f * (r.nextFloat() - 0.5f)).coerceIn(0f, 1f) }
            val q = FloatArray(3)
            table.sample(p[0], p[1], p[2], q)
            exact.paint(p)
            FloatArray(3) { c -> abs(p[c] - q[c]) }.max() * 255
        }.sorted()
        val start = System.nanoTime()
        repeat(5) { bakeEdit(strong, Films(null, gold), 33) }
        val rough = (System.nanoTime() - start) / 5_000_000
        repeat(3) { bakeEdit(strong, Films(null, gold)) }
        println("a table of 33 in $rough ms, of 65 in ${((System.nanoTime() - start) / 1_000_000 - 5 * rough) / 3} ms")
        println("table error in levels: middle ${errors[3000]}, 99 of 100 ${errors[5940]}, most ${errors.last()}")
        assertTrue(errors[3000] < 0.1f)
        assertTrue(errors[5880] < 1f)
        // only almost pure colors, where one of the three just reaches its end inside a cell of the table
        assertTrue(errors.last() < 14f)
    }
}
