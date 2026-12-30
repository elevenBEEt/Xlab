package com.xlab.core.render

import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartTest {
    @Test fun pixelsAndPlaceAgree() {
        val frame = Frame(20, 10, 200, 100)
        for (border in listOf(0, 10)) {
            val pixels = Part(0.25f, 0.5f, 0.5f, 1f).pixels(frame, border)!!
            val back = Part.of(pixels, frame, border)
            assertEquals(0.25f, back.left, 0.006f)
            assertEquals(0.5f, back.right, 0.006f)
            assertEquals(0.5f, back.top, 0.012f)
            assertEquals(if (border == 0) 1f else 110f / 120f, back.bottom, 1e-5f)
        }
        // nothing but border
        assertNull(Part(0f, 0f, 0.02f, 1f).pixels(frame, 10))
        assertEquals(Part(0f, 0.1f, 0.6f, 0.9f), Part(0.1f, 0.2f, 0.5f, 0.8f).let { it.wider(0.25f) }.let { Part(it.left, Math.round(it.top * 100) / 100f, it.right, Math.round(it.bottom * 100) / 100f) }.copy(top = 0.1f, bottom = 0.9f))
    }

    @Test fun someRowsAreThoseOfTheWholePicture() {
        val src = PackedImage(300, 200, IntArray(60_000) { (it * 7919) and 0x3fffffff })
        val look = Look("x", "X", grain = 0.5f, vignette = 0.6f)
        val frame = Frame(10, 6, 280, 180)
        for (native in listOf(false, com.xlab.core.NativeImage.available)) {
            val whole = IntArray(280 * 180)
            renderPhoto(src, CubeLut.identity(9), look, frame, 0.25f, 5, native) { y, _, p -> p.copyInto(whole, y * 280) }
            val some = IntArray(280 * 70)
            renderPhoto(src, CubeLut.identity(9), look, frame, 0.25f, 5, native, rows = 41 until 111) { y, _, p -> p.copyInto(some, (y - 41) * 280) }
            assertArrayEquals(whole.copyOfRange(41 * 280, 111 * 280), some)
        }
    }
}
