package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.half
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LocalLightTest {
    private val both = Adjust(highlights = -1f, shadows = 1f)

    private fun picture(w: Int, h: Int, color: (x: Int, y: Int) -> FloatArray) = PackedImage(w, h, IntArray(w * h) { i -> color(i % w, i / w).let { PackedImage.pack(it[0], it[1], it[2]) } })
    private fun grey(w: Int, h: Int, v: (x: Int, y: Int) -> Float) = picture(w, h) { x, y -> v(x, y).let { floatArrayOf(it, it, it) } }
    private fun PackedImage.at(x: Int, y: Int) = data[y * width + x].let { floatArrayOf((it ushr 20) / 1023f, (it shr 10 and 1023) / 1023f, (it and 1023) / 1023f) }
    private fun flat(a: Adjust, vararg p: Float) = locallyLit(picture(160, 120) { _, _ -> p }, a).at(80, 60)

    /** How far fine stripes swing around [middle], after the change. */
    private fun swing(a: Adjust, middle: Float, by: Float = 0.04f): Float {
        val made = locallyLit(grey(400, 300) { x, _ -> middle + if (x / 3 % 2 == 0) by else -by }, a)
        val row = List(120) { made.at(140 + it, 150)[1] }
        return (row.max() - row.min()) / 2
    }

    @Test fun withoutHighlightsAndShadowsNothingIsMade() {
        val p = grey(40, 30) { x, _ -> x / 40f }
        assertSame(p, locallyLit(p, Adjust(exposure = 2f, whites = 1f)))
    }

    @Test fun eachWorksWhereItSays() {
        fun change(a: Adjust, v: Float) = flat(a, v, v, v)[0] - v
        assertTrue(change(Adjust(shadows = 1f), 0.25f) > 0.1f)
        assertTrue(change(Adjust(shadows = -1f), 0.25f) < -0.05f)
        assertTrue(abs(change(Adjust(shadows = 1f), 0.85f)) < 0.02f)
        assertTrue(change(Adjust(highlights = -1f), 0.75f) < -0.05f)
        assertTrue(change(Adjust(highlights = 1f), 0.75f) > 0.05f)
        assertTrue(abs(change(Adjust(highlights = -1f), 0.15f)) < 0.02f)
        for (a in listOf(both, Adjust(highlights = 1f, shadows = -1f))) for (v in listOf(0f, 1f)) assertEquals("$a", v, flat(a, v, v, v)[0], 0.002f)
    }

    /** The reason for all this: one curve for the whole picture squeezed the middle flat. */
    @Test fun bothAtTheirEndsKeepTheFoldsInCloth() {
        for (v in listOf(0.25f, 0.4f, 0.5f, 0.6f, 0.75f)) {
            val kept = swing(both, v) / 0.04f
            println("both at 100, stripes at $v keep $kept")
            assertTrue("$v keeps $kept", kept > 0.75f)
        }
    }

    @Test fun aHardEdgeGetsNoGlow() {
        // a dark room beside a bright window
        val made = locallyLit(grey(600, 400) { x, _ -> if (x < 300) 0.15f else 0.85f }, both)
        val dark = made.at(20, 200)[0]
        val bright = made.at(580, 200)[0]
        val off = (0 until 600).maxOf { x -> abs(made.at(x, 200)[0] - if (x < 300) dark else bright) }
        println("beside a hard edge the light is off by ${off * 255} levels")
        assertTrue("$off", off < 0.04f)
        assertTrue("$dark $bright", dark > 0.2f && bright < 0.82f)
    }

    @Test fun neitherColorNorOrderIsLost() {
        val r = Random(4)
        for (a in listOf(both, Adjust(highlights = 1f, shadows = -1f), Adjust(exposure = -3f, shadows = 1f), Adjust(exposure = 3f, highlights = -1f))) {
            val noise = picture(200, 150) { _, _ -> FloatArray(3) { r.nextFloat() } }
            val made = locallyLit(noise, a)
            for (i in 0 until 200 * 150 step 7) {
                val p = noise.at(i % 200, i / 200)
                val q = made.at(i % 200, i / 200)
                for (c in 0..2) for (d in 0..2) if (p[c] > p[d] + 0.01f) assertTrue("$a ${p.toList()} ${q.toList()}", q[c] >= q[d])
            }
        }
        fun color(p: FloatArray) = (p.max() - p.min()) / p.max()
        for (p in listOf(floatArrayOf(0.3f, 0.12f, 0.1f), floatArrayOf(0.12f, 0.25f, 0.1f), floatArrayOf(0.1f, 0.15f, 0.3f))) assertTrue(color(flat(Adjust(shadows = 1f), *p)) > 0.85f * color(p))
        for (p in listOf(floatArrayOf(0.85f, 0.6f, 0.5f), floatArrayOf(0.5f, 0.65f, 0.85f))) assertTrue(color(flat(Adjust(highlights = -1f), *p)) > 0.85f * color(p))
    }

    /** What counts as a shadow is what the person sees after Exposure, and a dark photo must not break it. */
    @Test fun exposureMovesWhatCountsAsAShadow() {
        fun gain(stops: Float) = flat(Adjust(exposure = stops, shadows = 1f), 0.5f, 0.5f, 0.5f)[0]
        assertTrue("${gain(-2f)} ${gain(0f)} ${gain(2f)}", gain(-2f) > gain(0f) + 0.05f && gain(0f) > gain(2f) + 0.02f)
    }

    private fun scene(w: Int, h: Int) = Random(9).let { r ->
        picture(w, h) { x, y ->
            val u = x / w.toFloat()
            val v = y / h.toFloat()
            val base = if (u > 0.6f && v < 0.5f) 0.88f else 0.12f + 0.35f * v
            FloatArray(3) { (base * (1f - 0.12f * it) + 0.05f * sin(40f * u + it) + 0.02f * (r.nextFloat() - 0.5f)).coerceIn(0f, 1f) }
        }
    }

    @Test fun nativeMatches() {
        assumeTrue(NativeImage.available)
        for ((w, h) in listOf(640 to 480, 301 to 407, 37 to 5)) for (a in listOf(both, Adjust(exposure = 1.5f, highlights = 0.6f, shadows = -0.7f))) {
            val p = scene(w, h)
            val slow = locallyLit(p, a, native = false)
            val fast = locallyLit(p, a, native = true)
            for (i in p.data.indices) for (s in listOf(0, 10, 20)) assertTrue(abs((slow.data[i] shr s and 1023) - (fast.data[i] shr s and 1023)) <= 1)
        }
    }

    @Test fun itCanBeDoneInPlaceAndRemembersWhatItMade() {
        val p = scene(320, 240)
        val made = locallyLit(p, both)
        val copy = PackedImage(p.width, p.height, p.data.copyOf())
        assertSame(copy, locallyLit(copy, both, into = copy))
        assertArrayEquals(made.data, copy.data)
        val kept = Worked(p)
        assertSame(p, kept.of(PhotoEdit(adjust = Adjust())))
        assertArrayEquals(made.data, kept.of(PhotoEdit(adjust = both)).data)
        // other sliders ask for nothing new
        assertSame(kept.of(PhotoEdit(adjust = both)), kept.of(PhotoEdit(adjust = both.copy(whites = 1f, saturation = 1f))))
        // each of the three on its own, one after the other
        for (next in listOf(both.copy(exposure = 1f), both, both.copy(shadows = 0.4f), both.copy(highlights = -0.3f, shadows = 0.4f))) assertArrayEquals("$next", locallyLit(p, next).data, kept.of(PhotoEdit(adjust = next)).data)
        assertArrayEquals(made.data, kept.of(PhotoEdit(adjust = both)).data)
    }

    /** The preview is smaller than what is saved, and has to promise the same. */
    @Test fun aSmallerCopyLooksTheSame() {
        val large = scene(2000, 1500)
        val small = locallyLit(large.half(), both)
        val same = locallyLit(large, both).half()
        val off = small.data.indices.sumOf { abs((small.data[it] shr 10 and 1023) - (same.data[it] shr 10 and 1023)).toDouble() } / small.data.size * 255 / 1023
        println("the preview differs from the photo by $off levels")
        assertTrue("$off", off < 1.0)
    }

    @Test fun howLongItTakes() {
        assumeTrue(NativeImage.available)
        val p = scene(4000, 3000)
        locallyLit(p, both)
        val start = System.nanoTime()
        locallyLit(p, both)
        println("a photo of 12 MP in ${(System.nanoTime() - start) / 1_000_000} ms")
    }
}
