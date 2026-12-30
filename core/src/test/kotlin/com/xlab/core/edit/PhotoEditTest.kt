package com.xlab.core.edit

import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.xlab.core.look.curveThrough
import kotlin.random.Random

class PhotoEditTest {
    private val full = PhotoEdit(
        "classic-chrome", 0.7f,
        Adjust(
            1.25f, 0.1f, -0.2f, 0.3f, -0.4f, 0.5f, -0.6f, 0.7f, -0.8f, 0.9f,
            Curves(all = listOf(0f to 0.05f, 0.4f to 0.5f, 1f to 1f), blue = listOf(0f to 0f, 1f to 0.8f)),
            List(8) { Mix(it / 10f, -it / 10f, 0.05f) },
        ),
        Edit(3, -4.5f, "1:1", 1.5f, 0.4f, 0.6f), Extras(0.5f, "white", true, "soft"), neutral = true,
    )

    @Test fun everyValueComesBackFromAFile() {
        assertEquals(full, parsePhotoEdit(full.toText()))
        assertEquals(PhotoEdit(), parsePhotoEdit(PhotoEdit().toText()))
        // it is kept in a line of plain letters inside the photo
        assertTrue(full.toText().all { it in ' '..'~' })
    }

    @Test fun nonsenseIsNoEdit() {
        assertNull(parsePhotoEdit(""))
        assertNull(parsePhotoEdit("ISO 400 | shutter 1/50"))
        val odd = parsePhotoEdit("Xlab edit 1;exposure=99;contrast=NaN;curve=1:1,x:2;mixer.0=5,5;shape=77:0;border=pink;from=later")!!
        assertEquals(5f, odd.adjust.exposure, 0f)
        assertEquals(PhotoEdit(adjust = Adjust(exposure = 5f)), odd)
    }

    @Test fun aPresetTakesColorsAndLeavesTheCutAndTheExtras() {
        val photo = PhotoEdit(cut = Edit(shape = "16:9", angle = 2f), extras = Extras(border = "black"))
        val after = photo.withColorsOf(full)
        assertEquals(full.adjust, after.adjust)
        assertEquals("classic-chrome", after.film)
        assertEquals(photo.cut, after.cut)
        assertEquals(photo.extras, after.extras)
        assertEquals(after, after.withColorsOf(full))
    }

    @Test fun oneDragIsOneStepBack() {
        var h = History(0)
        for (v in 1..5) h = h.put(v, "exposure")
        assertEquals(5, h.now)
        assertEquals(0, h.undo().now)
        h = h.settled()
        for (v in 6..8) h = h.put(v, "exposure")
        assertEquals(5, h.undo().now)
        assertEquals(8, h.undo().redo().now)
        // another slider is another step, even without a pause
        h = h.put(9, "contrast")
        assertEquals(8, h.undo().now)
    }

    @Test fun aNewChangeAfterUndoForgetsWhatWasUndone() {
        val h = History(0).put(1, "a").put(2, "b").undo().put(3, "b")
        assertFalse(h.canRedo)
        assertEquals(1, h.undo().now)
        assertFalse(History(0).canUndo)
        assertEquals(0, History(0).undo().redo().now)
        // a change to the same value is none
        // what comes back to where it began was no step, and the one before stays its own
        val back = History(0).put(1, "a").settled().put(2, "a").put(1, "a")
        assertEquals(0, back.undo().now)
        assertFalse(back.undo().canUndo)
        assertEquals(1, back.put(3, "a").undo().now)
        // a long evening of brush strokes can be taken back, but not without end
        var long = (1..500).fold(History(0)) { a, n -> a.put(n, "$n") }
        var steps = 0
        while (long.canUndo) { long = long.undo(); steps++ }
        assertEquals(200, steps)
        assertFalse(History(0).put(0, "a").canUndo)
    }

    @Test fun pointsOfACurveStayInOrder() {
        val straight = emptyList<Pair<Float, Float>>()
        val (one, at) = straight.withPoint(0.5f, 0.6f)!!
        assertEquals(listOf(0f to 0f, 0.5f to 0.6f, 1f to 1f), one)
        assertEquals(1, at)
        // it cannot pass its neighbours, and ends stay at the ends
        assertEquals(1f - CURVE_GAP, one.moved(1, 3f, 0.7f)[1].first, 1e-6f)
        assertEquals(0.3f to 0.2f, one.moved(0, 0.3f, 0.2f)[0])
        // back to straight counts as unchanged
        assertEquals(straight, one.without(1))
        // ends are kept
        assertEquals(one, one.without(0))
    }

