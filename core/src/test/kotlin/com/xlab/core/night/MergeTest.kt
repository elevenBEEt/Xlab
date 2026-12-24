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

    @Test fun moreClippingNeverExposesLonger() {
        var last = Double.MAX_VALUE
        for (c in listOf(0f, 0.01f, 0.03f, 0.1f, 0.5f)) {
            val p = planHdrBurst(20_000_000, 200, c, 50, 6400)
            val light = p.burst.exposureNs.toDouble() * p.burst.iso
            assertTrue(light <= last); last = light
            assertTrue(p.gain in 1f..4.01f)
            assertEquals(20_000_000.0 * 200, light * p.gain, 20_000_000.0 * 200 * 0.03)
        }
    }
}
