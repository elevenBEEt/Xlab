package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Frame
import com.xlab.core.render.Guide
import com.xlab.core.render.Upright
import com.xlab.core.render.Warp
import com.xlab.core.render.straightened
import kotlin.math.abs
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Mistakes that were planted on purpose and that no other test noticed. */
class SmallMistakesTest {
    private fun photo(w: Int = 400, h: Int = 300, color: (x: Int, y: Int) -> List<Float>) = PackedImage(w, h, IntArray(w * h) { i -> color(i % w, i / w).let { (r, g, b) -> PackedImage.pack(r, g, b) } })
    private fun grey(w: Int = 400, h: Int = 300, v: (x: Int, y: Int) -> Float) = photo(w, h) { x, y -> v(x, y).let { listOf(it, it, it) } }
    private fun cover(p: PackedImage, piece: Piece) = maskPicture(Mask("m", listOf(piece)), p).let { b -> { x: Int, y: Int -> (b[y * p.width + x].toInt() and 255) / 255f } }
    private fun paint(a: Adjust, vararg p: Float) = p.also { EditColor(PhotoEdit(adjust = a), Films(null, null)).paint(it) }

    @Test fun aBrushOnOneColorSeesWhatChangesDownwards() {
        val at = cover(photo { _, y -> if (y < 150) listOf(0.7f, 0.2f, 0.2f) else listOf(0.2f, 0.2f, 0.7f) }, Piece(PieceKind.BRUSH, strokes = listOf(Stroke(listOf(Spot(0.2f, 0.8f), Spot(0.8f, 0.8f)), 0.3f, 0.1f, auto = true))))
        assertTrue("${at(200, 240)}", at(200, 240) > 0.9f)
        assertEquals(0f, at(200, 145), 0.02f)
        assertTrue("${at(200, 155)}", at(200, 155) > 0.9f)
    }

    @Test fun aBrushOnOneColorSeesGreenAlone() {
        val at = cover(photo { x, _ -> listOf(0.5f, if (x < 200) 0.2f else 0.8f, 0.5f) }, Piece(PieceKind.BRUSH, strokes = listOf(Stroke(listOf(Spot(0.45f, 0.2f), Spot(0.45f, 0.8f)), 0.15f, 0.1f, auto = true))))
        assertTrue(at(180, 150) > 0.9f)
        assertEquals(0f, at(210, 150), 0.02f)
    }

    @Test fun everyColorOfAMaskIsFound() {
        val colors = listOf(listOf(0.7f, 0.2f, 0.2f), listOf(0.2f, 0.2f, 0.7f), listOf(0.2f, 0.7f, 0.2f), listOf(0.5f, 0.5f, 0.5f))
        val p = photo { x, _ -> colors[x / 100] }
        val at = cover(p, Piece(PieceKind.COLOR, listOf(0.1f) + colors.take(3).flatten()))
        assertEquals(listOf(1, 1, 1, 0), List(4) { Math.round(at(it * 100 + 50, 150)) })
    }

    @Test fun aGradientCoversTheFirstColumnToo() {
        val at = cover(grey { _, _ -> 0.5f }, Piece(PieceKind.LINEAR, listOf(0.5f, 0.8f, 0.5f, 0.9f)))
        for (y in listOf(0, 100, 200)) for (x in listOf(0, 1, 399)) assertEquals("$x $y", 1f, at(x, y), 0.01f)
    }

    @Test fun aStrokeComesBackWhereItCrossesTheEdge() {
        val back = Stroke(listOf(Spot(1.5f, 0.9f), Spot(0.5f, 0.5f)), 0.05f).onPhoto().points
        assertTrue("$back", back.any { abs(it.x - 1f) < 1e-4f && abs(it.y - 0.7f) < 1e-4f })
        val up = Stroke(listOf(Spot(0.2f, -0.5f), Spot(0.6f, 0.5f)), 0.05f).onPhoto().points
        assertTrue("$up", up.any { abs(it.y) < 1e-4f && abs(it.x - 0.4f) < 1e-4f })
    }

    @Test fun aStrongPresetStaysWithinItsSliders() {
        val a = Adjust(mixer = List(8) { Mix(0.8f, -0.8f, 0.7f) }, grading = Grading(all = Shade(30f, 0.8f, -0.9f)))
        val twice = a.scaled(2f)
        assertEquals(List(8) { Mix(1f, -1f, 1f) }, twice.mixer)
        assertEquals(Shade(30f, 1f, -1f), twice.grading.all)
        assertEquals("it can be read again", twice, parsePhotoEdit(PhotoEdit(adjust = twice).toText())!!.adjust)
    }

    @Test fun saturationWorksAtItsEnds() {
        fun spread(s: Float) = paint(Adjust(saturation = s), 0.6f, 0.5f, 0.45f).let { it.max() - it.min() }
        assertEquals(spread(0.99f), spread(1f), 0.01f)
        assertTrue(spread(1f) > 1.5f * spread(0f))
        assertEquals(0f, spread(-1f), 0.004f)
    }