    @Test fun noTwoPointsOfACurveEverShareAPlace() {
        val tight = listOf(0f to 0f, 0.5f to 0f, 0.52f to 1f, 1f to 1f)
        assertNull(tight.withPoint(0.51f, 0.5f))
        // a point without room, as a file could hold one, goes up and down but not sideways
        val crowded = listOf(0f to 0f, 0.5f to 0f, 0.51f to 0.5f, 0.52f to 1f, 1f to 1f)
        assertEquals(0.51f to 0.7f, crowded.moved(2, 0.9f, 0.7f)[2])
        val r = Random(9)
        var p: Points = emptyList()
        repeat(20_000) { step ->
            val at = r.nextInt(p.shown().size)
            p = when (r.nextInt(8)) {
                in 0..2 -> p.withPoint(r.nextFloat(), r.nextFloat())?.first ?: p
                7 -> p.without(at)
                else -> p.moved(at, r.nextFloat() * 1.4f - 0.2f, r.nextFloat() * 1.4f - 0.2f)
            }
            for ((a, b) in p.shown().zipWithNext()) assertTrue("step $step: ${p.shown()}", b.first - a.first > CURVE_GAP * 0.99f)
            val curve = curveThrough(p.shown())
            for (i in 0..20) assertTrue("step $step", curve(i / 20f).isFinite())
        }
    }

    /** The line and the colors were written by version 0.58 itself. Copies that are on the phone must never look different. */
    @Test fun aCopySavedWithAnOlderVersionOpensAsItWas() {
        val line = "Xlab edit 1;start=neutral;film=gold;strength=0.6;exposure=0.5;contrast=0.3;whites=0.2;blacks=-0.1;temperature=0.4;tint=-0.2;vibrance=0.3;saturation=0.15;curve.all=0.0:0.05,0.5:0.6,1.0:1.0;curve.blue=0.0:0.0,0.4:0.35,1.0:0.9;mixer.5=0.2,-0.4,0.1;quarter=1;angle=2.5;shape=1:1;zoom=1.5;x=0.4;y=0.6;glow=0.5;border=white;date=true;leak=strong"
        val e = parsePhotoEdit(line)!!
        val a = Adjust(0.5f, 0.3f, 0f, 0f, 0.2f, -0.1f, 0.4f, -0.2f, 0.3f, 0.15f).copy(curves = Curves(listOf(0f to 0.05f, 0.5f to 0.6f, 1f to 1f), blue = listOf(0f to 0f, 0.4f to 0.35f, 1f to 0.9f)), mixer = List(8) { if (it == 5) Mix(0.2f, -0.4f, 0.1f) else Mix() })
        assertEquals(PhotoEdit("gold", 0.6f, a, com.xlab.core.render.Edit(quarter = 1, angle = 2.5f, shape = "1:1", zoom = 1.5f, x = 0.4f, y = 0.6f), com.xlab.core.render.Extras(glow = 0.5f, border = "white", date = true, leak = "strong"), true), e)
        assertEquals(line, e.toText())
        assertEquals(Adjust(highlights = -0.4f, shadows = 0.7f), parsePhotoEdit("Xlab edit 1;highlights=-0.4;shadows=0.7")!!.adjust)
        val colors = EditColor(e.copy(film = ""), Films(null, null))
        for ((from, to) in listOf(
            floatArrayOf(0.1f, 0.12f, 0.2f) to floatArrayOf(0.17720272f, 0.18670955f, 0.21897969f), floatArrayOf(0.7f, 0.5f, 0.4f) to floatArrayOf(0.905384f, 0.631118f, 0.38980904f),
            floatArrayOf(0.2f, 0.4f, 0.8f) to floatArrayOf(0.4101571f, 0.51983213f, 0.761337f), floatArrayOf(0.9f, 0.9f, 0.85f) to floatArrayOf(0.9706306f, 0.9655843f, 0.80505776f),
            floatArrayOf(0.3f, 0.5f, 0.2f) to floatArrayOf(0.38709503f, 0.7091034f, 0.13225774f),
        )) org.junit.Assert.assertArrayEquals(to, from.also { colors.paint(it) }, 1e-4f)
    }

    @Test fun theHistogramCountsEachColor() {
        // three quarters dark red, one quarter bright blue, and what is lost at the ends does not make the rest flat
        val (all, r, g, b) = histograms(IntArray(400) { if (it < 300) 0xff800000.toInt() else 0xff0000c0.toInt() })
        assertEquals(listOf(64, 64, 64, 64), listOf(all, r, g, b).map { it.size })
        assertEquals(1f, r[32], 0f)
        assertEquals(1f / 3, b[48], 1e-4f)
        assertEquals(0f, r[48] + b[32] + g[32], 0f)
        assertEquals(1f, g[0], 0f)
    }

    @Test fun aFreeFrameIsKept() {
        val e = PhotoEdit(cut = com.xlab.core.render.Edit(shape = "free", x = 0.4f, y = 0.55f, wide = 0.5f, high = 0.75f))
        val line = "Xlab edit 1;shape=free;x=0.4;y=0.55;wide=0.5;high=0.75"
        assertEquals(line, e.toText())
        assertEquals(e, parsePhotoEdit(line))
        assertEquals(Edit.LEAST, parsePhotoEdit("Xlab edit 1;shape=free;wide=0;high=7")!!.cut.wide, 0f)
    }
}
