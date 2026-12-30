package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.half
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class RetouchTest {
    /** Cloth with stripes, lit from the left. */
    private fun cloth(w: Int = 600, h: Int = 450, spot: Boolean = false) = PackedImage(w, h, IntArray(w * h) { i ->
        val x = (i % w + 0.5f) / w
        val y = (i / w + 0.5f) / h
        val l = 0.35f + 0.35f * x + 0.06f * sin(y * 150f)
        if (spot && hypot((x - 0.5f) * 4 / 3, y - 0.5f) < 0.03f) PackedImage.pack(0.95f, 0.1f, 0.1f) else PackedImage.pack(l, l * 0.9f, l * 0.8f)
    })

    private val dab = Stroke(listOf(Spot(0.5f, 0.5f)), 0.04f, 0.3f)
    private fun off(a: PackedImage, b: PackedImage, inside: Float = 0.05f): Double {
        val w = a.width
        val of = a.data.indices.filter { hypot((it % w + 0.5f) / w - 0.5f, ((it / w + 0.5f) / a.height - 0.5f) * a.height / w) < inside }
        return of.sumOf { i -> (0..2).maxOf { abs((a.data[i] shr 10 * it and 1023) - (b.data[i] shr 10 * it and 1023)) }.toDouble() } / of.size / 1023
    }

    private fun with(p: Patch, src: PackedImage = cloth(spot = true)) = Worked(src).of(PhotoEdit(patches = listOf(p)))

    @Test fun cloningCopiesAndHealingAlsoFitsTheLight() {
        val clean = cloth()
        // from the brighter side
        val clone = with(Patch(PatchKind.CLONE, dab, 0.3f, 0f))
        val heal = with(Patch(PatchKind.HEAL, dab, 0.3f, 0f))
        println("spot ${off(cloth(spot = true), clean)}, cloned ${off(clone, clean)}, healed ${off(heal, clean)}")
        assertEquals(0.35 * 0.3, off(clone, clean, 0.02f), 0.02)
        assertTrue(off(heal, clean) < 0.02)
        assertEquals("half as strong", off(clone, cloth(spot = true), 0.02f) / 2, off(with(Patch(PatchKind.CLONE, dab, 0.3f, 0f, 0.5f)), cloth(spot = true), 0.02f), 0.01)
    }

    @Test fun removingFindsTheStripesAgain() {
        val r = with(Patch(PatchKind.REMOVE, dab))
        println("removed ${off(r, cloth())}")
        assertTrue("${off(r, cloth())}", off(r, cloth()) < 0.035)
        // no red is left
        assertTrue(r.data.maxOf { (it ushr 20) - (it shr 10 and 1023) } < 150)
    }

    @Test fun aSourceIsFoundOnTheSameCloth() {
        val p = PackedImage(600, 450, cloth(spot = true).data.also { d -> for (i in d.indices) if (i % 600 > 330) d[i] = PackedImage.pack(0.1f, 0.6f, 0.2f) })
        for (kind in listOf(PatchKind.HEAL, PatchKind.CLONE)) {
            val (dx, dy) = sourceFor(dab, p, kind)
            assertTrue("$dx $dy", hypot(dx, dy * 0.75f) > 0.07f && 0.5f + dx + 0.04f < 0.56f)
            assertTrue(off(with(Patch(kind, dab, dx, dy), p), cloth()) < 0.05)
        }
        // near a corner it has to be inside of the photo
        val edge = Stroke(listOf(Spot(0.02f, 0.02f)), 0.05f)
        val (dx, dy) = sourceFor(edge, cloth(), PatchKind.HEAL)
        assertTrue("$dx $dy", 0.02f + dx - 0.05f >= -0.01f && 0.02f + dy >= 0f)
    }

    @Test fun nothingOutsideOfTheStrokeChanges() {
        val src = cloth(spot = true)
        for (kind in PatchKind.entries) {
            val r = with(Patch(kind, dab, 0.2f, 0.1f), src)
            for (i in src.data.indices) if (hypot((i % 600) / 600f - 0.5f, ((i / 600) / 450f - 0.5f) * 0.75f) > 0.045f) assertEquals(src.data[i], r.data[i])
        }
    }

    @Test fun strokesAtTheEdgeAndTooLargeOnesDoNotBreakIt() {
        for (s in listOf(dab.copy(points = listOf(Spot(0f, 0f))), dab.copy(points = listOf(Spot(1f, 1f), Spot(0.9f, 1f))), dab.copy(size = 1f), dab.copy(points = emptyList()), dab.copy(size = 0.001f))) for (k in PatchKind.entries) {
            val (dx, dy) = sourceFor(s, cloth(200, 150), k)
            with(Patch(k, s, dx, dy), cloth(200, 150))
        }
    }

    /** The gap is worked out in the small copy, so every size of the photo gets the same filling. */
    @Test fun aLargerPhotoIsFilledLikeItsSmallCopy() {
        val large = cloth(1200, 900, true)
        val small = large.half()
        val e = PhotoEdit(patches = listOf(Patch(PatchKind.REMOVE, dab)))
        val f = Fillings(small)
        val a = Worked(large, f).of(e).half()
        val b = Worked(small, f).of(e)
        assertTrue("${off(a, b)}", off(a, b) < 0.02)
    }

    @Test fun howLongItTakes() {
        val p = cloth(900, 675, true)
        val wide = Stroke(listOf(Spot(0.4f, 0.5f), Spot(0.6f, 0.5f)), 0.05f)
        val a = System.nanoTime()
        fillingFor(wide, p)
        val b = System.nanoTime()
        sourceFor(wide, p, PatchKind.HEAL)
        println("retouching: a gap of 200 by 90 pixels ${(b - a) / 1_000_000} ms, a source ${(System.nanoTime() - b) / 1_000_000} ms")
    }
}

