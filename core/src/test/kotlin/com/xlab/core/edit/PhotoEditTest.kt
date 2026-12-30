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
        assertTrue(after.sameColorsAs(full))
        assertFalse(photo.sameColorsAs(full))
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
}
