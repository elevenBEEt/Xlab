package com.xlab.core.edit

import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import com.xlab.core.render.half
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MasksTest {
    /** The left half red, the right half blue, darker toward the bottom. */
    private fun two(w: Int = 400, h: Int = 300) = PackedImage(w, h, IntArray(w * h) { i ->
        val l = 1f - 0.7f * (i / w) / h
        if (i % w < w / 2) PackedImage.pack(0.8f * l, 0.2f * l, 0.2f * l) else PackedImage.pack(0.2f * l, 0.3f * l, 0.8f * l)
    })

    private fun cover(m: Mask, p: PackedImage = two()) = maskPicture(m, p).let { b -> { x: Float, y: Float -> (b[(y * p.height).toInt() * p.width + (x * p.width).toInt()].toInt() and 255) / 255f } }
    private fun of(vararg p: Piece, inverted: Boolean = false) = Mask("m", p.toList(), inverted = inverted)
    private val line = Stroke(listOf(Spot(0.2f, 0.5f), Spot(0.8f, 0.5f)), 0.05f)

    @Test fun aBrushIsFullInTheMiddleAndSoftAtItsEdge() {
        val at = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(line))))
        assertEquals(1f, at(0.5f, 0.5f), 0.02f)
        // 0.05 of the longer side is 20 pixels of 300
        assertTrue(at(0.5f, 0.55f) in 0.2f..0.8f)
        assertEquals(0f, at(0.5f, 0.58f), 0.01f)
        assertEquals(0f, at(0.1f, 0.5f), 0.01f)
    }

    @Test fun flowAddsUpToDensityAndAnEraserTakesAway() {
        val weak = line.copy(flow = 0.4f, density = 0.7f)
        fun at(n: Int) = cover(of(Piece(PieceKind.BRUSH, strokes = List(n) { weak })))(0.5f, 0.5f)
        assertEquals(0.28f, at(1), 0.02f)
        assertTrue(at(2) > at(1) + 0.1f)
        assertEquals(0.7f, at(20), 0.02f)
        val gone = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(line, Stroke(listOf(Spot(0.5f, 0.5f)), 0.05f, erase = true)))))
        assertEquals(0f, gone(0.5f, 0.5f), 0.02f)
        assertEquals(1f, gone(0.3f, 0.5f), 0.02f)
    }

    @Test fun autoStaysOnTheColorUnderTheBrush() {
        val down = Stroke(listOf(Spot(0.45f, 0.2f), Spot(0.45f, 0.6f)), 0.1f, 0.1f)
        val plain = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(down))))
        val auto = cover(of(Piece(PieceKind.BRUSH, strokes = listOf(down.copy(auto = true)))))
        assertTrue(plain(0.52f, 0.4f) > 0.9f)
        assertEquals(0f, auto(0.52f, 0.4f), 0.02f)
        assertTrue(auto(0.45f, 0.4f) > 0.9f)
    }

    @Test fun shapesCoverWhatTheyShould() {
        val linear = cover(of(Piece(PieceKind.LINEAR, listOf(0.5f, 0.2f, 0.5f, 0.8f))))
        assertEquals(1f, linear(0.1f, 0.1f), 0.01f)
        assertEquals(0.5f, linear(0.9f, 0.5f), 0.03f)
        assertEquals(0f, linear(0.5f, 0.9f), 0.01f)
        // half as wide as high, and lying on its side when turned
        val radial = listOf(0.5f, 0.5f, 0.1f, 0.3f, 0f, 0.2f)
        assertEquals(1f, cover(of(Piece(PieceKind.RADIAL, radial)))(0.5f, 0.75f), 0.01f)
        assertEquals(0f, cover(of(Piece(PieceKind.RADIAL, radial)))(0.65f, 0.5f), 0.01f)
        val turned = cover(of(Piece(PieceKind.RADIAL, radial.toMutableList().also { it[4] = 90f })))
        assertEquals(1f, turned(0.7f, 0.5f), 0.01f)
        assertEquals(0f, turned(0.5f, 0.75f), 0.01f)
        val inverted = cover(of(Piece(PieceKind.RADIAL, radial, inverted = true)))
        assertEquals(0f, inverted(0.5f, 0.5f), 0.01f)
        assertEquals(1f, inverted(0.9f, 0.5f), 0.01f)
    }

    @Test fun rangesFindBrightnessAndColor() {
        val light = cover(of(Piece(PieceKind.LIGHT, listOf(0f, 0f, 0.12f, 0.2f))))
        assertEquals(1f, light(0.2f, 0.97f), 0.02f)
        assertEquals(0f, light(0.2f, 0.02f), 0.02f)
        val color = cover(of(Piece(PieceKind.COLOR, listOf(0.3f, 0.6f, 0.15f, 0.15f))))
        for (y in listOf(0.05f, 0.5f, 0.95f)) {
            assertTrue("$y ${color(0.2f, y)}", color(0.2f, y) > 0.9f)
            assertEquals(0f, color(0.8f, y), 0.02f)
        }
    }

    @Test fun partsAreAddedTakenAwayAndCrossed() {
        val a = Piece(PieceKind.LINEAR, listOf(0.5f, 0.5f, 0.501f, 0.5f))
        val b = Piece(PieceKind.LINEAR, listOf(0.5f, 0.5f, 0.5f, 0.501f))
        fun corners(m: Mask) = cover(m).let { f -> listOf(f(0.2f, 0.2f), f(0.8f, 0.2f), f(0.2f, 0.8f), f(0.8f, 0.8f)).map { Math.round(it) } }
        assertEquals(listOf(1, 1, 1, 0), corners(of(a, b)))
        assertEquals(listOf(0, 0, 1, 0), corners(of(a, b.copy(join = Join.SUBTRACT))))
        assertEquals(listOf(1, 0, 0, 0), corners(of(a, b.copy(join = Join.INTERSECT))))
        assertEquals(listOf(0, 1, 1, 1), corners(of(a, b.copy(join = Join.INTERSECT), inverted = true)))
    }

    private val left = Piece(PieceKind.LINEAR, listOf(0.5f, 0.5f, 0.501f, 0.5f))
    private fun after(e: PhotoEdit, p: PackedImage = two()) = Worked(p).of(e)

    @Test fun onlyWhatIsCoveredChangesAndNothingElseBySingleSteps() {
        val p = two()
        for (a in listOf(Adjust(exposure = 1f), Adjust(shadows = 1f), Adjust(clarity = 1f), Adjust(hue = 0.5f), Adjust(noise = 1f, sharpness = 1f, highlights = -1f))) {
            val q = after(PhotoEdit(masks = listOf(Mask("m", listOf(left), a))), p)
            assertTrue("$a", p.data.indices.any { it % 400 < 195 && p[it] != q[it] })
            for (y in listOf(10, 150, 290)) for (x in 210 until 400 step 7) assertEquals("$a", p[y * 400 + x], q[y * 400 + x])
        }
    }

    @Test fun amountHiddenAndOrder() {
        val p = two()
        fun red(m: List<Mask>) = after(PhotoEdit(masks = m), p)[150 * 400 + 100] ushr 20
        val m = Mask("m", listOf(left), Adjust(exposure = -2f))
        assertEquals((red(emptyList()) + red(listOf(m))) / 2f, red(listOf(m.copy(amount = 0.5f))).toFloat(), 2f)
        assertEquals(red(emptyList()), red(listOf(m.copy(shown = false))))
        // the second looks for brightness in the photo as it was, not as the first left it
        val dark = Mask("n", listOf(Piece(PieceKind.LIGHT, listOf(0f, 0f, 0.05f, 0.08f))), Adjust(exposure = 3f))
        assertEquals(red(listOf(m)), red(listOf(m, dark)))
    }

    private val all = PhotoEdit(
        adjust = Adjust(highlights = -0.5f, shadows = 0.5f, clarity = 0.4f, sharpness = 0.5f),
        patches = listOf(Patch(PatchKind.HEAL, Stroke(listOf(Spot(0.3f, 0.3f)), 0.05f), 0.2f, 0f), Patch(PatchKind.REMOVE, Stroke(listOf(Spot(0.7f, 0.6f)), 0.04f))),
        masks = listOf(
            Mask("a", listOf(left, Piece(PieceKind.LIGHT, listOf(0.1f, 0.2f, 0.9f, 1f), join = Join.INTERSECT)), Adjust(exposure = 0.7f, texture = 0.5f)),
            Mask("b", listOf(Piece(PieceKind.BRUSH, strokes = listOf(line.copy(auto = true)))), Adjust(saturation = -1f)),
        ),
        blur = Blur(0.6f),
    )

    @Test fun savingMakesTheSameAsTheCloseLook() {
        val variants = listOf(all, all.copy(blur = Blur()), all.copy(masks = emptyList()), all.copy(patches = emptyList()), all.copy(masks = all.masks.take(1), adjust = Adjust()), all.copy(adjust = Adjust(haze = 0.5f)), PhotoEdit())
        for (e in variants) {
            val p = two()
            val seen = Worked(p).of(e).data.copyOf()
            assertArrayEquals(seen, workedOnce(two(), e, Fillings(p)).data)
            // looking never changes the photo that was opened
            assertArrayEquals(two().data, p.data)
        }
    }

    @Test fun aChangeInTheMiddleIsNotForgotten() {
        val kept = Worked(two())
        val steps = listOf(
            all, all.copy(adjust = all.adjust.copy(shadows = 0f)), all.copy(patches = all.patches.take(1)), all.copy(blur = Blur(0.2f, Bokeh.RING)), PhotoEdit(), all.copy(masks = all.masks.reversed()),
            all.copy(patches = emptyList()), all.copy(adjust = Adjust()), all.copy(adjust = Adjust(clarity = 0.4f)), all,
        )
        for (e in steps) assertArrayEquals(Worked(two()).of(e).data, kept.of(e).data)
        assertSame(kept.of(all), kept.of(all.copy(adjust = all.adjust.copy(saturation = 0.5f))))
        assertSame(kept.picture, kept.of(PhotoEdit(adjust = Adjust(whites = 1f))))
    }

    @Test fun aSmallerCopyShowsTheSame() {
        val large = two(2000, 1500)
        val e = all.copy(adjust = Adjust(highlights = -0.5f, shadows = 0.5f), blur = Blur(0.8f, lights = 0f), patches = emptyList())
        val a = Worked(large).of(e).half()
        val b = Worked(large.half()).of(e)
        val off = b.data.indices.sumOf { abs((a.data[it] shr 10 and 1023) - (b.data[it] shr 10 and 1023)).toDouble() } / b.data.size * 255 / 1023
        println("masks and blur in a smaller copy are off by $off levels")
        assertTrue("$off", off < 1.0)
    }

    @Test fun aVignetteFollowsTheFrameAndSparesItsMiddle() {
        val grey = PackedImage(400, 300, IntArray(120_000) { PackedImage.pack(0.5f, 0.5f, 0.5f) })
        val frame = Frame(100, 50, 200, 200)
        val a = Adjust(vignette = -1f)
        val p = vignetted(grey, frame, a)
        fun PackedImage.at(x: Int, y: Int) = (this[y * 400 + x] and 1023) / 1023f
        assertEquals(0.5f, p.at(200, 150), 0.002f)
        assertTrue(p.at(101, 51) < 0.3f)
        // outside of what is kept nothing happens, and it is the same on every side
        assertEquals(grey[0], p[0])
        assertEquals(p.at(101, 51), p.at(298, 248), 0.002f)
        assertTrue(vignetted(grey, frame, a.copy(vignette = 1f)).at(101, 51) in 0.6f..0.99f)
        assertTrue(vignetted(grey, frame, a.copy(vignetteMiddle = 1f)).at(130, 80) > vignetted(grey, frame, a.copy(vignetteMiddle = 0f)).at(130, 80) + 0.05f)
        assertTrue(vignetted(grey, frame, a.copy(vignetteLights = 1f)).at(101, 51) > p.at(101, 51))
        val wide = Frame(0, 0, 400, 100)
        assertTrue(vignetted(grey, wide, a.copy(vignetteRound = 1f)).at(200, 1) > vignetted(grey, wide, a).at(200, 1) + 0.05f)
        assertEquals("a smaller copy", p.at(110, 60), PackedImage(200, 150, IntArray(30_000) { grey[0] }).let { vignetted(it, Frame(50, 25, 100, 100), a)[30 * 200 + 55] and 1023 } / 1023f, 0.02f)
    }
}
