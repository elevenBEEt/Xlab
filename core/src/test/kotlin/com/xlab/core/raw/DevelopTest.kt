package com.xlab.core.raw

import com.xlab.core.night.meta
import com.xlab.core.night.mergeBurst
import com.xlab.core.night.raw
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DevelopTest {
    private val color = floatArrayOf(0.5f, 0.25f, 0.125f)
    private fun flat(cfa: Cfa) = BayerImage(64, 48, FloatArray(64 * 48) { color[cfa.channel(it % 64, it / 64)] })

    @Test fun flatColorDemosaicsExactlyForEveryPattern() {
        for (cfa in Cfa.entries) {
            val p = FloatArray(3)
            for (y in 0 until 48) for (x in 0 until 64) {
                demosaicPixel(flat(cfa), cfa, x, y, p)
                for (c in 0..2) assertEquals("$cfa $x,$y", color[c], p[c], 0.002f)
            }
        }
    }

    @Test fun toneCurveKeepsEndsAndLiftsShadows() {
        assertEquals(0f, displayTone(0f, 1f, 0.3f), 1e-5f); assertEquals(1f, displayTone(1f, 1f, 0.3f), 1e-4f)
        assertTrue(displayTone(0.05f, 1f, 0.3f) > 0.05f)
        for (white in listOf(1f, 1.25f, 4f)) {
            var last = -1f
            for (i in 0..400) { val v = displayTone(i / 400f * white, white, 0.3f); assertTrue(v >= last); last = v }
        }
    }

    @Test fun developsWithoutShadingMapAndGivesNeutralGrey() {
        val m = meta(gains = floatArrayOf(2f, 1f, 1f, 1.6f))
        val b = BayerImage(128, 96, FloatArray(128 * 96) { floatArrayOf(0.1f, 0.2f, 0.125f)[Cfa.RGGB.channel(it % 128, it / 128)] })
        val out = develop(MergedRaw(b, 1f), m, DevelopParams())
        val p = out.rgb(64, 48)
        assertTrue(p.joinToString(), abs(p[0] - p[1]) < 0.01f && abs(p[1] - p[2]) < 0.01f && p[1] > 0.3f)
    }

    @Test fun noiseBelowBlackNeverBecomesAColoredSpeck() {
        val m = RawMeta(
            Cfa.RGGB, FloatArray(4) { 64f }, 1023f, floatArrayOf(1f, 1f, 1f, 1f),
            floatArrayOf(1.6f, -0.5f, -0.1f, -0.2f, 1.5f, -0.3f, 0f, -0.6f, 1.6f), null, 4e-4f, 2e-5f,
        )
        // green reads slightly under black while blue reads slightly over it
        val b = BayerImage(64, 48, FloatArray(64 * 48) { floatArrayOf(0f, -0.02f, 0.02f)[Cfa.RGGB.channel(it % 64, it / 64)] })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(b, 1f), m, DevelopParams(denoise = 0f), native).rgb(32, 24)
            assertTrue("native $native: ${p.joinToString()}", p.max() < 0.02f)
        }
    }

    @Test fun shadingMapBrightensCorners() {
        val map = FloatArray(3 * 3 * 4) { val i = it / 4; if (i == 4) 1f else 2f }
        val m = meta().copy(shading = ShadingMap(3, 3, map))
        val b = BayerImage(128, 96, FloatArray(128 * 96) { 0.1f })
        val out = develop(MergedRaw(b, 1f), m, DevelopParams())
        assertTrue(out.rgb(2, 2)[1] > out.rgb(64, 48)[1] + 0.05f)
    }

    private fun grain(p: PackedImage, x0: Int, x1: Int): Float {
        val v = ArrayList<Float>()
        for (y in 20 until p.height - 20) for (x in x0 until x1) v += p.rgb(x, y)[1]
        val m = v.average(); return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).toFloat()
    }

    @Test fun denoiseHalvesNoiseAndKeepsEdges() {
        val frame = raw(256, 128, 3) { x, _ -> if (x < 128) 0.05f else 0.5f }
        val merged = mergeBurst(listOf(frame), meta())
        val off = develop(merged, meta(), DevelopParams(denoise = 0f)); val on = develop(merged, meta(), DevelopParams(denoise = 1f))
        assertTrue("${grain(off, 20, 108)} -> ${grain(on, 20, 108)}", grain(on, 20, 108) < grain(off, 20, 108) / 2f)
        fun step(p: PackedImage) = (20 until 108).map { p.rgb(131, it)[1] - p.rgb(124, it)[1] }.average()
        assertTrue(step(on) > step(off) * 0.9)
    }

    @Test fun localToneLiftsShadowsKeepsHighlightDetailAndHasNoHalo() {
        val b = BayerImage(512, 256, FloatArray(512 * 256) { if (it % 512 < 256) 0.01f else 0.8f })
        val m = meta().copy(noiseS = 1e-7f, noiseO = 1e-9f)
        val out = develop(MergedRaw(b, 1f), m, DevelopParams(exposureGain = 4f, localTone = 1f, denoise = 0f))
        val plain = develop(MergedRaw(b, 1f), m, DevelopParams(exposureGain = 4f, localTone = 0f, denoise = 0f))
        assertTrue(out.rgb(40, 128)[1] > plain.rgb(40, 128)[1])
        assertTrue(out.rgb(470, 128)[1] < 0.995f)
        val dark = out.rgb(20, 128)[1]; val bright = out.rgb(490, 128)[1]; val step = bright - dark
        for (x in 0 until 512) if (x !in 250..261) {
            val v = out.rgb(x, 128)[1]; val want = if (x < 256) dark else bright
            assertTrue("halo at $x: $v vs $want", abs(v - want) < 0.01f * step + 0.002f)
        }
    }
}
