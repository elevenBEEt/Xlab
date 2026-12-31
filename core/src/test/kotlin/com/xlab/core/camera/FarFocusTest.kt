package com.xlab.core.camera

import com.xlab.core.face.Area
import com.xlab.core.raw.ArrayRaw
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.RawMeta
import java.util.Random
import kotlin.math.ceil
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FarFocusTest {
    private val w = 2048
    private val h = 1536
    private val face = Area(0.4f, 0.4f, 0.6f, 0.6f)
    private val dark = 1792e9

    /** A dark yard: patches of any size and light, and lamps far brighter than the sensor can tell. */
    private fun yard(seed: Long, lamps: Int = 1, light: Float = 0.04f): FloatArray {
        val r = Random(seed)
        val out = FloatArray(w * h) { 0.004f }
        repeat(500) {
            val x = r.nextInt(w); val y = r.nextInt(h); val a = 12 + r.nextInt(90); val b = 12 + r.nextInt(90); val v = 0.003f + light * r.nextFloat()
            for (j in y until minOf(h, y + b)) for (i in x until minOf(w, x + a)) out[j * w + i] = v
        }
        repeat(lamps) {
            val x = 300 + r.nextInt(w - 600); val y = 200 + r.nextInt(h - 400)
            for (j in y - 9..y + 9) for (i in x - 9..x + 9) out[j * w + i] = 40f
        }
        return out
    }

    /** Out of focus: every point becomes a disc [across] pixels wide. */
    private fun blurred(a: FloatArray, across: Int): FloatArray {
        if (across < 2) return a
        val r = across / 2f
        val rows = (-ceil(r).toInt()..ceil(r).toInt()).filter { it * it <= r * r }.map { it to sqrt(r * r - it * it).toInt() }
        val n = rows.sumOf { 2 * it.second + 1 }
        val sums = Array(h) { y -> FloatArray(w + 1).also { s -> for (x in 0 until w) s[x + 1] = s[x] + a[y * w + x] } }
        return FloatArray(w * h) { i ->
            val x = i % w; val y = i / w
            var t = 0f
            for ((dy, half) in rows) {
                val s = sums[(y + dy).coerceIn(0, h - 1)]
                t += s[minOf(w, x + half + 1)] - s[maxOf(0, x - half)]
            }
            t / n
        }
    }

    private fun raw(a: FloatArray, seed: Long, dx: Int = 0, noiseS: Float = 0.0035f, noiseO: Float = 6e-5f): ArrayRaw {
        val r = Random(seed)
        return ArrayRaw(w, h, ShortArray(w * h) { i ->
            val v = a[i / w * w + (i % w + dx).coerceIn(0, w - 1)]
            (64 + 959 * (v + sqrt(noiseS * minOf(v, 1f) + noiseO) * r.nextGaussian().toFloat())).coerceIn(0f, 1023f).toInt().toShort()
        })
    }

    private val meta = RawMeta(Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(2f, 1f, 1f, 1.7f), floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), null, 0f, 0f)

    @Test fun looksOnlyWhereTheCameraMayBeWrong() {
        assertTrue(mayBeFar(2.13f, dark, null))
        assertFalse("the lens stands far already", mayBeFar(0.52f, dark, null))
        assertFalse("a face is checked by its size", mayBeFar(2.13f, dark, face))
        assertFalse("light enough for the camera to be right", mayBeFar(2.13f, 500e9, null))
        assertFalse("the camera does not say where the lens is", mayBeFar(null, dark, null))
    }

    @Test fun goesFarWhenAllOfADarkYardGetsSharper() {
        for ((seed, lamps, across) in listOf(Triple(1L, 0, 13), Triple(2L, 1, 17), Triple(3L, 2, 13), Triple(4L, 14, 17))) {
            val yard = yard(seed, lamps)
            val c = compare(raw(blurred(yard, across), seed + 10), raw(yard, seed + 20, dx = 6), meta)
            assertTrue("yard $seed with $lamps lamps blurred by $across: $c", c.far)
        }
    }

    /** Head and shoulders, as in a photo of oneself, from [left] on, as [light] and as [wide] as told, before a yard. */
    private fun withPerson(seed: Long, left: Int, light: Float, wide: Int = 700, top: Int = 300): Compared {
        val behind = yard(seed)
        val person = if (light == 0f) FloatArray(w * h) { 0.002f } else yard(seed + 100, lamps = 0, light = light)
        val soft = blurred(behind, 17)
        val softPerson = blurred(person, 17)
        fun inside(i: Int) = i % w in left until left + wide && i / w > top
        val near = FloatArray(w * h) { if (inside(it)) person[it] else soft[it] }
        val far = FloatArray(w * h) { if (inside(it)) softPerson[it] else behind[it] }
        return compare(raw(near, seed + 10), raw(far, seed + 20, dx = 6), meta)
    }

    @Test fun staysForWhoeverIsNear() {
        for (seed in 1L..2L) assertFalse("person $seed", withPerson(seed, 700, 0.02f).far)
    }

    @Test fun staysForSomeoneAtTheEdge() {
        val c = withPerson(3, 0, 0.06f, wide = 250, top = 0)
        assertEquals("only the edge may get softer here, or this tests nothing: $c", 0, c.inside)
        assertTrue("the middle has to be sharper here, or this tests nothing: $c", c.middle >= 3)
        assertFalse("$c", c.far)
    }

    /** The lens stands right on a cup or a flower, and all of the yard behind it would get sharper. */
    @Test fun staysForSomethingSmallCloseBy() {
        for (seed in 1L..4L) {
            val behind = yard(seed)
            val thing = yard(seed + 100, lamps = 0, light = 0.06f)
            val soft = blurred(behind, 17)
            val softThing = blurred(thing, 17)
            fun inside(i: Int) = i % w in 850 until 1250 && i / w in 500 until 1000
            val near = FloatArray(w * h) { if (inside(it)) thing[it] else soft[it] }
            val far = FloatArray(w * h) { if (inside(it)) softThing[it] else behind[it] }
            val c = compare(raw(near, seed + 10), raw(far, seed + 20, dx = 6), meta)
            assertFalse("$c", c.far)
        }
    }

    /** Red and blue say nothing here, only green is looked at. */
    @Test fun looksAtGreen() {
        fun onlyGreen(a: FloatArray, seed: Long) = raw(a, seed).let { f -> ArrayRaw(w, h, ShortArray(w * h) { if ((it % w + it / w) % 2 == 0) f.data[it] else 64 }) }
        val yard = yard(1)
        val c = compare(onlyGreen(blurred(yard, 13), 11), onlyGreen(yard, 21), meta)
        assertTrue("$c", c.far)
    }

    @Test fun staysForSomeoneTooDarkToSee() {
        val c = withPerson(4, 520, 0f, wide = 1000)
        assertTrue("what gets softer must not be enough to stay here, or this tests nothing: $c", c.sharper >= 8 && c.sharper >= 8 * c.softer)
        assertFalse("$c", c.far)
    }

    @Test fun staysWhenNothingGetsClearlySharper() {
        val yard = yard(5)
        assertFalse("just as sharp", compare(raw(yard, 11), raw(yard, 21, dx = 6), meta).far)
        assertFalse("sharper before", compare(raw(yard, 12), raw(blurred(yard, 17), 22), meta).far)
        val black = FloatArray(w * h) { 0.002f }
        assertFalse("only grain", compare(raw(black, 13), raw(black, 23), meta).far)
        // the second frame grainier: grain is no detail
        assertFalse("more grain", compare(raw(black, 14), raw(black, 24, noiseO = 6e-4f), meta).far)
    }

    @Test fun framesThatDoNotBelongTogetherChangeNothing() {
        val small = ArrayRaw(64, 64, ShortArray(64 * 64))
        assertEquals(Compared(0, 0, 0, 0, false), compare(small, raw(yard(6), 1), meta))
    }

    @Test fun aPlaceSomeoneChoseIsLeftAlone() {
        assertTrue(mayLookFar(tapped = false, onFace = false, held = false, byHand = false, room = true))
        for (k in 0..4) org.junit.Assert.assertFalse("$k", mayLookFar(k == 0, k == 1, k == 2, k == 3, k != 4))
    }

    @Test fun longFramesGetTwiceTheirTime() {
        org.junit.Assert.assertEquals(0L, extraWaitMs(emptyList()))
        org.junit.Assert.assertEquals(1_000L, extraWaitMs(listOf(250_000_000, 250_000_000)))
    }
}
