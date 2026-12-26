package com.xlab.core.night

import com.xlab.core.camera.Crop
import com.xlab.core.raw.ArrayRaw
import com.xlab.core.raw.DirectRaw
import com.xlab.core.raw.RawSource
import com.xlab.core.raw.part
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.sqrt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A sensor whose pixels each read a little too high or too low, by about what this phone's do: 0.75 of its numbers, under noise of 4.4. */
class SensorPatternTest {
    private val w = 320
    private val h = 256
    private val offsets = Random(1).let { r -> FloatArray(w * h) { (r.nextGaussian() * 0.75).toFloat() } }

    private class Direct(r: ArrayRaw) : DirectRaw {
        override val width = r.width
        override val height = r.height
        override val stride = r.width * 2 + 32
        override val buffer: ByteBuffer = ByteBuffer.allocateDirect(stride * r.height).order(ByteOrder.nativeOrder()).also { b ->
            for (y in 0 until height) for (x in 0 until width) b.putShort(y * stride + 2 * x, r.data[y * width + x])
        }
        private val whole = r
        override fun row(y: Int, out: ShortArray, offset: Int) = whole.row(y, out, offset)
    }

    private fun frame(seed: Int, times: Float = 1f, light: (Int, Int) -> Float = { _, _ -> 0f }): RawSource {
        val r = Random(100L + seed)
        return Direct(ArrayRaw(w, h, ShortArray(w * h) { (64f + light(it % w, it / w) + offsets[it] * times + r.nextGaussian().toFloat() * 4.4f * times + 0.5f).toInt().coerceIn(0, 1023).toShort() }))
    }

    private fun sum(from: Int, times: Float = 1f, light: (Int, Int) -> Float = { _, _ -> 0f }) = DarkSum(w, h).apply { for (i in 0 until 64) add(frame(from + i, times, light)) }
    private val black = FloatArray(4) { 64f }
    private val found by lazy { patternFrom(sum(0), sum(64), sum(128, 0.3f), black) }

