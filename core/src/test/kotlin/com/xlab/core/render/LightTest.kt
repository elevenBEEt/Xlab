package com.xlab.core.render

import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LightTest {
    private val w = 1020
    private val h = 765
    private val whole = Frame(0, 0, w, h)
    private fun picture(of: (Int, Int) -> Float) = PackedImage(w, h, IntArray(w * h) { of(it % w, it / w).let { v -> PackedImage.pack(v, v, v) } })

    private fun draw(src: PackedImage, light: LightMap?, native: Boolean, frame: Frame = whole) = IntArray(frame.width * frame.height).also { out ->
        renderPhoto(src, CubeLut.identity(33), Look("x", "X"), frame, 0f, 1, native, light) { y, rows, px -> px.copyInto(out, y * frame.width, 0, rows * frame.width) }
    }
    private fun red(p: Int) = p shr 16 and 255
    private fun green(p: Int) = p shr 8 and 255
    private fun blue(p: Int) = p and 255

    /** A lamp on a dark wall. */
    private val lamp = picture { x, y -> if (hypot(x - 500f, y - 380f) < 12f) 1f else 0.2f }

    @Test fun lampsGlowRedOnTheWallAroundThem() {
        val light = lightFor(lamp, whole, 0.35f, 0f, 1)
        for (native in listOf(false, true)) {
            val before = draw(lamp, null, native)
            val after = draw(lamp, light, native)
            val near = 380 * w + 516
            assertTrue("red ${red(after[near])}", red(after[near]) in red(before[near]) + 12..red(before[near]) + 110)
            assertTrue(red(after[near]) > green(after[near]) + 6 && green(after[near]) > blue(after[near]))
            // the lamp itself stays white
            val middle = after[380 * w + 500]
            assertTrue(red(middle) >= 254 && green(middle) >= 254 && blue(middle) >= 254)
            // and a twentieth of the picture away nothing has changed
            for (i in after.indices) if (hypot(i % w - 500f, i / w - 380f) > 12f + 0.05f * w) assertEquals("at ${i % w},${i / w}", before[i], after[i])
        }
    }

    @Test fun moreGlowIsMore() {
        fun at(glow: Float) = red(draw(lamp, lightFor(lamp, whole, glow, 0f, 1), true)[380 * w + 516])
        assertTrue(at(0.1f) < at(0.35f) && at(0.35f) < at(1f))
    }

    @Test fun wallsAndSkiesDoNotGlow() {
        // the brightest walls in the test photos were at 180 of 255
        for (v in listOf(0.3f, 180 / 255f, 225 / 255f)) assertNull("$v", lightFor(picture { x, _ -> if (x < 500) v else 0.2f }, whole, 1f, 0f, 1))
    }

    @Test fun aWindowStaysWhiteToItsEdge() {
        val room = picture { x, y -> if (x in 300..700 && y in 200..500) 1f else 0.45f }
        val out = draw(room, lightFor(room, whole, 0.35f, 0f, 1), true)
        for (y in 202..498) for (x in 302..698) assertTrue("$x $y", blue(out[y * w + x]) >= 253)
    }

    @Test fun withoutGlowAndLeakThereIsNothingToAdd() {
        assertNull(lightFor(lamp, whole, 0f, 0f, 1))
        assertArrayEquals(draw(lamp, null, true), draw(lamp, lightFor(lamp, whole, 0f, 0f, 1), true))
        val direct = PackedImage(lamp.width, lamp.height, null, com.xlab.core.NativeImage.directBytes(lamp.width * lamp.height * 4).also { buf ->
            buf.asIntBuffer().put(lamp.data)
        })
        assertNull(lightFor(direct, whole, 0f, 0f, 1))
        assertTrue(!direct.arrayHeld)
    }

    @Test fun eachPhotoHasItsOwnLeak() {
        val dark = picture { _, _ -> 0.3f }
        val a = lightFor(dark, whole, 0f, 0.6f, 5)
        assertNotNull(a)
        assertArrayEquals(a!!.data, lightFor(dark, whole, 0f, 0.6f, 5)!!.data, 0f)
        assertTrue(!a.data.contentEquals(lightFor(dark, whole, 0f, 0.6f, 6)!!.data))
        for (seed in 1..20) {
            val out = draw(dark, lightFor(dark, whole, 0f, 0.6f, seed), true)
            val changed = out.count { red(it) > 0.3f * 255 + 8 } / out.size.toFloat()
            assertTrue("seed $seed: $changed", changed in 0.04f..0.6f)
            assertTrue("seed $seed", out.all { red(it) >= green(it) && green(it) >= blue(it) })
        }
    }

    @Test fun nativeMatches() {
        val scene = picture { x, y -> if ((x / 60 + y / 50) % 7 == 0) 1f else 0.1f + 0.5f * x / w }
        for (frame in listOf(whole, Frame(30, 41, 901, 603))) {
            val light = lightFor(scene, frame, 0.5f, 0.3f, 3)
            val a = draw(scene, light, false, frame)
            val b = draw(scene, light, true, frame)
            assertTrue(a.indices.all { i -> listOf(0, 8, 16).all { abs((a[i] ushr it and 255) - (b[i] ushr it and 255)) <= 1 } })
        }
    }

    /** The map follows the size of the picture, so a small preview shows the glow of the full photo. */
    @Test fun aSmallCopyGlowsAsWide() {
        fun reach(scale: Int): Float {
            val sw = 510 * scale
            val sh = 382 * scale
            val src = PackedImage(sw, sh, IntArray(sw * sh) { if (hypot(it % sw / scale - 250f, it / sw / scale - 190f) < 8f) 0x3fffffff else PackedImage.pack(0.2f, 0.2f, 0.2f) })
            val f = Frame(0, 0, sw, sh)
            val out = IntArray(sw * sh)
            renderPhoto(src, CubeLut.identity(33), Look("x", "X"), f, 0f, 1, true, lightFor(src, f, 0.5f, 0f, 1)) { y, rows, px -> px.copyInto(out, y * sw, 0, rows * sw) }
            return (0 until sw).count { red(out[190 * scale * sw + it]) > 58 } / scale.toFloat()
        }
        assertEquals(reach(4), reach(1), 4f)
    }
}
