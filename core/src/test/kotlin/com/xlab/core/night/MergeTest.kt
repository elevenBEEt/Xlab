package com.xlab.core.night

import kotlin.math.abs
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
        val stuck = setOf(50 to 40, 101 to 61, 120 to 90)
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

    @Test fun stuckPixelsDisappearInEveryRow() {
        // C++ reads 32 rows at a time, and those at the seams are looked at later
        val stuck = (20 until 76).map { y -> 30 + (y * 37) % 130 to y }.toSet()
        val frames = List(5) { n -> raw(192, 96, 20L + n) { x, y -> if (x to y in stuck) 0.7f else 0.02f } }
        for (native in listOf(false, true)) {
            val out = mergeBurst(frames.map { com.xlab.core.NativeTest.Direct(it) }, meta(), reference = 0, native = native).image
            for ((x, y) in stuck) assertTrue("native $native at $x,$y: ${out.data[y * 192 + x]}", out.data[y * 192 + x] < 0.05f)
        }
    }

    /** What is next to a pixel has another color, so its light counts as much as white balance says. */
    @Test fun smallColoredLightsMergeAlikeInBothLanguages() {
        val m = meta(gains = floatArrayOf(2f, 1f, 1f, 2.6f))
        val points = List(140) { k -> Triple(12f + 12.3f * (k % 14), 12f + 12.7f * (k / 14), k) }
        val frames = List(3) { n -> raw(192, 144, 60L + n) { x, y ->
            val p = (y and 1) * 2 + (x and 1)
            var v = 0.01f
            for ((px, py, k) in points) {
                val d = (x - px) * (x - px) + (y - py) * (y - py)
                if (d < 40f) v += (0.05f + 0.003f * k) * kotlin.math.exp(-d / (1.2f + 0.02f * k)) * when (k % 3) { 0 -> floatArrayOf(1f, 0.2f, 0.2f, 0.1f)[p]; 1 -> floatArrayOf(0.1f, 0.25f, 0.25f, 1f)[p]; else -> 0.6f }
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
