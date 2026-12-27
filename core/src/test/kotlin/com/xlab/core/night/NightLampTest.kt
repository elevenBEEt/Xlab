package com.xlab.core.night

import com.xlab.core.NativeTest.Direct
import com.xlab.core.raw.ArrayRaw
import com.xlab.core.raw.MergedRaw
import com.xlab.core.raw.noiseFor
import java.util.Random
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Night with a street lamp in view, taken as metered and [LAMP_STOPS] darker: ten frames alike in both cases. */
class NightLampTest {
    private val w = 160
    private val h = 120

    /** A dark street, a wall and a lamp whose glow is up to three times as bright as the sensor can hold at the metered exposure. */
    private fun scene(x: Int, y: Int): Float {
        val r = hypot(x - 100f, y - 40f)
        val glow = 3f * exp(-r * r / (2 * 14f * 14f))
        return (if (x < 60) 0.004f else 0.05f) + glow
    }

    private fun frames(light: Float, iso: Int): Pair<List<ArrayRaw>, com.xlab.core.raw.RawMeta> {
        val (s, o) = noiseFor(iso, 0f, 0f)
        val m = meta().copy(noiseS = s, noiseO = o)
        return List(10) { n ->
            val rnd = Random(n + 11L)
            ArrayRaw(w, h, ShortArray(w * h) {
                val v = scene(it % w, it / w) * light
                (64f + (v + rnd.nextGaussian().toFloat() * sqrt(s * v + o)) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
            })
        } to m
    }

    private fun merged(light: Float, iso: Int, native: Boolean): MergedRaw {
        val (f, m) = frames(light, iso)
        return mergeBurst(f.map { Direct(it) }, m, native = native)
    }

    /** As the scene, so the darker one is shown as bright as the other. */
    private fun at(a: MergedRaw, light: Float, x: Int, y: Int) = a.image.data[y * w + x] / light

    @Test fun theLampKeepsItsGlowOneStopDarker() {
        for (native in listOf(false, true)) {
            val asMetered = merged(1f, 3200, native)
            val darker = merged(0.5f, 1600, native)
            var kept = 0
            var lost = 0
            for (y in 4 until h - 4) for (x in 4 until w - 4) {
                val truth = scene(x, y)
                if (truth !in 1.05f..1.85f) continue
                if (kotlin.math.abs(at(darker, 0.5f, x, y) - truth) <= 0.05f * truth) kept++
                if (at(asMetered, 1f, x, y) < 1.02f) lost++
            }
            assertTrue("native $native: $kept of the glow kept one stop darker", kept > 200)
            assertTrue("native $native: $lost of the glow blown out as metered", lost > 200)
            assertTrue("native $native: $kept kept, $lost lost", kept >= 0.95f * lost)
        }
    }

    @Test fun deepShadeGetsAtMostHalfAgainAsMuchGrain() {
        fun grain(a: MergedRaw, light: Float): Double {
            val v = (8 until h - 8).flatMap { y -> (8 until 50).map { x -> at(a, light, x, y).toDouble() } }
            val mean = v.average()
            return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
        }
        val before = grain(merged(1f, 3200, true), 1f)
        val after = grain(merged(0.5f, 1600, true), 0.5f)
        println("deep shade grain, as metered $before, one stop darker $after, ${after / before} times")
        assertTrue("$before -> $after", after <= 1.5 * before)
        assertTrue("$before -> $after", after >= before)
    }

    @Test fun kotlinAndCppAgreeOneStopDarker() {
        val k = merged(0.5f, 1600, false).image.data
        val c = merged(0.5f, 1600, true).image.data
        for (i in k.indices) assertEquals("at $i", k[i], c[i], 2e-3f)
    }
}