    @Test fun allWheelsTogetherChangeTheLight() {
        fun light(by: Float) = paint(Adjust(grading = Shade(light = by).let { Grading(it, it, it, it) }), 0.4f, 0.4f, 0.4f)[1]
        assertTrue("${light(0.4f)}", light(0.4f) > 0.45f)
        assertTrue("${light(-0.4f)}", light(-0.4f) < 0.35f)
    }

    /** How far from the middle it begins, in a square with hardly any softness. */
    @Test fun theMidpointSaysWhereAVignetteBegins() {
        val p = grey(400, 400) { _, _ -> 0.5f }
        for ((middle, far) in listOf(0f to 0.3f, 0.5f to 0.625f, 1f to 0.95f)) {
            val made = vignetted(p, Frame(0, 0, 400, 400), Adjust(vignette = -1f, vignetteMiddle = middle, vignetteFeather = 0f))
            fun at(part: Float) = (200 + part * 200).toInt().let { made[it * 400 + it] and 1023 }
            assertEquals("$middle", p[0] and 1023, at(far - 0.06f))
            assertTrue("$middle", at(minOf(0.995f, far + 0.05f)) < (p[0] and 1023) * 0.6f)
        }
    }

    @Test fun lightIsTheSameFromEdgeToEdge() {
        for (native in listOf(false, true)) {
            if (native && !NativeImage.available) continue
            val made = locallyLit(grey(400, 300) { _, _ -> 0.2f }, Adjust(highlights = -1f, shadows = 1f), native = native)
            assertTrue((made[150 * 400 + 200] and 1023) > 220)
            for (x in listOf(0, 3, 396, 399)) for (y in listOf(0, 150, 299)) assertEquals("$native $x $y", (made[150 * 400 + 200] and 1023).toFloat(), (made[y * 400 + x] and 1023).toFloat(), 1f)
        }
    }

    @Test fun bothWaysToLightAgreeAtTheLastRows() {
        assumeTrue(NativeImage.available)
        for (h in listOf(300, 480, 407)) {
            val p = grey(400, h) { x, y -> if (y >= h - 6) 0.9f else 0.05f + 0.1f * x / 400 }
            val a = Adjust(highlights = -1f, shadows = 1f)
            val slow = locallyLit(p, a, native = false)
            val fast = locallyLit(p, a, native = true)
            for (i in p.data.indices) assertTrue("$h ${i / 400}", abs((slow[i] and 1023) - (fast[i] and 1023)) <= 1)
        }
    }

    /** Clarity and Dehaze read the same map. */
    @Test fun bothWaysToTakeHazeOutAgreeAtTheLastRows() {
        assumeTrue(NativeImage.available)
        for (h in listOf(300, 480, 407)) {
            val p = grey(400, h) { x, y -> if (y >= h - 6) 0.9f else 0.3f + 0.2f * x / 400 }
            for (how in listOf(DetailParams(clarity = 1f), DetailParams(haze = 1f))) {
                val slow = detailed(p, how, native = false)
                val fast = detailed(p, how, native = true)
                val off = p.data.indices.maxOf { i -> abs((slow[i] and 1023) - (fast[i] and 1023)) }
                assertTrue("$h $how $off", off <= 1)
            }
        }
    }

    /** One line shows the way to those that lean more than the slider can turn. */
    @Test fun nothingIsTurnedFurtherThanTheSlider() {
        fun line(degrees: Double, weight: Float) = Guide(Spot(0.2f, 0.3f), Spot(0.8f, 0.3f + (0.6 * 800 * tan(Math.toRadians(degrees)) / 600).toFloat()), false, weight)
        assertEquals(-15f, straightened(Edit(), listOf(line(10.0, 1f), line(18.0, 6f)), Upright.LEVEL, 800, 600).angle, 0f)
        assertEquals(15f, straightened(Edit(), listOf(line(-10.0, 1f), line(-18.0, 6f)), Upright.LEVEL, 800, 600).angle, 0f)
    }

    @Test fun aspectTakesFromOneSideWhatItGivesTheOther() {
        for (aspect in listOf(-1f, 0.6f, 1f)) Warp(Edit(aspect = aspect, fill = false), 400, 300).m.let {
            assertEquals("$aspect", 1f, it[0] * it[4], 1e-4f)
            assertTrue("$aspect", if (aspect > 0f) it[0] < 0.95f else it[0] > 1.05f)
        }
    }

    @Test fun autoLiftsShadowsAsMuchAsTheyNeed() {
        val a = autoLight(grey { x, y -> if (y < 90) 0.1f else 0.55f + 0.4f * x / 400 }, Adjust())
        assertEquals("$a", 1.2f * (0.22f - exposed(a.exposure)(0.1f)), a.shadows, 0.02f)
        assertTrue(a.shadows > 0.1f)
    }
}