class LensBlurTest {
    private fun lamps(w: Int, h: Int) = PackedImage(w, h, IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        if (hypot((x % 90) - 45f, (y % 90) - 45f) < 2.5f) PackedImage.pack(1f, 0.95f, 0.8f) else if (x % 30 < 3) PackedImage.pack(0.4f, 0.4f, 0.4f) else PackedImage.pack(0.1f, 0.12f, 0.15f)
    })

    @Test fun nativeMatches() {
        assumeTrue(NativeImage.available)
        for ((k, b) in Bokeh.entries.withIndex()) for ((w, h) in listOf(301 to 203, 1500 to 60)) {
            val blur = Blur(1f, b, 0.8f, k % 2 == 0, if (k % 2 == 0) Blur.ROUND else Blur.LINE, if (k % 2 == 0) Blur.RAMP else listOf(0f, 0.2f, 0.4f, 0.8f))
            val slow = blurred(lamps(w, h), blur, native = false)
            val fast = blurred(lamps(w, h), blur, native = true)
            val off = slow.data.indices.maxOf { i -> listOf(0, 10, 20).maxOf { abs((slow.data[i] shr it and 1023) - (fast.data[i] shr it and 1023)) } }
            assertTrue("$b $off", off <= 4)
        }
    }

    @Test fun theFocusStaysAsItWasAndTheRestIsSoft() {
        val p = lamps(900, 600)
        val q = blurred(p, Blur(1f))
        for (y in 260..340) for (x in 380..520) assertEquals(p[y * 900 + x], q[y * 900 + x])
        val soft = blurred(p, Blur(1f, lights = 0f))
        fun rough(p: PackedImage) = (20..200).sumOf { abs((p[30 * 900 + it] and 1023) - (p[30 * 900 + it - 1] and 1023)) }
        assertTrue("${rough(soft)} of ${rough(p)}", rough(soft) < 0.3 * rough(p))
        assertTrue(blurred(p, Blur(0f)) === p)
    }

    @Test fun brightSpotsBecomeDiscsOfTheirShape() {
        val dark = PackedImage(1000, 1000, IntArray(1_000_000) { i -> if (hypot(i % 1000 - 500f, i / 1000 - 500f) < 3f) PackedImage.pack(1f, 1f, 1f) else PackedImage.pack(0.05f, 0.05f, 0.05f) })
        val everywhere = Blur(1f, lights = 1f, round = false, v = Blur.LINE, ramp = listOf(0.98f, 0.99f, 0.995f, 1f), more = listOf(Stroke(listOf(Spot(0.5f, 0.5f)), 0.2f, 0f)))
        fun at(b: Bokeh, dx: Int, dy: Int = 0) = (blurred(dark, everywhere.copy(bokeh = b))[(500 + dy) * 1000 + 500 + dx] and 1023) / 1023f
        // 30 pixels wide
        assertTrue(at(Bokeh.CIRCLE, 15) > 0.12f && abs(at(Bokeh.CIRCLE, 15) - at(Bokeh.CIRCLE, 0)) < 0.05f)
        assertEquals(0.05f, at(Bokeh.CIRCLE, 42), 0.01f)
        assertTrue(at(Bokeh.BUBBLE, 24) > at(Bokeh.BUBBLE, 0) + 0.03f)
        assertTrue(at(Bokeh.RING, 24) > at(Bokeh.RING, 0) + 0.1f)
        // light that is spread over its opening is brighter than without the extra for lights
        assertTrue(at(Bokeh.CIRCLE, 0) > (blurred(dark, everywhere.copy(lights = 0f))[500 * 1000 + 500] and 1023) / 1023f + 0.05f)
        val corners = (0 until 72).map { k -> Math.toRadians(k * 5.0).let { at(Bokeh.BLADES, (26 * kotlin.math.cos(it)).toInt(), (26 * sin(it)).toInt()) } }
        assertTrue("five corners", corners.max() > corners.min() + 0.06f)
    }

    @Test fun byHandItStaysSharpOrGetsSofter() {
        val p = lamps(900, 600)
        val spot = Stroke(listOf(Spot(0.1f, 0.1f)), 0.06f, 0.2f)
        assertEquals(0f, focusOf(Blur(1f, sharp = listOf(spot)), p).let { it.v[(0.1f * it.height).toInt() * it.width + (0.1f * it.width).toInt()] }, 0.01f)
        val middle = spot.copy(points = listOf(Spot(0.5f, 0.5f)))
        assertEquals(1f, focusOf(Blur(1f, more = listOf(middle)), p).let { it.v[it.height / 2 * it.width + it.width / 2] }, 0.01f)
        // near blurs too along a plane
        val plane = focusOf(Blur(1f, round = false, v = Blur.LINE, ramp = listOf(0f, 0.3f, 0.5f, 1f)), p)
        fun row(y: Float) = plane.v[(y * (plane.height - 1)).toInt() * plane.width]
        assertTrue(row(1f) > 0.95f && row(0.6f) < 0.01f && row(0f) > 0.95f)
    }

    @Test fun howLongItTakes() {
        assumeTrue(NativeImage.available)
        val p = lamps(4000, 3000)
        val a = System.nanoTime()
        blurred(p, Blur(1f))
        println("lens blur on 12 MP: ${(System.nanoTime() - a) / 1_000_000} ms")
    }
}
