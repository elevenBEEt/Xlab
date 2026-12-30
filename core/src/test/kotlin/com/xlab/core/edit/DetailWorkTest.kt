package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class DetailWorkTest {
    private fun grey(w: Int, h: Int, v: (x: Int, y: Int) -> Float) = PackedImage(w, h, IntArray(w * h) { i -> v(i % w, i / w).let { PackedImage.pack(it, it, it) } })
    private fun PackedImage.g(x: Int, y: Int) = (data[y * width + x] shr 10 and 1023) / 1023f
    private fun PackedImage.spread(xs: IntRange, ys: IntRange, c: Int = 1): Float {
        val v = ys.flatMap { y -> xs.map { x -> (data[y * width + x] shr (20 - 10 * c) and 1023) / 1023f } }
        val m = v.average()
        return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).toFloat()
    }

    private fun scene(w: Int, h: Int) = Random(3).let { r ->
        PackedImage(w, h, IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val base = (if (x > w / 2) 0.75f else 0.3f) + 0.08f * sin(x * 0.3f) * sin(y * 0.2f)
            PackedImage.pack(base + 0.04f * (r.nextFloat() - 0.5f), base * 0.9f + 0.04f * (r.nextFloat() - 0.5f), base * 0.7f + 0.1f * (r.nextFloat() - 0.5f))
        })
    }

    private val some = listOf(
        DetailParams(noise = 0.7f), DetailParams(colorNoise = 1f, colorSmooth = 0.9f), DetailParams(sharpen = 0.8f, radius = 2.2f, fine = 0.6f, masking = 0.5f),
        DetailParams(texture = 0.8f, clarity = -0.6f), DetailParams(texture = -1f, clarity = 1f, haze = 0.7f), DetailParams(haze = -0.8f), DetailParams(masking = 0.4f, showMasking = true),
        DetailParams(0.3f, 0.2f, 0.7f, 0.4f, 0.9f, 0.1f, 1f, 3f, 1f, 0.2f, 0.5f, 0.5f, 0.5f),
    )

    @Test fun nativeMatches() {
        assumeTrue(NativeImage.available)
        // the second is as large as a photo in one direction, so all sizes are at their full
        for ((w, h) in listOf(301 to 203, 4000 to 90, 7 to 5)) for (p in some) {
            val s = scene(w, h)
            val slow = detailed(s, p, native = false)
            val fast = detailed(s, p, native = true)
            val off = s.data.indices.maxOf { i -> listOf(0, 10, 20).maxOf { abs((slow.data[i] shr it and 1023) - (fast.data[i] shr it and 1023)) } }
            assertTrue("$w x $h ${p.numbers(1f).toList()}: $off", off <= 1)
        }
    }

    @Test fun aPartIsThatOfTheWhole() {
        val s = scene(700, 500)
        val area = Area(130, 77, 412, 301)
        for (p in some) {
            val whole = detailed(s, p)
            val part = detailed(s, p, area)
            for (y in area.top until area.bottom) for (x in area.left until area.right) for (c in listOf(0, 10, 20)) {
                assertTrue(abs((whole.data[y * 700 + x] shr c and 1023) - (part.data[y * 700 + x] shr c and 1023)) <= 1)
            }
            assertEquals(0, part.data[0])
        }
    }

    @Test fun noiseGoesAndEdgesStay() {
        val r = Random(5)
        val s = grey(4000, 120) { x, _ -> (if (x < 2000) 0.3f else 0.6f) + 0.03f * (r.nextFloat() - 0.5f) }
        val calm = detailed(s, DetailParams(noise = 0.6f))
        val before = s.spread(500..700, 40..80)
        val after = calm.spread(500..700, 40..80)
        println("noise from ${before * 255} to ${after * 255} levels")
        assertTrue(after < 0.5f * before)
        // the edge is as steep as it was
        fun step(p: PackedImage) = (40..80).map { p.g(2001, it) - p.g(1998, it) }.average()
        assertEquals(step(s), step(calm), 0.02)
    }

    @Test fun colorNoiseGoesWithoutTakingLightOrColorAway() {
        val r = Random(6)
        val s = PackedImage(4000, 100, IntArray(400_000) { val n = 0.05f * (r.nextFloat() - 0.5f); val m = 0.05f * (r.nextFloat() - 0.5f); if (it % 4000 < 2000) PackedImage.pack(0.4f + n, 0.4f - (n + m) / 2, 0.4f + m) else PackedImage.pack(0.7f + n, 0.3f - (n + m) / 2, 0.2f + m) })
        val calm = detailed(s, DetailParams(colorNoise = 1f))
        assertTrue(calm.spread(500..700, 30..60, 0) < 0.45f * s.spread(500..700, 30..60, 0))
        val red = (30..60).map { calm.data[it * 4000 + 2020] ushr 20 }.average() / 1023
        assertEquals(0.7, red, 0.02)
    }

    @Test fun sharpeningMakesEdgesSteeperAndMaskingSparesSkinAndSky() {
        val s = grey(4000, 60) { x, _ -> if (x < 2000) 0.4f + 0.008f * (x % 2) else 0.4f + 0.3f * ((x - 2300) / 6f).coerceIn(0f, 1f) }
        val plain = detailed(s, DetailParams(sharpen = 1f))
        val masked = detailed(s, DetailParams(sharpen = 1f, masking = 1f))
        assertTrue(plain.spread(800..900, 20..30) > 1.3f * s.spread(800..900, 20..30))
        assertEquals(s.spread(800..900, 20..30), masked.spread(800..900, 20..30), 0.0006f)
        fun over(p: PackedImage) = p.data.slice(30 * 4000 + 2280 until 30 * 4000 + 2330).maxOf { it and 1023 } / 1023f
        assertTrue("${over(masked)}", over(masked) > 0.705f)
        // and no outline that can be seen from afar
        assertTrue("${over(plain)}", over(plain) < 0.80f)
        val edges = detailed(s, DetailParams(masking = 1f, showMasking = true))
        assertTrue(edges.g(850, 30) < 0.05f && edges.g(2303, 30) > 0.8f)
    }

    @Test fun textureAndClarityWorkOnTheirOwnSizes() {
        fun wave(length: Float, p: DetailParams): Float {
            val s = grey(4000, 100) { x, _ -> 0.5f + 0.05f * sin(x * 6.2832f / length) }
            return detailed(s, p).spread(1500..2499, 50..50) / s.spread(1500..2499, 50..50)
        }
        println("texture on waves of 12 and 400 pixels: ${wave(12f, DetailParams(texture = 1f))} ${wave(400f, DetailParams(texture = 1f))}, clarity: ${wave(12f, DetailParams(clarity = 1f))} ${wave(60f, DetailParams(clarity = 1f))}")
        assertTrue(wave(12f, DetailParams(texture = 1f)) > 1.4f)
        assertEquals(1f, wave(400f, DetailParams(texture = 1f)), 0.05f)
        assertTrue(wave(12f, DetailParams(texture = -1f)) < 0.7f)
        assertTrue(wave(60f, DetailParams(clarity = 1f)) > 1.4f)
        assertTrue(wave(60f, DetailParams(clarity = -1f)) < 0.7f)
    }

    @Test fun hazeIsTakenOutAndClearAirIsLeftAlone() {
        val r = Random(8)
        // the same drawing twice, once behind haze
        fun thing(x: Int, y: Int) = if ((x / 40 + y / 30) % 2 == 0) 0.05f else 0.7f
        val clear = grey(1200, 900) { x, y -> thing(x, y) + 0.01f * r.nextFloat() }
        val hazy = grey(1200, 900) { x, y -> thing(x, y) * 0.5f + 0.4f }
        val p = DetailParams(haze = 1f)
        fun range(q: PackedImage) = q.spread(400..800, 300..600)
        println("contrast behind haze from ${range(hazy)} to ${range(detailed(hazy, p))}, clear air from ${range(clear)} to ${range(detailed(clear, p))}")
        assertTrue(range(detailed(hazy, p)) > 1.2f * range(hazy))
        // a pale wall is not haze: it stays pale, also with all of it
        val wall = detailed(grey(1200, 900) { x, y -> if (x in 500..600 && y > 400) 0.15f else 0.85f }, p)
        assertTrue("${wall.g(100, 100)}", wall.g(100, 100) > 0.72f)
        assertEquals(range(clear), range(detailed(clear, p)), 0.05f)
        assertTrue(range(detailed(clear, DetailParams(haze = -1f))) < 0.75f * range(clear))
    }

    @Test fun howLongItTakes() {
        assumeTrue(NativeImage.available)
        val s = scene(4000, 3000)
        for ((name, p) in listOf("noise" to DetailParams(noise = 0.5f), "color noise" to DetailParams(colorNoise = 0.5f), "sharpen" to DetailParams(sharpen = 0.5f), "texture" to DetailParams(texture = 0.5f), "clarity and haze" to DetailParams(clarity = 0.5f, haze = 0.5f))) {
            val start = System.nanoTime()
            detailed(s, p)
            println("$name on 12 MP: ${(System.nanoTime() - start) / 1_000_000} ms")
        }
    }
}