    private fun alike(a: (Int) -> Float, b: (Int) -> Float): Double {
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in 0 until w * h) { ab += a(i) * b(i); aa += a(i) * a(i); bb += b(i) * b(i) }
        return ab / sqrt(aa * bb)
    }

    @Test fun thePatternIsFound() {
        val p = found.pattern
        assertTrue("alike ${alike({ offsets[it] }, { p.at(it % w, it / w).toFloat() })}", alike({ offsets[it] }, { p.at(it % w, it / w).toFloat() }) > 0.85)
        assertEquals("its strength", 0.75f, found.strength, 0.05f)
        assertEquals("and how little noise is left in it", 0.79f, found.share, 0.04f)
    }

    @Test fun itIsKnownHowItGrowsWithIso() {
        // 0.3 of it at a quarter of the ISO
        assertEquals(0.87f, found.pattern.slope, 0.08f)
        assertEquals(256, found.pattern.amount(6400))
        assertEquals(77f, found.pattern.amount(1600).toFloat(), 8f)
        assertEquals("by day nothing is touched", 0, found.pattern.amount(400))
    }

    @Test fun lightIsNoticed() {
        val lit = sum(0) { x, _ -> if (x > 250) 6f else 0f }
        assertThrows(NotDark::class.java) { patternFrom(lit, lit, sum(128), black) }
    }

    /** A little light that is even, or a black that slopes over the picture, is not a matter of single pixels. */
    @Test fun aFaintGlowIsNotTakenForThePattern() {
        val glow = { x: Int, _: Int -> x * 0.006f }
        val p = patternFrom(sum(0, light = glow), sum(64, light = glow), sum(128, 0.3f), black).pattern
        val right = (0 until h).sumOf { y -> (w - 64 until w).sumOf { x -> p.at(x, y) } } / (64.0 * h) / SensorPattern.STEPS
        assertEquals(0.0, right, 0.02)
    }

    @Test fun itSurvivesBeingSaved() {
        val bytes = found.pattern.toBytes()
        val again = SensorPattern.of(bytes)!!
        assertEquals(found.pattern.slope, again.slope, 0f)
        assertArrayEquals(bytes, again.toBytes())
        assertNull(SensorPattern.of(bytes.copyOf(bytes.size - 1)))
        assertNull(SensorPattern.of(ByteArray(3)))
        assertNull(SensorPattern.of(ByteArray(bytes.size)))
    }

    /** What is left after merging twelve frames of a phone that stands still, without and with the pattern. */
    @Test fun nightPhotosLoseIt() {
        val m = meta().copy(noiseS = 0.0029f, noiseO = 2.1e-5f)
        // things to line up by, none like the other: frames that lie a little apart would hide what is left of the pattern
        val scene = things(200f)
        val frames = List(12) { frame(1000 + it, light = scene) }
        val cut = Crop(32, 16, 256, 224)
        val flat = HashMap<Boolean, FloatArray>()
        for (native in listOf(false, true)) {
            fun left(pattern: SensorPattern?): Double {
                val got = mergeBurst(frames.map { it.part(cut) }, m, 0, native, pattern = pattern?.part(cut), amounts = pattern?.let { p -> IntArray(12) { p.amount(6400) } }).image
                if (pattern != null) flat[native] = got.data
                return sqrt(got.data.indices.sumOf { i -> ((got.data[i] * 959f - scene(i % cut.width + cut.x, i / cut.width + cut.y)).toDouble()).let { it * it } } / got.data.size)
            }
            val before = left(null)
            val after = left(found.pattern)
            println("PATTERN native $native: noise $before before, $after after")
            // 4.4 over the root of 12 is 1.27, and with 0.75 on top 1.48
            assertTrue("native $native: $before to $after", before > 1.4 && after < 1.35)
        }
        assertArrayEquals("both languages", flat[false]!!, flat[true]!!, 2e-3f)
    }

    private val ground by lazy { texture(2 * w, 2 * h) }

    /** Another part of the same place for each [n]. */
    private fun things(amount: Float, n: Int = 0) = { x: Int, y: Int -> 30f + amount * ground.data[(y + n * 37 % h) * 2 * w + x + n * 71 % w] }

    /** How much of the pattern is in a frame depends on more than ISO, so it is looked up in the photo itself. */
    @Test fun aPhotoTellsHowMuchOfThePatternItHolds() {
        val m = meta().copy(noiseS = 0f, noiseO = 2.1e-5f)
        for ((name, amount) in listOf("even" to 0f, "with things in it" to 200f)) for (share in listOf(0f, 0.25f, 0.5f, 1f, 2f)) {
            val r = Random(5)
            // many small frames of different places stand for one of the phone's, which is 150 times as large
            val seen = (0 until 80).mapNotNull { n ->
                val scene = things(amount, n)
                strengthIn(ArrayRaw(w, h, ShortArray(w * h) { (64.5f + scene(it % w, it / w) + offsets[it] * share + r.nextGaussian().toFloat() * 4.4f).toInt().toShort() }), found.pattern, m, sure = 1f)
            }.average()
            println("PATTERN $name: $share is seen as $seen")
            assertEquals("$name, $share in it", share.toDouble(), seen, 0.12)
        }
    }

    @Test fun everyFrameLosesWhatThePhotoShowed() {
        val p = SensorPattern(4, 4, ByteBuffer.allocateDirect(16), 1f)
        // the long frames hold half of what their ISO says, so the ones between do as well, and the darkest is left alone
        assertArrayEquals(intArrayOf(0, 32, 128, 128), p.amounts(listOf(200, 1600, 6400, 6400), 6400, 0.5f))
        assertNull("too little to be worth it", p.amounts(listOf(6400), 6400, 0.05f))
        assertNull("nothing to be seen", p.amounts(listOf(6400), 6400, null))
        assertArrayEquals("never without end", intArrayOf(512), p.amounts(listOf(6400), 6400, 9f))
    }

    @Test fun whereNothingIsToldNothingIsTaken() {
        // a fence everywhere, no even place
        val fence = frame(7) { x, _ -> if (x % 4 < 2) 40f else 400f }
        assertNull(strengthIn(fence, found.pattern, meta().copy(noiseS = 0f, noiseO = 2.1e-5f)))
    }

    /** The pattern was measured strong and the photo holds a quarter of it: taken out in full it would add more than it removes. */
    @Test fun aWeakPatternNeverMakesAPhotoNoisier() {
        val m = meta().copy(noiseS = 0f, noiseO = 2.1e-5f)
        val scene = things(200f)
        for (share in listOf(0f, 0.25f)) {
            val r = Random(9)
            val frames = List(12) { Direct(ArrayRaw(w, h, ShortArray(w * h) { (64.5f + scene(it % w, it / w) + offsets[it] * share + r.nextGaussian().toFloat() * 4.4f).toInt().toShort() })) }
            fun left(amount: Int): Double {
                val got = mergeBurst(frames, m, 0, true, pattern = found.pattern, amounts = IntArray(12) { amount }).image.data
                return sqrt(got.indices.sumOf { i -> (got[i] * 959.0 - scene(i % w, i / w)).let { it * it } } / got.size)
            }
            val seen = (0 until 80).mapNotNull { n ->
                val there = things(200f, n)
                strengthIn(ArrayRaw(w, h, ShortArray(w * h) { (64.5f + there(it % w, it / w) + offsets[it] * share + r.nextGaussian().toFloat() * 4.4f).toInt().toShort() }), found.pattern, m, sure = 1f)
            }.average().toFloat()
            val (without, all, right) = listOf(0, 256, (256 * seen.coerceAtLeast(0f)).toInt()).map(::left)
            println("PATTERN $share in the photo, seen $seen: $without without, $all with all of it, $right with as much as was seen")
            assertTrue("taking all of it out must hurt here, or this shows nothing", all > without + 0.03)
            assertTrue("$right against $without", right < without + 0.01)
        }
    }

    /** Whole numbers lose what is behind the point. Over the frames of a photo it has to come back. */
    @Test fun brokenNumbersAreTakenAwayInFull() {
        for (part in listOf(3, 8, 13, -5)) {
            val p = SensorPattern(4, 4, ByteBuffer.allocateDirect(16).also { for (i in 0 until 16) it.put(i, part.toByte()) }, 1f)
            val taken = (0 until 12).sumOf { n -> ShortArray(16) { 100 }.also { p.takeFrom(it, 4, 4, 256, n, 1023) }.sumOf { 100.0 - it } } / (12 * 16)
            assertEquals(part / 16.0, taken, 0.04)
        }
    }

    @Test fun aBlownOutPixelStaysFull() {
        val p = SensorPattern(4, 4, ByteBuffer.allocateDirect(16).also { for (i in 0 until 16) it.put(i, 127) }, 1f)
        assertTrue(ShortArray(16) { 1023 }.also { p.takeFrom(it, 4, 4, 256, 0, 1023) }.all { it.toInt() == 1023 })
    }
}
