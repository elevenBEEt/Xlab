package com.xlab.core.render

import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.io.ByteArrayInputStream
import java.util.Random
import javax.imageio.ImageIO
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtrasTest {
    private fun grey(w: Int, h: Int) = PackedImage(w, h, IntArray(w * h) { PackedImage.pack(0.3f, 0.3f, 0.3f) })

    /** The picture turned the way a gallery shows it. */
    private fun upright(p: PackedImage, rotation: Int): PackedImage {
        val turned = rotation % 180 != 0
        val w = if (turned) p.height else p.width
        val h = if (turned) p.width else p.height
        return PackedImage(w, h, IntArray(w * h) {
            val u = it % w
            val v = it / w
            when (rotation) {
                90 -> p.data[(p.height - 1 - u) * p.width + v]
                180 -> p.data[(p.height - 1 - v) * p.width + p.width - 1 - u]
                270 -> p.data[u * p.width + p.width - 1 - v]
                else -> p.data[v * p.width + u]
            }
        })
    }

    @Test fun theDateIsUprightInTheLowerRightCornerHoweverThePhoneWasHeld() {
        val shapes = listOf(0 to (800 to 600), 180 to (800 to 600), 90 to (600 to 800), 270 to (600 to 800))
        val seen = shapes.map { (rotation, size) ->
            val src = grey(size.first, size.second)
            var shown: PackedImage? = null
            src.withStamp("'26 12 25", Frame(0, 0, src.width, src.height), rotation) { shown = upright(PackedImage(src.width, src.height, src.data.copyOf()), rotation) }
            shown!!
        }
        for (s in seen) {
            assertEquals(800 to 600, s.width to s.height)
            assertArrayEquals(seen[0].data, s.data)
        }
        val marked = seen[0].data.indices.filter { seen[0].data[it] != PackedImage.pack(0.3f, 0.3f, 0.3f) }
        assertTrue(marked.isNotEmpty())
        assertTrue(marked.all { it % 800 in 480..784 && it / 800 in 500..584 })
        // orange, as a date back wrote it
        val c = seen[0].rgb(marked.maxBy { seen[0].data[it] ushr 20 } % 800, marked.maxBy { seen[0].data[it] ushr 20 } / 800)
        assertTrue(c.toList().toString(), c[0] > 0.9f && c[1] in 0.3f..0.7f && c[2] < 0.35f)
    }

    /** An eight has three level lines, each about a third as long as the digit is high. */
    @Test fun theLevelLinesOfADigitAreWhole() {
        val src = grey(1600, 1200)
        var rows = emptyList<Int>()
        src.withStamp("8", Frame(0, 0, 1600, 1200), 0) {
            fun ink(x: Int, y: Int) = src.data[y * 1600 + x] ushr 20 > 900
            // how long the longest line of ink is in each row
            val runs = (0 until 1200).map { y ->
                var most = 0
                var now = 0
                for (x in 0 until 1600) { now = if (ink(x, y)) now + 1 else 0; most = maxOf(most, now) }
                most
            }
            rows = runs.indices.filter { runs[it] >= 16 }
        }
        val starts = rows.filter { it - 1 !in rows }
        assertEquals("$rows", 3, starts.size)
        assertEquals("$rows: the middle one is in the middle", (starts[0] + starts[2]) / 2f, starts[1].toFloat(), 1.5f)
    }

    @Test fun afterTheStampThePictureIsAsBefore() {
        val rnd = Random(3)
        val src = PackedImage(400, 300, IntArray(120_000) { rnd.nextInt() and 0x3fffffff })
        val before = src.data.copyOf()
        assertEquals(7, src.withStamp("'26 01 09", Frame(10, 20, 380, 260), 90) { assertTrue(!before.contentEquals(src.data)); 7 })
        assertArrayEquals(before, src.data)
        runCatching { src.withStamp("'26 01 09", Frame(0, 0, 400, 300), 0) { error("storage is full") } }
        assertArrayEquals(before, src.data)
    }

    @Test fun aBorderGoesAroundThePictureAndHidesNoneOfIt() {
        val src = PackedImage(330, 250, IntArray(330 * 250) { PackedImage.pack(it % 330 / 330f, it / 330 / 250f, 0.5f) })
        val frame = Frame(4, 3, 320, 240)
        fun file(border: Border) = ImageIO.read(ByteArrayInputStream(encodePhoto(src, CubeLut.identity(17), Look("x", "X"), frame, 0f, 1, 100, border = border)))
        val plain = file(Border.NONE)
        assertEquals(320 to 240, plain.width to plain.height)
        for ((name, level) in listOf("white" to 255, "black" to 0)) {
            val b = borderFor(name, frame)
            assertTrue("${b.width}", b.width in 8..14)
            val framed = file(b)
            assertEquals(320 + 2 * b.width to 240 + 2 * b.width, framed.width to framed.height)
            for ((x, y) in listOf(0 to 0, 2 to 100, framed.width - 1 to 50, 160 to framed.height - 2)) for (shift in listOf(0, 8, 16)) assertEquals(level, framed.getRGB(x, y) ushr shift and 255)
            var off = 0L
            for (y in 4 until 236) for (x in 4 until 316) for (shift in listOf(0, 8, 16)) off += abs((plain.getRGB(x, y) ushr shift and 255) - (framed.getRGB(x + b.width, y + b.width) ushr shift and 255))
            assertTrue("$name ${off / (232.0 * 312 * 3)}", off / (232.0 * 312 * 3) < 1.0)
        }
        assertEquals(Border.NONE, borderFor("none", frame))
    }

    @Test fun datesReadAsOnFilm() = assertEquals("'26 02 07", stampText(2026, 2, 7))

    @Test fun nothingIsAddedUntilItIsAskedFor() {
        assertEquals(Extras(), extrasOf(Settings()))
        assertEquals(0f, Extras().leakStrength, 0f)
        val chosen = Settings().with(Keys.GLOW, "0.5").with(Keys.BORDER, "black").with(Keys.DATE, "true").with(Keys.LEAK, "strong")
        assertEquals(Extras(0.5f, "black", true, "strong"), extrasOf(chosen))
        assertTrue(Extras(leak = "soft").leakStrength in 0.01f..Extras(leak = "strong").leakStrength - 0.1f)
    }
}
