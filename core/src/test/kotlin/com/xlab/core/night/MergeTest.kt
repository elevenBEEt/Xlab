package com.xlab.core.night

import kotlin.math.abs
import kotlin.math.exp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MergeTest {
    @Test fun alignFindsKnownShift() {
        val m = align(texture(256, 256), shifted(texture(256, 256), 3, -2))
        assertEquals(3, m.dx(4, 4)); assertEquals(-2, m.dy(4, 4))
    }

    @Test fun alignFindsLargeHandShake() {
        val m = align(texture(512, 384), shifted(texture(512, 384), -37, 25))
        assertEquals(-37, m.dx(16, 12)); assertEquals(25, m.dy(16, 12))
    }

    @Test fun eightFramesCutNoise() {
        val frames = List(8) { raw(256, 192, it + 1L) { _, _ -> 0.2f } }
        val one = mergeBurst(frames.take(1), meta()); val eight = mergeBurst(frames, meta())
        assertTrue("${std(one.image)} -> ${std(eight.image)}", std(eight.image) < std(one.image) / 2.3f)
        assertEquals(0.2, eight.image.data.average(), 0.002)
    }

    @Test fun movingSquareLeavesNoGhost() {
        fun scene(i: Int) = { x: Int, y: Int -> if (x - i * 12 in 40..79 && y in 60..99) 0.7f else 0.1f }
        val out = mergeBurst(List(8) { raw(256, 192, it + 1L, scene = scene(it)) }, meta(), reference = 0).image
        val truth = scene(0)
        for (by in 0 until 24) for (bx in 0 until 32) {
            var sum = 0f
            for (y in by * 8 until by * 8 + 8) for (x in bx * 8 until bx * 8 + 8) sum += out.data[y * 256 + x] - truth(x, y)
            assertTrue("block $bx,$by off by ${sum / 64}", abs(sum / 64) < 0.03f)
        }
    }

    @Test fun shakenTextureStaysSharp() {
        val t = texture(400, 300)
        fun scene(dx: Int, dy: Int) = { x: Int, y: Int ->
            0.05f + 0.6f * t.data[((y - dy) / 2 + 30).coerceIn(0, 299) * 400 + ((x - dx) / 2 + 30).coerceIn(0, 399)]
        }
        val frames = List(6) { raw(512, 384, it + 1L, scene = scene(it * 6, it * -4)) }
        val out = mergeBurst(frames, meta(), reference = 0)
        var error = 0.0
        for (y in 64 until 320) for (x in 64 until 448) error += abs(out.image.data[y * 512 + x] - scene(0, 0)(x, y))
        val single = mergeBurst(frames.take(1), meta())
        var alone = 0.0
        for (y in 64 until 320) for (x in 64 until 448) alone += abs(single.image.data[y * 512 + x] - scene(0, 0)(x, y))
        assertTrue("merged $error single $alone", error < alone * 0.55)
    }

    @Test fun stuckSensorPixelsDisappearButSmallLampsStay() {
        val stuck = setOf(50 to 40, 101 to 61, 120 to 90, 189 to 30, 100 to 1, 60 to 142)
        // a lamp as small as a lens can draw it: bright middle, dimmer neighbors
        fun lamp(x: Int, y: Int) = when (maxOf(kotlin.math.abs(x - 80), kotlin.math.abs(y - 100))) { 0 -> 0.9f; 1 -> 0.5f; else -> 0f }
        // the hand moves, so the lamp moves over the sensor and the stuck pixels do not
        val frames = List(5) { n -> raw(192, 144, 20L + n) { x, y -> if (x to y in stuck) 0.7f else 0.02f + lamp(x + 2 * n, y) } }
        for (native in listOf(false, true)) {
            val out = mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, meta(), reference = 0, native = native).image
            for ((x, y) in stuck) for (n in 0 until 5) {
                val v = out.data[y * 192 + x - 2 * n + 4]
                assertTrue("native $native speck near $x,$y: $v", v < 0.05f)
                assertTrue("native $native speck at $x,$y: ${out.data[y * 192 + x]}", out.data[y * 192 + x] < 0.05f)
            }
            assertTrue("native $native lamp ${out.data[100 * 192 + 80]}", out.data[100 * 192 + 80] > 0.7f)
        }
    }

    /** Every color has its own black. A pixel a bit less than twice as bright as its neighbors is a real thing in each of them, more is a fault. */
    @Test fun everyColorIsMeasuredFromItsOwnBlack() {
        // too dark and too bright, whichever two are mixed up
        val blacks = floatArrayOf(50f, 110f, 100f, 40f)
        val m = meta().copy(noiseS = 1e-7f, noiseO = 1e-9f).let { com.xlab.core.raw.RawMeta(it.cfa, blacks, it.white, it.wbGains, it.colorMatrix, null, it.noiseS, it.noiseO) }
        fun black(x: Int, y: Int) = blacks[(y and 1) * 2 + (x and 1)]
        val real = listOf(50 to 40, 71 to 40, 90 to 61, 111 to 61)
        val faulty = real.map { (x, y) -> x to y + 50 }
        val frame = com.xlab.core.raw.ArrayRaw(192, 144, ShortArray(192 * 144) { i ->
            val at = i % 192 to i / 192
            (black(at.first, at.second) + if (at in real) 94f else if (at in faulty) 106f else 50f).toInt().toShort()
        })
        for (native in listOf(false, true)) {
            val out = mergeBurst(listOf(com.xlab.core.NativeTest.Direct(frame)), m, reference = 0, native = native).image
            fun light(at: Pair<Int, Int>) = out.data[at.second * 192 + at.first] * (m.white - blacks.average().toFloat())
            for (at in real) assertTrue("native $native, real at $at: ${light(at)}", light(at) > 80f)
            for (at in faulty) assertTrue("native $native, faulty at $at: ${light(at)}", light(at) < 60f)
        }
    }

    /** Two faulty pixels side by side were taken for a lamp, and the outermost rows were never looked at. */
    @Test fun stuckPairsAndStuckPixelsAtTheEdgeDisappear() {
        val w = 190
        val h = 142
        val pairs = listOf(1 to 0, 0 to 1, 1 to 1, -1 to 1).flatMapIndexed { k, (dx, dy) ->
            (0 until 8).flatMap { n -> (20 + 20 * n + k % 2 to 20 + 25 * k + n % 2).let { (x, y) -> listOf(x to y, x + dx to y + dy) } }
        }
        val edges = (0..5).flatMap { d -> listOf(d to 12 + 15 * d, w - 1 - d to 15 + 15 * d, 13 + 20 * d to d, 16 + 20 * d to h - 1 - d) } +
            listOf(0 to 0, w - 1 to 0, 1 to h - 1, w - 2 to h - 2, 0 to 124, 1 to 124, 150 to 0, 150 to 1, 1 to 130, 2 to 130, 2 to 118, 3 to 118, 160 to 1, 160 to 2)
        for (extra in listOf(0.7f, 0.12f)) {
            val all = (pairs + edges).withIndex().associate { (i, at) -> at to extra * (1f + i % 3 * 0.15f) }
            val frames = List(5) { n -> raw(w, h, 20L + n) { x, y -> 0.02f + (all[x to y] ?: 0f) } }
            for (native in listOf(false, true)) {
                val out = mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, meta(), reference = 0, native = native).image
                val left = all.keys.filter { (x, y) -> out.data[y * w + x] > 0.05f }
                assertTrue("native $native, $extra: ${left.size} of ${all.size} left: $left", left.isEmpty())
            }
        }
    }

    /** In a shaking hand every frame lies elsewhere, so faulty pixels at its edge come to lie further inside. */
    @Test fun stuckPixelsAtTheEdgeLeaveNoTraceFurtherInside() {
        val t = texture(400, 300)
        val stuck = (0 until 30).associate { (it % 3 to 8 + 9 * it) to 0.9f } + (0 until 30).associate { (255 - it % 3 to 10 + 9 * it) to 0.9f }
        fun frames(faulty: Boolean) = List(5) { n -> raw(256, 288, 70L + n) { x, y ->
            val dx = 4 * n - 8
            0.03f + 0.1f * t.data[(y / 2 + 5) * 400 + (x + dx) / 2 + 30] + (if (faulty) stuck[x to y] ?: 0f else 0f)
        } }
        for (native in listOf(false, true)) {
            fun merged(faulty: Boolean) = mergeBurst(frames(faulty).map { com.xlab.core.NativeTest.Direct(it) }, meta(), reference = 2, native = native).image.data
            val clean = merged(false)
            val faulty = merged(true)
            val traces = faulty.indices.count { faulty[it] - clean[it] > 0.03f }
            assertEquals("native $native", 0, traces)
        }
    }

    /** A star is drawn by the lens, so it is never a single pixel, wherever it falls between them. */
    @Test fun starsStay() {
        for (soft in listOf(0.7f, 0.9f, 1.2f)) for (light in listOf(0.8f, 0.25f)) {
            val stars = List(40) { k -> 14f + 20f * (k % 8) + 0.13f * (k % 7) + k % 2 to 14f + 22f * (k / 8) + 0.17f * (k % 5) + k / 3 % 2 }
            fun scene(x: Int, y: Int): Float = 0.01f + stars.sumOf { (sx, sy) -> val d = (x - sx) * (x - sx) + (y - sy) * (y - sy); if (d > 30f) 0.0 else light * exp(-d / (2.0 * soft * soft)) }.toFloat()
            val frames = List(5) { n -> raw(192, 144, 30L + n, scene = ::scene) }
            for (native in listOf(false, true)) {
                val out = mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, meta(), reference = 0, native = native).image
                val lost = stars.count { (sx, sy) -> val x = (sx + 0.5f).toInt(); val y = (sy + 0.5f).toInt(); out.data[y * 192 + x] < 0.7f * scene(x, y) }
                println("STARS native $native soft $soft light $light: $lost of 40 lost")
                // the sharpest ones, that fall right on a pixel, look like a faulty one
                assertTrue("native $native, soft $soft, light $light: $lost lost", lost <= if (soft < 0.75f) 3 else 0)
            }
        }
    }

    /** What is next to a pixel has another color, so its light counts as much as white balance says. */
    @Test fun smallColoredLightsMergeAlikeInBothLanguages() {
        val m = meta(gains = floatArrayOf(2f, 1f, 1f, 2.6f))
        val points = List(140) { k -> Triple(12f + 12f * (k % 14) + k / 14 % 2, 12f + 12f * (k / 14) + k / 28 % 2, k) }
        val frames = List(3) { n -> raw(192, 144, 60L + n) { x, y ->
            val p = (y and 1) * 2 + (x and 1)
            var v = 0.01f
            for ((px, py, k) in points) {
                val d = (x - px) * (x - px) + (y - py) * (y - py)
                if (d < 40f) v += 0.25f * kotlin.math.exp(-d / (0.4f + 0.02f * k)) * when (k % 3) { 0 -> floatArrayOf(1f, 0.2f, 0.2f, 0.1f)[p]; 1 -> floatArrayOf(0.1f, 0.25f, 0.25f, 1f)[p]; else -> 0.6f }
            }
            v
        } }
        val (a, b) = listOf(false, true).map { native -> mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, m, reference = 0, native = native).image.data }
        val worst = a.indices.maxOf { kotlin.math.abs(a[it] - b[it]) }
        println("small lights: largest difference $worst")
        assertTrue("$worst", worst < 0.004f)
    }

    @Test fun buildsOnTheSharpestEarlyFrame() {
        // stripes, blurred in every frame but the second, which is also shifted so it can be told apart
        fun stripes(x: Int) = if (x / 8 % 2 == 0) 0.1f else 0.6f
        val frames = List(3) { n -> raw(256, 192, 30L + n) { x, _ -> if (n == 1) stripes(x + 4) else (-3..3).map { stripes(x + it + 8) }.average().toFloat() } }
        for (native in listOf(false, true)) {
            fun merged(r: Int?) = mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, meta(), r, native).image.data
            assertTrue("native $native", merged(null).contentEquals(merged(1)))
        }
    }

    /**
     * A lamp that changes from white to warm during the burst makes one side of a wall darker and the other brighter. In between both are
     * equally bright, and there the frames of the other color must not get in: that drew orange rings on a white ceiling.
     */
    @Test fun lampThatChangesItsColorLeavesNoPatches() {
        // red, green, green, blue of a pixel, from left to right
        fun white(x: Int, p: Int) = 0.3f * floatArrayOf(0.8f, 1f, 1f, 0.9f)[p] * (0.6f + 0.4f * x / 512)
        fun warm(x: Int, p: Int) = 0.3f * floatArrayOf(0.95f, 1f, 1f, 0.75f)[p] * (1f - 0.4f * x / 512)
        fun plane(x: Int, y: Int) = y % 2 * 2 + x % 2
        for (light in listOf(null, List(5) { if (it == 0) FrameLight(1f, S / 4, O / 16) else FrameLight(4f, S, O) })) {
            val frames = List(5) { n -> raw(512, 192, 40L + n) { x, y ->
                val v = if (n < 3) white(x, plane(x, y)) else warm(x, plane(x, y))
                if (light != null && n == 0) v / 4 else v
            } }
            for (native in listOf(false, true)) {
                val out = mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, meta(), 1, native, light).image.data
                for (bx in 0 until 32) {
                    val sums = FloatArray(4)
                    val truth = FloatArray(4)
                    for (y in 32 until 160) for (x in bx * 16 until bx * 16 + 16) {
                        sums[plane(x, y)] += out[y * 512 + x]
                        truth[plane(x, y)] += white(x, plane(x, y))
                    }
                    for (p in listOf(0, 3)) {
                        val off = sums[p] / sums[1] / (truth[p] / truth[1]) - 1f
                        assertTrue("native $native, bracket ${light != null}: color ${"RGGB"[p]} at ${bx * 16} off by ${100 * off} %", abs(off) < 0.02f)
                    }
                }
            }
        }
    }
}
