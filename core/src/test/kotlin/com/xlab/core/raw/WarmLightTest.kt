package com.xlab.core.raw

import com.xlab.core.night.meta
import kotlin.math.log2
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmLightTest {
    private fun lean(g: FloatArray) = log2(g[3] / g[0])

    @Test fun daylightAndColdLampsStayAsMeasured() {
        for (g in listOf(floatArrayOf(2.33f, 1f, 1f, 1.46f), floatArrayOf(2.02f, 1f, 1f, 1.83f), floatArrayOf(1.9f, 1f, 1f, 1.9f))) assertArrayEquals(g, keepWarm(g), 0f)
    }

    /** Under lamps alone white came out as if in daylight, and the lamps themselves blue. */
    @Test fun lampsKeepAThirdOfTheirWarmth() {
        for (g in listOf(floatArrayOf(1.54f, 1f, 1f, 2.42f), floatArrayOf(1.34f, 1f, 1f, 2.63f))) {
            val kept = keepWarm(g)
            // measured from light with lean -0.25, as by day
            val share = (lean(g) - lean(kept)) / (lean(g) + 0.25f)
            assertTrue("$share", share in 0.3f..0.45f)
            assertEquals("green stays", 1f, kept[1], 0f)
            assertEquals("as much more red as less blue", kept[0] / g[0], g[3] / kept[3], 1e-4f)
        }
    }

    /** A white wall and, in the middle, the lamp's beam, which holds a fifth more blue than the light in the room. */
    @Test fun aBeamOfWarmLightIsNotBlueAndTheWallStaysNearlyWhite() {
        val lamp = floatArrayOf(1.54f, 1f, 1f, 2.45f)
        fun shown(gains: FloatArray): Pair<FloatArray, FloatArray> {
            val m = meta(Cfa.GRBG, gains)
            val image = BayerImage(192, 144, FloatArray(192 * 144) { i ->
                val c = m.cfa.channel(i % 192, i / 192)
                val beam = i % 192 in 80 until 112
                (if (beam) 0.3f * (if (c == 2) 1.2f else 1f) else 0.15f) / lamp[m.cfa.plane(i % 192, i / 192)]
            })
            val out = develop(MergedRaw(image, 5f), m, DevelopParams(1f, 0.35f, 0.6f, 0.3f), native = false)
            return out.rgb(30, 72) to out.rgb(96, 72)
        }
        val (wall, beam) = shown(lamp)
        assertTrue("as before the beam is blue: ${beam.toList()}", beam[2] > beam[0] + 0.03f)
        assertEquals("and the wall white", wall[0], wall[2], 0.01f)
        val (warmWall, warmBeam) = shown(keepWarm(lamp))
        assertTrue("the beam is no longer blue: ${warmBeam.toList()}", warmBeam[2] < warmBeam[0] + 0.01f)
        assertTrue("the wall is a little cream: ${warmWall.toList()}", warmWall[0] - warmWall[2] in 0.04f..0.16f)
        assertEquals("and as bright", wall[1], warmWall[1], 0.03f)
    }

    /** With the color matrix this phone gives under its warmest lamps, which makes the warmth stronger than the one of the test camera. */
    @Test fun thePhonesOwnColorsStayBelievable() {
        val matrix = floatArrayOf(745f, -279f, 46f, -186f, 576f, 122f, -18f, -704f, 1234f).map { it / 512 }.toFloatArray()
        // white and skin, as the sensor sees them once its white is white
        for ((name, seen) in listOf("wall" to floatArrayOf(0.2f, 0.2f, 0.2f), "skin" to floatArrayOf(0.15f, 0.112f, 0.096f))) for (lamp in listOf(floatArrayOf(1.54f, 1f, 1f, 2.42f), floatArrayOf(1.34f, 1f, 1f, 2.63f))) {
            fun shown(gains: FloatArray): List<Int> {
                val m = meta(Cfa.GRBG, gains).let { RawMeta(it.cfa, it.black, it.white, gains, matrix, null, it.noiseS, it.noiseO) }
                val image = BayerImage(96, 96, FloatArray(96 * 96) { i -> seen[m.cfa.channel(i % 96, i / 96)] / lamp[m.cfa.plane(i % 96, i / 96)] })
                return develop(MergedRaw(image, 5f), m, DevelopParams(2f, 0.35f, 0f, 0.3f), native = false).rgb(48, 48).map { (it * 255).toInt() }
            }
            val (cold, warm) = shown(lamp) to shown(keepWarm(lamp))
            val all = "$name lamp ${lamp.toList()}: $cold -> $warm"
            println("WARM $all")
            assertTrue("$all: warmer", warm[0] - warm[2] > cold[0] - cold[2] + 20)
            // white under a very warm lamp is peach. Any more would be orange
            assertTrue("$all: too much", warm[0] - warm[2] < cold[0] - cold[2] + 70)
            assertEquals("$all: as bright", cold[1].toFloat(), warm[1].toFloat(), 16f)
        }
    }

    /** Two photos in nearly the same light must not differ. */
    @Test fun nothingJumps() {
        var last = Float.NaN
        for (i in -100..150) {
            val l = lean(keepWarm(floatArrayOf(1.8f, 1f, 1f, 1.8f * Math.pow(2.0, i / 100.0).toFloat())))
            if (!last.isNaN()) assertTrue("at $i: $last then $l", l - last in 0.004f..0.011f)
            last = l
        }
    }
}
