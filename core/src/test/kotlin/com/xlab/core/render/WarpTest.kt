package com.xlab.core.render

import com.xlab.core.NativeImage
import com.xlab.core.edit.Spot
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class WarpTest {
    private fun waves(w: Int, h: Int) = PackedImage(w, h, IntArray(w * h) { val x = it % w; val y = it / w; PackedImage.pack(0.5f + 0.4f * sin(x * 0.11f), 0.5f + 0.4f * sin(y * 0.09f), 0.5f + 0.4f * sin((x + y) * 0.05f)) })
    private val cuts = listOf(
        Edit(vertical = 0.6f), Edit(horizontal = -0.5f, angle = 3f), Edit(quarter = 1, vertical = -0.4f, distortion = 0.7f), Edit(quarter = 2, scale = 0.7f, aspect = 0.4f, fill = false),
        Edit(quarter = 3, shiftX = 0.2f, shiftY = -0.1f, scale = 1.3f, distortion = -0.8f), Edit(angle = 8f, fill = false), Edit(angle = 5f), Edit(quarter = 1, angle = -4f, zoom = 2f, x = 0.6f, y = 0.4f),
    )

    @Test fun nativeMatches() {
        assumeTrue(NativeImage.available)
        for (cut in cuts) {
            val a = turned(waves(331, 247), cut, native = false)
            val b = turned(waves(331, 247), cut, native = true)
            assertEquals(a.width to a.height, b.width to b.height)
            val off = a.data.indices.maxOf { i -> listOf(0, 10, 20).maxOf { abs((a.data[i] shr it and 1023) - (b.data[i] shr it and 1023)) } }
            assertTrue("$cut $off", off <= 4)
        }
    }

    @Test fun placesGoThereAndBack() {
        for (cut in cuts + Edit()) for (border in listOf("none", "white")) {
            val p = Placing(cut, 800, 600, border)
            for (x in listOf(0.1f, 0.5f, 0.8f)) for (y in listOf(0.2f, 0.6f, 0.9f)) {
                val back = p.fromOriginal(p.toOriginal(x, y))
                assertEquals("$cut", x, back.x, 0.002f)
                assertEquals("$cut", y, back.y, 0.002f)
            }
        }
    }

    /** A dot of the original has to be where [Placing] says, for every way to turn it. */
    @Test fun aDotIsWhereItIsSaidToBe() {
        val spot = Spot(0.42f, 0.55f)
        for (cut in cuts) {
            val src = PackedImage(800, 600, IntArray(480_000) { i -> if (hypot(i % 800 + 0.5f - spot.x * 800, i / 800 + 0.5f - spot.y * 600) < 5f) PackedImage.pack(1f, 1f, 1f) else 0 })
            val whole = turned(src, cut)
            val f = cut.frame(whole.width, whole.height)
            var sx = 0.0
            var sy = 0.0
            var n = 0.0
            for (y in 0 until f.height) for (x in 0 until f.width) (whole.data[(y + f.y) * whole.width + x + f.x] and 1023).let { sx += it * (x + 0.5); sy += it * (y + 0.5); n += it }
            val said = Placing(cut, 800, 600).fromOriginal(spot)
            assertEquals("$cut", said.x * f.width, (sx / n).toFloat(), 1.2f)
            assertEquals("$cut", said.y * f.height, (sy / n).toFloat(), 1.2f)
        }
    }

    @Test fun cornersAreNeverEmptyWhenTheyShouldBeFilled() {
        val white = PackedImage(400, 300, IntArray(120_000) { PackedImage.pack(1f, 1f, 1f) })
        for (cut in cuts.filter { it.fill }) {
            val warp = Warp(cut, 400, 300)
            val (w, h) = turnedSize(400, 300, cut)
            val at = FloatArray(2)
            for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) {
                warp.back(x * w / 2f / warp.half, y * h / 2f / warp.half, at)
                val high = if (cut.quarter % 2 == 0) 150f to 200f else 200f to 150f
                assertTrue("$cut", abs(at[0]) * 200f <= high.second + 1f && abs(at[1]) * 200f <= high.first + 1f)
            }
        }
        assertTrue(turned(white, Edit(angle = 8f, fill = false)).data.any { it == 0 })
        // as much is kept as before for a plain slant
        assertEquals(turnedSize(400, 300, 0, 5f), turnedSize(400, 300, Edit(angle = 5f)))
    }

    /** A drawn house whose walls lean together, as when a camera looks up. */
    private fun house(tilt: Edit): PackedImage {
        val straight = PackedImage(900, 700, IntArray(630_000) { i ->
            val x = i % 900
            val y = i / 900
            if (x in 200..700 && y in 150..560) (if ((x - 200) / 70 % 2 == 0 && (y - 150) / 80 % 2 == 0) PackedImage.pack(0.2f, 0.2f, 0.3f) else PackedImage.pack(0.8f, 0.7f, 0.6f)) else PackedImage.pack(0.4f, 0.55f, 0.75f)
        })
        return turned(straight, tilt)
    }

    @Test fun leaningWallsStandUprightByThemselves() {
        val leaning = house(Edit(shape = "full", vertical = 0.4f, angle = 3f, fill = false))
        val before = guidesIn(leaning)
        assertTrue("${before.size}", before.count { it.upright } >= 3 && before.count { !it.upright } >= 3)
        fun lean(p: PackedImage) = guidesIn(p).let { g -> g.sumOf { l -> (if (l.upright) abs(l.to.x - l.from.x) * p.width / p.height else abs(l.to.y - l.from.y) * p.height / p.width).toDouble() * l.weight } / g.sumOf { it.weight.toDouble() } }
        for (how in listOf(Upright.FULL, Upright.AUTO, Upright.VERTICAL)) {
            val cut = straightened(Edit(shape = "full"), before, how, leaning.width, leaning.height)
            val after = lean(turned(leaning, cut))
            println("$how: lean from ${lean(leaning)} to $after with $cut")
            assertTrue("$how $after", after < (if (how == Upright.FULL) 0.015 else 0.035))
        }
        val level = straightened(Edit(), before, Upright.LEVEL, leaning.width, leaning.height)
        assertEquals(-3f, level.angle, 1.2f)
        assertEquals(0f, level.vertical, 0f)
    }

    @Test fun linesDrawnByHandStandUprightAfterAQuarterTurnToo() {
        // two lines that lean towards each other in the original
        val guides = listOf(Guide(Spot(0.2f, 0.1f), Spot(0.15f, 0.9f), true), Guide(Spot(0.8f, 0.1f), Spot(0.88f, 0.9f), true))
        for (q in 0..3) {
            val cut = straightened(Edit(quarter = q), guides, Upright.FULL, 800, 600)
            val p = Placing(cut.copy(fill = false), 800, 600)
            for (g in guides) {
                val a = p.fromOriginal(g.from)
                val b = p.fromOriginal(g.to)
                assertTrue("$q $a $b", minOf(abs(a.x - b.x), abs(a.y - b.y)) < 0.012f)
            }
        }
    }

    @Test fun movingFarToOneSideLeavesMoreThanAStamp() {
        val still = turnedSize(4000, 3000, Edit(scale = 0.5f))
        for (cut in listOf(Edit(scale = 0.5f, shiftX = 1f), Edit(scale = 0.5f, shiftX = -1f, shiftY = 1f), Edit(shiftX = 1f, angle = 5f), Edit(vertical = 0.8f, shiftY = -1f))) {
            val (w, h) = turnedSize(4000, 3000, cut)
            val full = turnedSize(4000, 3000, cut.copy(shiftX = 0f, shiftY = 0f))
            assertTrue("$cut: $w x $h of $full", w >= full.first * 0.49f && h >= full.second * 0.49f)
        }
        // a little is moved as far as before, and more of it is cut
        assertTrue(turnedSize(4000, 3000, Edit(scale = 0.5f, shiftX = 0.1f)).first < still.first)
    }

    /** A stair rail or a road beside many level lines does not tilt the photo. */
    @Test fun oneLineOfSomethingElseDoesNotPullTheOthersAlong() {
        fun line(y: Float, degrees: Double) = Guide(Spot(0.2f, y), Spot(0.8f, y + (0.6 * 800 * kotlin.math.tan(Math.toRadians(degrees)) / 600).toFloat()), false)
        val cut = straightened(Edit(), List(6) { line(0.1f + 0.1f * it, 3.0) } + line(0.5f, 20.0), Upright.LEVEL, 800, 600)
        assertEquals(-3f, cut.angle, 0.3f)
    }

    /** Taken from above, or along a wall: that is what the photo is about, and setting it upright would cost most of it. */
    @Test fun autoLeavesAStrongViewAndFullDoesNot() {
        fun wall(lean: Float) = listOf(0.1f, 0.3f, 0.7f, 0.9f).map { x -> Guide(Spot(x, 0f), Spot(0.5f + (x - 0.5f) * lean, 1f), true) }
        fun shelf(lean: Float) = listOf(0.1f, 0.3f, 0.7f, 0.9f).map { y -> Guide(Spot(0f, y), Spot(1f, 0.5f + (y - 0.5f) * lean), false) }
        fun set(lines: List<Guide>, how: Upright, cut: Edit = Edit()) = straightened(cut, lines, how, 800, 600)
        assertEquals(0.4f, abs(set(wall(0.3f), Upright.AUTO).vertical), 0.001f)
        assertTrue("${set(wall(0.3f), Upright.FULL)}", abs(set(wall(0.3f), Upright.FULL).vertical) > 0.6f)
        // sideways only where upright lines agree that it is worth it
        assertEquals(0f, set(shelf(0.6f), Upright.AUTO).horizontal, 0f)
        assertTrue(abs(set(shelf(0.6f), Upright.FULL).horizontal) > 0.2f)
        assertTrue(abs(set(shelf(0.8f) + wall(1f), Upright.AUTO).horizontal) > 0.05f)
        // on its side, what is upright in the original is level on the screen
        assertEquals(0f, set(wall(0.6f), Upright.AUTO, Edit(quarter = 1)).horizontal, 0f)
    }

    @Test fun settingUprightKeepsWhatWasFramed() {
        val framed = Edit(shape = "1:1", zoom = 1.6f, x = 0.2f, y = 0.7f)
        for (how in Upright.entries) straightened(framed, listOf(Guide(Spot(0.1f, 0.5f), Spot(0.9f, 0.55f), false)), how, 800, 600).let { assertEquals("$how", framed, it.straight()) }
    }

    /** Framing goes by parts of the picture, so it goes as far as the finger only while its shape is that of the original. */
    @Test fun theShapeStaysWhateverIsBent() {
        val r = kotlin.random.Random(9)
        repeat(300) {
            fun v() = r.nextFloat() * 1.6f - 0.8f
            val cut = Edit(quarter = r.nextInt(4), angle = 10 * v(), vertical = v(), horizontal = v(), distortion = v(), aspect = v(), scale = 1f + 0.4f * v(), shiftX = 0.4f * v(), shiftY = 0.4f * v(), fill = r.nextBoolean())
            val (w, h) = turnedSize(4080, 3072, cut)
            val shape = if (cut.quarter % 2 == 0) 4080 / 3072f else 3072 / 4080f
            // sizes are even numbers, so a small picture can be off by a little
            assertEquals("$cut", shape, w / h.toFloat(), shape * (2f / w + 2f / h) + 1e-4f)
        }
    }

    @Test fun nothingToFindIsNoGuide() = assertEquals(0, guidesIn(PackedImage(300, 200, IntArray(60_000) { PackedImage.pack(0.5f, 0.5f, 0.5f) })).size)
}
