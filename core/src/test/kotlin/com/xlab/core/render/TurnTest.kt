package com.xlab.core.render

import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.edit.shapes
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnTest {
    private fun scene(w: Int, h: Int) = PackedImage(w, h, IntArray(w * h) { PackedImage.pack(0.2f + 0.6f * (it % w) / w, 0.2f + 0.6f * (it / w) / h, 0.5f + 0.3f * sin(it % w * 0.2f)) })

    @Test fun halfIsTheAverageOfFour() {
        val p = PackedImage(4, 2, intArrayOf(0x3fffffff, 0, 1023 shl 10, 1023 shl 10, 0, 0x3fffffff, 1023 shl 10, 1023 shl 10))
        val h = p.half()
        assertEquals(2 to 1, h.width to h.height)
        assertEquals(0.5f, h.rgb(0, 0)[0], 0.002f); assertEquals(0.5f, h.rgb(0, 0)[2], 0.002f)
        assertEquals(0f to 1f, h.rgb(1, 0)[0] to h.rgb(1, 0)[1])
    }

    @Test fun notTurningChangesNothing() = scene(120, 90).let { assertArrayEquals(it.data, turned(it, 0, 0f).data) }

    @Test fun fourQuartersAreAWholeTurn() {
        val p = scene(120, 90)
        val once = turned(p, 1, 0f)
        assertEquals(90 to 120, once.width to once.height)
        // what was on the left is on top
        assertEquals(p.data[89 * 120], once.data[0])
        var all = p
        repeat(4) { all = turned(all, 1, 0f) }
        assertArrayEquals(p.data, all.data)
        assertArrayEquals(turned(once, 1, 0f).data, turned(p, 2, 0f).data)
        assertArrayEquals(turned(p, 3, 0f).data, turned(turned(p, 2, 0f), 1, 0f).data)
    }

    @Test fun noEmptyCornersAndTheSameShape() {
        val white = PackedImage(400, 300, IntArray(120_000) { 0x3fffffff })
        for (angle in listOf(-15f, -7f, -1f, 0.4f, 3f, 15f)) for (native in listOf(false, true)) {
            val t = turned(white, 0, angle, native)
            assertTrue("$angle", t.data.all { it == 0x3fffffff })
            assertEquals("$angle", 4f / 3, t.width / t.height.toFloat(), 0.03f)
            assertEquals(0, (t.width or t.height) and 1)
            assertTrue("$angle ${t.width}", t.width > 400 * (if (abs(angle) > 10) 0.6f else 0.8f))
        }
    }

    @Test fun aSlantedLineComesOutStraight() {
        // the horizon falls to the right by five degrees, so the picture has to turn to the left
        val a = Math.toRadians(5.0)
        val p = PackedImage(400, 300, IntArray(120_000) { if ((it / 400 - 150) * cos(a) > (it % 400 - 200) * sin(a)) 0 else 0x3fffffff })
        val t = turned(p, 0, -5f)
        fun horizon(x: Int) = (0 until t.height).first { t.rgb(x, it)[1] < 0.5f }
        assertEquals(horizon(10).toFloat(), horizon(t.width - 11).toFloat(), 1f)
    }

    @Test fun stripesStayCrisp() {
        val p = PackedImage(400, 300, IntArray(120_000) { if (it / 400 / 4 % 2 == 0) PackedImage.pack(0.3f, 0.3f, 0.3f) else PackedImage.pack(0.7f, 0.7f, 0.7f) })
        for (native in listOf(false, true)) {
            val t = turned(p, 0, 3f, native)
            val values = (40 until t.height - 40).map { t.rgb(t.width / 2, it)[1] }
            val contrast = values.windowed(8, 8).map { it.max() - it.min() }.average() / 0.4
            println("stripes after 3 degrees, native $native: $contrast")
            assertTrue("$contrast", contrast > 0.9)
        }
    }

    @Test fun nativeMatches() {
        val p = scene(333, 251)
        for (angle in listOf(-11f, 2.5f)) {
            val a = turned(p, 0, angle, false)
            val b = turned(p, 0, angle, true)
            assertEquals(a.width to a.height, b.width to b.height)
            assertTrue(a.data.indices.all { i -> listOf(0, 10, 20).all { abs((a.data[i] shr it and 1023) - (b.data[i] shr it and 1023)) <= 1 } })
        }
    }

    @Test fun theCutFollowsTheShapeAndStaysInside() {
        assertEquals(Frame(0, 0, 4000, 3000), Edit().frame(4000, 3000))
        assertEquals(Frame(500, 0, 3000, 3000), Edit(shape = "1:1").frame(4000, 3000))
        assertEquals(frameFor(3000, 4000, "16:9"), Edit(shape = "16:9").frame(3000, 4000))
        assertEquals(Frame(1000, 750, 2000, 1500), Edit(zoom = 2f).frame(4000, 3000))
        for (zoom in listOf(1f, 1.7f, 6f)) for (x in listOf(-1f, 0f, 0.4f, 1f, 3f)) Edit(shape = "3:2", zoom = zoom, x = x, y = 1 - x).frame(4000, 3000).run {
            assertTrue("$this", this.x >= 0 && this.y >= 0 && this.x + width <= 4000 && this.y + height <= 3000 && width >= 600)
        }
        // a frame that was pushed over the edge comes back at once
        assertEquals(0.75f, Edit(zoom = 2f).placed(5f, 0.5f, 400, 300).x, 0f)
        assertEquals(turned(scene(400, 300), 1, 4f).let { it.width to it.height }, turnedSize(400, 300, 1, 4f))
        val all = Edit().let { e -> generateSequence(e) { it.copy(quarter = (it.quarter + 1) % 4) }.take(4).map { it.quarter }.toList() }
        assertEquals(listOf(0, 1, 2, 3), all)
    }

    private fun near(want: Box, got: Box) = listOf(want.left to got.left, want.top to got.top, want.right to got.right, want.bottom to got.bottom).forEach { (a, b) -> assertEquals("$want $got", a, b, 1e-4f) }

    /** Whatever corner is pulled, the one opposite stays, and a chosen shape stays that shape until a side is pulled. */
    @Test fun aFrameIsPulledByItsCornersAndSides() {
        val free = Edit(shape = "free")
        near(Box(0f, 0f, 0.7f, 0.6f), free.pulled(1, 1, 0.7f, 0.6f, 4000, 3000).box(4000, 3000))
        near(Box(0.2f, 0.1f, 1f, 1f), free.pulled(-1, -1, 0.2f, 0.1f, 4000, 3000).box(4000, 3000))
        assertEquals(Frame(0, 0, 2800, 1800), free.pulled(1, 1, 0.7f, 0.6f, 4000, 3000).frame(4000, 3000))
        for ((w, h) in listOf(4000 to 3000, 3000 to 4000)) for (shape in listOf("4:3", "1:1", "16:9", "full")) for (r in listOf(-1, 1)) for (d in listOf(-1, 1)) {
            val from = Edit(shape = shape, zoom = 1.6f, x = 0.45f, y = 0.52f)
            val a = from.box(w, h)
            for ((px, py) in listOf(0.5f + r * 0.2f to 0.5f + d * 0.1f, 0.5f + r * 3f to 0.5f + d * 3f, 0.5f - r * 3f to 0.5f - d * 3f)) {
                val e = from.pulled(r, d, px, py, w, h)
                val b = e.box(w, h)
                assertEquals(shape, e.shape)
                assertEquals("$shape", a.width / a.height, b.width / b.height, 1e-3f)
                assertEquals(if (r > 0) a.left else a.right, if (r > 0) b.left else b.right, 1e-4f)
                assertEquals(if (d > 0) a.top else a.bottom, if (d > 0) b.top else b.bottom, 1e-4f)
                assertTrue("$b", b.left > -1e-4f && b.top > -1e-4f && b.right < 1.0001f && b.bottom < 1.0001f && b.width > 0.09f)
            }
        }
        // the finger is on the corner while there is room
        assertEquals(0.8f, Edit(shape = "full", zoom = 2f).pulled(1, 1, 0.8f, 0.5f, 4000, 3000).box(4000, 3000).right, 1e-4f)
        val side = Edit(shape = "1:1").pulled(1, 0, 0.6f, 0.9f, 4000, 3000)
        assertEquals("free", side.shape)
        near(Box(0.125f, 0f, 0.6f, 1f), side.box(4000, 3000))
        // it can be pulled neither shut nor inside out
        assertEquals(1f / 6, free.pulled(1, 0, -5f, 0f, 4000, 3000).wide, 1e-4f)
        assertEquals(1f, free.pulled(-1, -1, -5f, -5f, 4000, 3000).wide, 0f)
    }

    @Test fun anotherShapeStaysInTheSamePlace() {
        val square = Edit(shape = "1:1", zoom = 1.5f, x = 0.4f, y = 0.4f)
        near(square.box(4000, 3000), square.shaped("free", 4000, 3000).box(4000, 3000))
        val free = Edit(shape = "free", x = 0.3f, y = 0.6f, wide = 0.4f, high = 0.5f)
        for (shape in listOf("1:1", "16:9", "full")) {
            val e = free.shaped(shape, 4000, 3000)
            val b = e.box(4000, 3000)
            assertEquals(shape to (1f to 1f), e.shape to (e.wide to e.high))
            assertTrue("$b", b.left > 0.0999f && b.right < 0.5001f && b.top > 0.3499f && b.bottom < 0.8501f)
            assertTrue("one of them reaches the edge", b.width > 0.3999f || b.height > 0.4999f)
        }
    }

    /** Closest in, a square is narrower than a sixth of a wide photo. */
    @Test fun aTightFrameIsReadAsItWasSavedAndDoesNotJump() {
        val r = Random(8)
        for ((w, h) in listOf(4000 to 3000, 3000 to 4000, 8000 to 900)) repeat(400) {
            var cut = Edit(shape = "1:1", zoom = 6f)
            repeat(6) {
                val before = cut.box(w, h)
                cut = when (r.nextInt(4)) {
                    0 -> cut.shaped(shapes[r.nextInt(shapes.size)].first, w, h)
                    1 -> cut.placed(r.nextFloat(), r.nextFloat(), w, h)
                    2 -> cut.pulled(1, 0, before.right, before.y, w, h).also { near(before, it.box(w, h)) }
                    else -> cut.pulled(r.nextInt(3) - 1, r.nextInt(3) - 1, r.nextFloat(), r.nextFloat(), w, h)
                }
                val again = parsePhotoEdit(PhotoEdit(cut = cut).toText())!!.cut
                assertEquals("$w x $h", cut, again)
                assertEquals(cut.frame(w, h), again.frame(w, h))
            }
        }
        val narrow = Edit(shape = "1:1", zoom = 6f).shaped("free", 4000, 3000)
        assertEquals(0.125f, narrow.wide, 1e-4f)
        assertEquals("no smaller than it is", 0.125f, narrow.pulled(1, 0, 0f, 0.5f, 4000, 3000).wide, 1e-4f)
        // a line someone changed never leaves nothing at all
        val least = parsePhotoEdit("Xlab edit 1;shape=free;wide=0.0;high=-3")!!.cut.frame(40, 32)
        assertTrue("$least", least.width >= 2 && least.height >= 2)
    }

    /** What is in the frame before a quarter turn is in it afterwards. */
    @Test fun aFrameTurnsWithThePhoto() {
        for (cut in listOf(Edit(shape = "free", x = 0.3f, y = 0.6f, wide = 0.4f, high = 0.5f), Edit(shape = "1:1", zoom = 2f, x = 0.3f, y = 0.7f), Edit(shape = "4:3", zoom = 2f, x = 0.3f, y = 0.6f))) {
            val was = cut.frame(400, 300)
            val now = cut.quarterTurned().frame(300, 400)
            assertEquals(was.height to was.width, now.width to now.height)
            // the first column is the last row now
            assertEquals("$cut", 300f - was.y - was.height, now.x.toFloat(), 1f)
            assertEquals("$cut", was.x.toFloat(), now.y.toFloat(), 1f)
            assertEquals(cut, generateSequence(cut) { it.quarterTurned() }.elementAt(4).let { it.copy(x = Math.round(it.x * 1e4f) / 1e4f, y = Math.round(it.y * 1e4f) / 1e4f) })
        }
    }
}
