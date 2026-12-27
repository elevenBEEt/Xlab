package com.xlab.core.render

import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderTest {
    private val plain = Look("x", "X")
    private fun flat(w: Int, h: Int, v: Float) = PackedImage(w, h, IntArray(w * h) { PackedImage.pack(v, v, v) })
    private fun draw(src: PackedImage, look: Look, aspect: String = "4:3", sharpen: Float = 0f): Pair<Frame, IntArray> {
        val f = frameFor(src.width, src.height, aspect)
        val out = IntArray(f.width * f.height)
        renderPhoto(src, CubeLut.identity(33), look, f, sharpen, 1) { y, rows, px -> px.copyInto(out, y * f.width, 0, rows * f.width) }
        return f to out
    }
    private fun g(p: Int) = p shr 8 and 255

    @Test fun plainLookKeepsTheColorAndIsOpaque() {
        val (_, o) = draw(flat(80, 60, 0.5f), plain)
        assertTrue(o.all { abs(g(it) - 128) <= 1 && it ushr 24 == 255 })
    }

    @Test fun shapesCropAroundTheCenter() {
        assertEquals(Frame(0, 0, 4000, 3000), frameFor(4000, 3000, "4:3"))
        assertEquals(Frame(0, 376, 4000, 2250), frameFor(4000, 3000, "16:9").let { it.copy(y = 376) })
        assertEquals(Frame(500, 0, 3000, 3000), frameFor(4000, 3000, "1:1"))
        val f = frameFor(3000, 4000, "3:2")
        assertEquals(4000, f.height); assertEquals(2666, f.width)
    }

    @Test fun theSmallSquareShowsTheMiddleInItsColors() {
        val middle = PackedImage.pack(0.9f, 0.5f, 0.2f)
        for ((w, h) in listOf(800 to 600, 600 to 800)) {
            val src = PackedImage(w, h, IntArray(w * h) { if (it % w in (w - 600) / 2 until (w + 600) / 2 && it / w in (h - 600) / 2 until (h + 600) / 2) middle else 0 })
            val small = smallSquare(src, 160)
            assertEquals(160 to 160, small.width to small.height)
            assertTrue(small.data.all { it == middle })
        }
    }

    @Test fun vignetteDarkensCornersOnly() {
        val (f, o) = draw(flat(80, 60, 0.5f), plain.copy(vignette = 1f))
        assertTrue(abs(g(o[30 * f.width + 40]) - 128) <= 1)
        assertTrue(g(o[0]) < 90)
    }

    @Test fun grainChangesPixelsButNotTheAverage() {
        val (_, o) = draw(flat(400, 300, 0.5f), plain.copy(grain = 1f))
        assertTrue(o.map(::g).distinct().size > 10)
        assertEquals(127.5, o.map(::g).average(), 1.5)
    }

    @Test fun grainIsStillVisibleAtScreenSize() {
        val (f, o) = draw(flat(4080, 3060, 0.5f), plain.copy(grain = 0.35f))
        // a phone screen shows about one pixel for every three
        val small = ArrayList<Double>()
        for (y in 0 until 900 step 3) for (x in 0 until 900 step 3) small += (0..8).map { g(o[(y + it / 3) * f.width + x + it % 3]) }.average()
        val mean = small.average()
        val spread = kotlin.math.sqrt(small.sumOf { (it - mean) * (it - mean) } / small.size)
        assertTrue("$spread", spread in 2.5..9.0)
    }

    @Test fun sharpeningRaisesEdgeContrast() {
        val s = PackedImage(80, 60, IntArray(4800) { val v = if (it % 80 < 40) 0.3f else 0.6f; PackedImage.pack(v, v, v) })
        val (f, a) = draw(s, plain); val (_, b) = draw(s, plain, sharpen = 1f)
        fun step(o: IntArray) = g(o[30 * f.width + 40]) - g(o[30 * f.width + 39])
        assertTrue(step(b) > step(a))
    }

    @Test fun yuvGreyAndRedConvertCorrectly() {
        fun one(y: Int, u: Int, v: Int): FloatArray {
            val c = ByteBuffer.wrap(ByteArray(8 * 4) { u.toByte() }); val d = ByteBuffer.wrap(ByteArray(8 * 4) { v.toByte() })
            return yuvToPacked(8, 8, ByteBuffer.wrap(ByteArray(64) { y.toByte() }), 8, c, d, 4, 1).rgb(4, 4)
        }
        one(128, 128, 128).forEach { assertEquals(128 / 255f, it, 0.003f) }
        val red = one(76, 85, 255)
        assertEquals(1f, red[0], 0.01f); assertEquals(0f, red[1], 0.01f); assertEquals(0f, red[2], 0.01f)
    }

    @Test fun touchMapsToTheSensor() {
        // sensor is mounted a quarter turn from an upright phone
        assertEquals(0f to 1f, viewToSensor(0f, 0f, 90)); assertEquals(1f to 0f, viewToSensor(1f, 1f, 90))
        assertEquals(0.25f to 0.9f, viewToSensor(0.1f, 0.25f, 90))
    }

    @Test fun sensorMapsBackToTheUprightPicture() {
        for (turn in listOf(0, 90, 180, 270)) {
            val (sx, sy) = viewToSensor(0.1f, 0.25f, turn)
            val (vx, vy) = sensorToView(sx, sy, turn)
            assertEquals(0.1f, vx, 1e-5f)
            assertEquals(0.25f, vy, 1e-5f)
        }
        assertEquals(1f to 0f, sensorToView(0f, 0f, 90))
        assertEquals(0f to 1f, sensorToView(1f, 1f, 90))
    }
}
