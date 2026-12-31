package com.xlab.core.raw

import com.xlab.core.camera.zoomCrop
import com.xlab.core.night.meta
import com.xlab.core.night.mergeBurst
import com.xlab.core.night.raw
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log2
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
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

    /** How far off the colors are, and the brightness, over a picture of [scene] taken through the sensor's color pattern. */
    private fun misses(cfa: Cfa, scene: (Int, Int) -> FloatArray): Pair<Double, Double> {
        val w = 160
        val h = 120
        val b = BayerImage(w, h, FloatArray(w * h) { scene(it % w, it / w)[cfa.channel(it % w, it / w)] })
        val p = FloatArray(3)
        var tint = 0.0
        var light = 0.0
        // compared as the eye would, on a scale of square roots
        for (y in 4 until h - 4) for (x in 4 until w - 4) {
            demosaicPixel(b, cfa, x, y, p)
            val d = scene(x, y).let { t -> FloatArray(3) { sqrt(p[it].coerceIn(0f, 1f)) - sqrt(t[it].coerceIn(0f, 1f)) } }
            light += abs(d.average())
            tint += d.max() - d.min()
        }
        val n = (w - 8) * (h - 8)
        return tint / n to light / n
    }

    /** How much of a pixel lies beyond a tilted edge. */
    private fun beyond(x: Int, y: Int, slope: Float) = (x - 60f - slope * y).let { minOf(it, 40f - it) + 0.5f }.coerceIn(0f, 1f)

    @Test fun darkBeamsBeforeABrightSkyGetNoColoredDots() {
        for (cfa in Cfa.entries) for (slope in listOf(0.05f, 0.35f, -0.6f)) for (upright in listOf(true, false)) {
            val (tint, light) = misses(cfa) { x, y -> (0.05f + 2.95f * (if (upright) beyond(x, y, slope) else beyond(y, x - 50, slope))).let { floatArrayOf(it, it, it) } }
            assertTrue("$cfa, slope $slope, upright $upright: tint $tint, light $light", tint < 0.0035 && light < 0.002)
        }
    }

    @Test fun strongColorsKeepTheirEdges() {
        val leaf = floatArrayOf(0.08f, 0.3f, 0.04f)
        val red = floatArrayOf(0.6f, 0.06f, 0.08f)
        for (slope in listOf(0.05f, 0.35f, -0.6f)) {
            val (tint, light) = misses(Cfa.GRBG) { x, y -> beyond(x, y, slope).let { a -> FloatArray(3) { leaf[it] + (red[it] - leaf[it]) * a } } }
            assertTrue("slope $slope: tint $tint, light $light", tint < 0.006 && light < 0.002)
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

    /** Manual can take a single frame. It has more grain than several, and must neither get brighter nor lose its edges for that. */
    @Test fun oneFrameHasMoreGrainButTheSameLightAndEdges() {
        // in the dark: half of it is nearly black
        val seen = listOf(1, 5, 10).associateWith { n ->
            val frames = List(n) { raw(256, 128, 40L + it) { x, _ -> if (x < 128) 0.01f else 0.06f } }
            develop(mergeBurst(frames, meta(), reference = 0), meta(), DevelopParams(4f, 0.35f, 0.6f, 0.3f))
        }
        fun light(p: PackedImage, x: Int) = (20 until 108).map { p.rgb(x, it)[1] }.average()
        for ((n, p) in seen) println("$n frames: grain in the dark ${grain(p, 20, 108) * 255}, beside it ${grain(p, 148, 236) * 255} of 255, edge ${light(p, 132) - light(p, 123)}, light ${light(p, 60)} and ${light(p, 200)}")
        val one = seen.getValue(1)
        val five = seen.getValue(5)
        assertTrue(grain(one, 148, 236) in grain(five, 148, 236)..4f * grain(five, 148, 236))
        for (x in listOf(60, 200)) assertEquals(light(five, x), light(one, x), 0.03)
        assertTrue(light(one, 132) - light(one, 123) > 0.85 * (light(five, 132) - light(five, 123)))
    }

    @Test fun localToneLiftsShadowsKeepsHighlightDetailAndHasNoHalo() {
        // the black strip below shows that the dark half is no haze
        val b = BayerImage(512, 256, FloatArray(512 * 256) { if (it / 512 >= 244) 0.0001f else if (it % 512 < 256) 0.01f else 0.8f })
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

    private fun quiet() = meta().copy(noiseS = 1e-7f, noiseO = 1e-9f)

    /** Corners twice as dark as the middle, as with a real lens. */
    private val lens = ShadingMap(3, 3, FloatArray(36) { if (it / 4 == 4) 1f else 2f })

    @Test fun brightCloudsNearTheCornerKeepTheirDetail() {
        // the sensor recorded 0.6 and 0.9, both far from its limit in the corner
        val b = BayerImage(256, 192, FloatArray(256 * 192) { if (it % 256 / 8 % 2 == 0) 0.6f else 0.9f })
        for (native in listOf(false, true)) for (local in listOf(0f, 0.5f)) {
            val out = develop(MergedRaw(b, 1f), quiet().copy(shading = lens), DevelopParams(1.5f, local, 0f), native)
            val step = out.rgb(12, 4)[1] - out.rgb(4, 4)[1]
            assertTrue("native $native, local $local: $step", step > 0.02f)
        }
    }

    @Test fun sunlitGravelKeepsItsTexture() {
        // small sunlit stones, in a scene that is mostly shade, through a lens as dark in its corners as this phone's
        val real = ShadingMap(3, 3, FloatArray(36) { if (it / 4 == 4) 1f else if (it / 4 % 2 == 0) 5.5f else 2.2f })
        val b = BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            if (x !in 160 until 352 || y !in 100 until 220) 0.01f + 0.02f * (x / 32 % 2) else if ((x / 6 + y / 6) % 2 == 0) 0.45f else 0.7f
        })
        for (native in listOf(false, true)) {
            val out = develop(MergedRaw(b, 1f), quiet().copy(shading = real), DevelopParams(5.6f, 0.5f, 0f), native)
            val stones = (240 until 288).flatMap { x -> (130 until 180).map { y -> out.rgb(x, y)[1] } }.sorted()
            val step = stones[stones.size * 9 / 10] - stones[stones.size / 10]
            assertTrue("native $native: $step", step > 0.1f)
        }
    }

    @Test fun flatSurfacesStayFlatBesideAnEdge() {
        // two smooth bright surfaces that meet, as a wall against the sky. The size matters: halos grow with the picture
        val w = 1024
        val h = 768
        for ((dark, bright) in listOf(0.35f to 0.7f, 0.2f to 0.7f, 0.5f to 0.7f)) {
            val b = BayerImage(w, h, FloatArray(w * h) { if (it / w !in 192 until 576 || it % w !in 256 until 768) 0.02f else if (it % w < 512) dark else bright })
            for (native in listOf(false, true)) {
                val out = develop(MergedRaw(b, 1f), meta(), DevelopParams(4f, 0.5f, 0f), native)
                for (side in listOf(-1, 1)) {
                    val line = (3..120).map { out.rgb(512 + side * it, 384)[1] * 255f }
                    assertTrue("native $native, $dark beside $bright, side $side: ${line.min()} to ${line.max()}", line.max() - line.min() < 16f) // 14 from the local brightening itself. Texture measured against the coarse grid made it 30
                }
            }
        }
    }

    @Test fun blownSkyIsWhiteNotGreyEverywhere() {
        val b = BayerImage(512, 384, FloatArray(512 * 384) { if (it / 512 < 192) 1f else 0.02f })
        val m = meta(gains = floatArrayOf(1.9f, 1f, 1f, 1.6f)).copy(shading = lens, noiseS = 1e-7f, noiseO = 1e-9f)
        for (native in listOf(false, true)) for (gain in listOf(1f, 2f, 4f)) {
            val out = develop(MergedRaw(b, 1f), m, DevelopParams(gain, 0.5f, 0f), native)
            for ((x, y) in listOf(8 to 8, 256 to 100, 256 to 180, 500 to 60)) {
                val p = out.rgb(x, y)
                assertTrue("native $native, gain $gain at $x,$y: ${p.joinToString()}", p.min() > 0.975f)
            }
        }
    }

    @Test fun skyFadesToWhiteWithoutAColoredEdge() {
        // a blue sky getting brighter to the right until every color is past the sensor's limit
        val sky = floatArrayOf(0.45f, 0.7f, 1f)
        val wb = floatArrayOf(1.9f, 1f, 1f, 1.6f)
        val matrix = floatArrayOf(1.7f, -0.5f, -0.2f, -0.25f, 1.6f, -0.35f, 0.05f, -0.6f, 1.55f)
        val m = RawMeta(Cfa.RGGB, FloatArray(4) { 64f }, 1023f, wb, matrix, null, 1e-7f, 1e-9f)
        val b = BayerImage(512, 64, FloatArray(512 * 64) {
            val c = Cfa.RGGB.channel(it % 512, it / 512)
            minOf(1f, sky[c] * (0.2f + 2.6f * (it % 512) / 512f) / floatArrayOf(1.9f, 1f, 1.6f)[c])
        })
        for (native in listOf(false, true)) {
            val out = develop(MergedRaw(b, 1f), m, DevelopParams(1f, 0.5f, 0f), native)
            var last = 0f
            for (x in 8 until 504) {
                val p = out.rgb(x, 32)
                assertTrue("native $native, $x turned cyan: ${p.joinToString()}", p[1] <= p[2] + 0.004f)
                assertTrue("native $native, $x got darker: ${p.joinToString()}", p[1] > last - 0.004f)
                last = p[1]
            }
        }
    }

    @Test fun hdrKeepsRealBlacks() {
        // mostly garden and sky, with a few percent of deep shade
        val b = BayerImage(512, 384, FloatArray(512 * 384) { val x = it % 512; if (x < 40) 0.0012f else if (x < 300) 0.03f else 0.6f })
        for (native in listOf(false, true)) {
            val out = develop(MergedRaw(b, 1f), quiet(), DevelopParams(2f, 0.5f, 0f), native)
            assertTrue("native $native shade ${out.rgb(10, 200)[1]}", out.rgb(10, 200)[1] < 0.03f)
            assertTrue("native $native garden ${out.rgb(200, 200)[1]}", out.rgb(200, 200)[1] > 0.27f)
        }
    }

    /** HDR is there for the shade. It lifted black hair and black cloth just as much, which turned them grey. */
    @Test fun hdrLiftsTheShadeButNotWhatIsBlack() {
        // a wall, shade, cloth that the lamp shines on and cloth that it does not, with small areas as black as can be
        fun room(light: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            light * when { x < 10 -> 0.0005f; x < 100 -> 0.008f; x < 200 -> 0.014f; x < 330 -> 0.06f; else -> 0.5f }
        })
        for (native in listOf(false, true)) for (light in listOf(1f, 0.5f)) for (auto in listOf(1f, 0.5f)) {
            fun shown(tone: Float) = develop(MergedRaw(room(light), 1f), quiet(), DevelopParams(1f, tone, 0f, auto = auto), native).let { p -> listOf(55, 150, 265, 450).map { x -> p.rgb(x, 200)[1] * 255 } }
            val photo = shown(0.35f)
            for (tone in listOf(0.5f, 1f)) {
                val hdr = shown(tone)
                val all = "native $native light $light auto $auto tone $tone: photo $photo hdr $hdr"
                println("BLACKS $all")
                assertTrue("$all: black cloth", hdr[0] < photo[0] + 2f) // was up to 7 more
                assertTrue("$all: black cloth in the light of the lamp", hdr[1] < photo[1] + 10f * tone) // was up to 12 more
                assertTrue("$all: the shade", auto == 1f || hdr[2] > photo[2] + 4f)
                // darker stays darker, all the way
                assertTrue(all, hdr.zipWithNext().all { (a, b) -> b > a + 10f })
            }
        }
    }

    @Test fun cloudsSurviveWhereOnlyGreenIsFull() {
        // white cloud and brighter white cloud: green is at its limit in both, red and blue are not
        val wb = floatArrayOf(1.9f, 1f, 1f, 1.6f)
        val m = meta(gains = wb).copy(noiseS = 1e-7f, noiseO = 1e-9f)
        val b = BayerImage(256, 64, FloatArray(256 * 64) {
            val light = if (it % 256 < 128) 1.1f else 1.45f
            minOf(1f, light / wb[Cfa.RGGB.plane(it % 256, it / 256)])
        })
        for (native in listOf(false, true)) {
            val out = develop(MergedRaw(b, 1f), m, DevelopParams(1.5f, 0.5f, 0f), native)
            val near = out.rgb(40, 32); val far = out.rgb(220, 32)
            assertTrue("native $native: ${near.joinToString()} ${far.joinToString()}", far[1] - near[1] > 0.02f)
            for (c in listOf(near, far)) assertTrue("native $native not white: ${c.joinToString()}", c.max() - c.min() < 0.02f)
        }
    }

    @Test fun brightSkyBehindADarkPorchStaysBlue() {
        // a clear sky far over white once the porch is made readable: without help all three colors land within 0.015 of each other
        val sky = floatArrayOf(0.42f, 0.6f, 0.95f)
        val b = BayerImage(512, 384, FloatArray(512 * 384) { if (it / 512 < 190) sky[Cfa.RGGB.channel(it % 512, it / 512)] else 0.02f })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(b, 1f), quiet(), DevelopParams(4f, 0.5f, 0f), native).rgb(256, 60)
            assertTrue("native $native washed out: ${p.joinToString()}", p[2] - p[0] > 0.05f)
            assertTrue("native $native too dark: ${p.joinToString()}", p[1] > 0.6f)
        }
    }

    @Test fun whiteWallInShadeLooksWhiteNotGrey() {
        // a room without any direct light: the white wall is the brightest thing in it
        val b = BayerImage(512, 384, FloatArray(512 * 384) { if (it % 512 < 300) 0.3f else 0.06f })
        for (native in listOf(false, true)) {
            val out = develop(MergedRaw(b, 1f), quiet(), DevelopParams(1f, 0.5f, 0f), native)
            assertTrue("native $native wall: ${out.rgb(150, 200)[1]}", out.rgb(150, 200)[1] > 0.67f) // was 0.56. Aiming higher bleaches skies in real photos
        }
    }

    /** A pale hall: mostly white floor and wall, a few people, no direct light. The camera's own reading makes it far too bright. */
    private fun hall(light: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
        light * when (it % 512) { in 0 until 40 -> 0.04f; in 40 until 430 -> 0.24f; else -> 0.42f }
    })

    /** Motorbikes with their black tyres under a roof, and the sky behind them. */
    private fun roof(light: Float) = BayerImage(512, 384, FloatArray(512 * 384) { light * if (it % 512 < 10) 0.002f else if (it % 512 < 360) 0.02f else 0.7f })

    @Test fun aPaleHallIsNotWashedOut() {
        for (native in listOf(false, true)) {
            val v = develop(MergedRaw(hall(1f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f), native).rgb(200, 200)[1]
            assertTrue("native $native: $v", v in 0.48f..0.62f) // was 0.68
        }
    }

    @Test fun whatStandsInTheShadeBeforeABrightSkyIsReadable() {
        for (native in listOf(false, true)) {
            val out = develop(MergedRaw(roof(1f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f), native)
            assertTrue("native $native shade: ${out.rgb(150, 200)[1]}", out.rgb(150, 200)[1] > 0.27f) // was 0.21
            assertTrue("native $native sky: ${out.rgb(480, 200)[1]}", out.rgb(480, 200)[1] in 0.8f..0.97f)
        }
    }

    /** A room with a white wall, black panels, a small window and a pale sheet with folds, [times] as light as the wall. */
    private fun bedroom(times: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        minOf(1f, 0.05f * when {
            x < 120 -> 1.25f
            x in 180 until 250 && y in 150 until 215 -> 60f
            x < 280 -> 1f
            x < 380 -> 0.06f
            else -> times * if ((x / 12 + y / 12) % 3 == 0) 0.55f else 1f
        })
    })

    private fun byDay(room: BayerImage, dim: Float, native: Boolean, face: com.xlab.core.face.Area? = null) =
        develop(MergedRaw(room, 1f), quiet(), DevelopParams(4f, 0.35f, 0f, 0.3f, face = face, dim = dim), native)

    @Test fun aRoomByDayDoesNotGlare() {
        for (native in listOf(false, true)) for (times in listOf(1f, 2.5f, 3f)) {
            val out = byDay(bedroom(times), -1.39f, native)
            val sheet = (390 until 500 step 6).flatMap { x -> (20 until 370 step 6).map { y -> out.rgb(x, y)[1] * 255 } }.sorted()
            val (fold, light) = listOf(sheet[sheet.size / 10], sheet[sheet.size * 9 / 10])
            val wall = out.rgb(150, 60)[1] * 255
            println("SHEET native $native x$times: wall $wall, folds $fold, light $light")
            // the same wall and sheet are 121 to 156 and up to 196 in photos the phone takes itself, and were 155 to 188 and 230
            assertTrue("native $native x$times wall: $wall", wall in 125f..150f)
            assertTrue("native $native x$times light: $light", light < 222)
            assertTrue("native $native x$times folds: $fold of $light", light - fold > 25)
        }
    }

    /** Outdoors nothing changes, by lamplight only a pale thing that would glare gets darker, and on the way there two photos in a row look alike. */
    @Test fun onlyARoomByDayGetsLessBrightAndNothingJumps() {
        for (native in listOf(false, true)) {
            fun wall(dim: Float) = byDay(bedroom(2.5f), dim, native).rgb(150, 60)[1] * 255
            assertEquals("native $native", wall(-3f), wall(-2f), 0.01f)
            fun plain(dim: Float) = byDay(bedroom(1f), dim, native).rgb(150, 60)[1] * 255
            println("SHEET native $native by lamplight: wall with a pale sheet ${wall(-0.3f)}, outdoors ${wall(-2f)}, with a plain one ${plain(-0.3f)}, outdoors ${plain(-2f)}")
            assertTrue("native $native: the wall is not grey", plain(-0.3f) > 143f)
            // a tenth of a stop apart
            val all = List(53) { wall(-2f + it * 0.0387f) }
            println("SHEET native $native from outdoors to lamplight: ${all.filterIndexed { i, _ -> i % 4 == 0 }}")
            all.zipWithNext { a, b -> assertEquals("native $native", a, b, 2.5f) }
        }
    }

    /** Outdoors is far from a room by day, even under clouds, so skies and snow stay as they are however much of the picture they fill. */
    @Test fun skiesAndSnowOutdoorsStayBright() {
        for (native in listOf(false, true)) {
            for (share in listOf(0.3f, 0.5f)) for (stops in listOf(2, 3)) {
                val street = BayerImage(512, 384, FloatArray(512 * 384) { if (it / 512 < share * 384) 0.03f * (1 shl stops) else 0.03f * if ((it % 512 / 16 + it / 512 / 16) % 2 == 0) 1.3f else 0.7f })
                val out = byDay(street, dimFor(2_000_000, 100), native)
                val sky = out.rgb(200, 40)[1] * 255
                println("SHEET native $native sky $share, $stops stops: $sky")
                assertTrue("native $native sky $share, $stops stops", byDay(street, -0.3f, native).data.contentEquals(out.data))
                if (stops == 3) assertTrue("native $native sky $share: $sky", sky in 225f..250f)
            }
            val snow = byDay(BayerImage(512, 384, FloatArray(512 * 384) { if (it % 512 < 60) 0.02f else 0.4f }), dimFor(1_000_000, 50), native).rgb(300, 200)[1] * 255
            println("SHEET native $native snow: $snow")
            assertTrue("native $native snow: $snow", snow > 155)
        }
    }

    /** A pale room with black wood and a window of [share] of the picture, [light] times as light as white. */
    private fun roomWithAWindow(share: Float, light: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        val half = sqrt(share * 512 * 384) / 2f
        (if (abs(x - 300) < half * 1.1f && abs(y - 160) < half / 1.1f) light else if (y > 330) 0.01f else if (y > 270) 0.05f else 0.12f + 0.03f * x / 512) / 8f
    })

    /** Someone steps back or turns a little and the window fills more of the picture. It is white anyway, so the room must not go dark for it. */
    @Test fun aWindowThatFillsMoreOfThePictureDoesNotDarkenTheRoom() {
        for (native in listOf(false, true)) for (dim in listOf(-1.3f, -0.6f)) for (light in listOf(2f, 8f)) for (tone in listOf(0.35f, 0.5f)) {
            val shares = listOf(0.03f, 0.04f, 0.045f, 0.05f, 0.055f, 0.06f, 0.08f, 0.12f, 0.16f, 0.18f, 0.2f, 0.22f, 0.25f, 0.3f, 0.35f, 0.4f)
            val walls = shares.map { develop(MergedRaw(roomWithAWindow(it, light), 1f), quiet(), DevelopParams(8f, tone, 0f, dim = dim), native).rgb(40, 60)[1] * 255 }
            val all = "native $native dim $dim window $light tone $tone: " + shares.zip(walls).joinToString { (s, w) -> "%.1f%% %.0f".format(s * 100, w) }
            println("ROOMWINDOW $all")
            assertTrue("$all: nothing jumps", walls.zipWithNext().all { (a, b) -> abs(a - b) < 8f })
            assertTrue("$all: the room stays as light", walls.take(11).min() > walls[0] - 10f)
        }
    }

    /** A lamp and a window so small that it is only half sure to be one. Kotlin and C++ have to be equally sure. */
    @Test fun aSmallWindowBesideALampIsTheSameInBothWays() {
        fun lamp(x: Int, y: Int) = minOf(hypot(x - 512f, y - 220f), hypot(x - 512f, y - 380f))
        for (tall in listOf(79, 102)) {
            val drawn = BayerImage(1024, 768, FloatArray(1024 * 768) {
                val x = it % 1024
                val y = it / 1024
                val there = when {
                    lamp(x, y) < 24f -> 8f
                    x in 20 until 120 && y in 100 until 100 + tall -> 4f
                    x in 472 until 552 && y in 260 until 340 || y > 720 -> 0.002f
                    y > 480 -> 0.02f
                    else -> 0.06f + 2.5f * exp(-(lamp(x, y) / 130f).pow(4))
                }
                (there + 0.1f * exp(-lamp(x, y) / 110f)) / 8f
            })
            val (a, b) = listOf(false, true).map { develop(MergedRaw(drawn, 30f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = -1f, auto = 0.5f, asked = 1f), it).rgb(60, 600)[1] * 255 }
            assertEquals("$tall", a, b, 1f)
        }
    }

    /** A window and a lamp together: whether the haze comes from the lamp is a guess that a slightly lighter wall can turn. The room must not change with it. */
    @Test fun aLampBesideAWindowDoesNotMakeTheRoomJump() {
        class Room(val share: Float, val window: Float, val glow: Float, val wide: Float, val lampX: Int, val lampY: Int, val radius: Float, val wall: Float, val floor: Int, val dark: Float, val dim: Float, val ring: Int = 2)
        val rooms = listOf(
            Room(0.246f, 4.15f, 0.147f, 45.6f, 147, 170, 11.8f, 0.168f, 318, 0.0165f, -0.89f),
            Room(0.251f, 3.12f, 0.165f, 54f, 90, 38, 11.6f, 0.202f, 190, 0.0075f, -0.88f),
            Room(0.271f, 4.51f, 0.235f, 37.7f, 120, 62, 10.7f, 0.088f, 276, 0.0113f, -0.84f),
            // here the light of the room moves from one step of the histogram to the next
            Room(0.224f, 2.84f, 0.06f, 38.8f, 45, 168, 4.3f, 0.241f, 323, 0.0036f, -1.22f, ring = 1),
        )
        for (room in rooms) for (native in listOf(false, true)) {
            val half = sqrt(room.share * 512 * 384) / 2f
            val walls = (0 until 24).map { step ->
                val drawn = BayerImage(512, 384, FloatArray(512 * 384) {
                    val x = it % 512
                    val y = it / 512
                    val out = hypot(maxOf(abs(x - 330) - half * 1.1f, 0f), maxOf(abs(y - 150) - half / 1.1f, 0f))
                    val lamp = hypot((x - room.lampX).toFloat(), (y - room.lampY).toFloat())
                    val light = if (out == 0f) room.window else if (lamp < room.radius) 8f else {
                        val texture = (1f + 0.25f * sin(x * 0.05f) + 0.1f * sin(y * 0.9f)) * (0.7f + 0.6f * y / 384f)
                        val shade = out < 8f || y > room.floor || abs(lamp - room.radius - 14f * room.ring) < 6f * room.ring
                        val there = if (shade) room.dark else room.wall * (1.01f.pow(step) * texture + 0.4f * exp(-lamp / 60f))
                        there + room.glow * (exp(-out / room.wide) + 0.7f * exp(-lamp / room.wide))
                    }
                    light / 8f
                })
                develop(MergedRaw(drawn, 1f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = room.dim), native).rgb(200, 20)[1] * 255
            }
            val most = walls.zipWithNext().maxOf { (a, b) -> abs(a - b) }
            assertTrue("native $native, window ${room.window}: $most in $walls", most < 2f)
        }
    }

    /** Coming closer to a lampshade, or it filling a little more than a twentieth of the picture, must not turn the room dark either. */
    @Test fun aLargeLampshadeDoesNotMakeTheRoomJump() {
        for (native in listOf(false, true)) {
            val walls = (38..48).map { radius ->
                val room = BayerImage(400, 300, FloatArray(400 * 300) {
                    val x = it % 400
                    val y = it / 400
                    val away = hypot(x - 60f, y - 50f) - radius
                    val wall = if (y > 250) 0.03f else 0.12f * (1.35f - 0.75f * x / 400f) * (1f + 0.06f * sin(x * 0.9f + y * 0.4f))
                    (if (away <= 0f) 3f else wall + 0.05f / (1f + away / 12f).pow(2)) / 8f
                })
                develop(MergedRaw(room, 1f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = -1.2f), native).rgb(230, 60)[1] * 255
            }
            val most = walls.zipWithNext().maxOf { (a, b) -> abs(a - b) }
            assertTrue("native $native: $most in $walls", most < 2f)
        }
    }

    /** Most windows are dimmer at the bottom. A little more light, or a little more of it in the picture, must not let the light of the room fall from the window onto the wall. */
    @Test fun aWindowWithADimmerPartDoesNotMakeTheRoomJump() {
        fun room(window: Float, light: Float, lamp: Boolean) = BayerImage(400, 300, FloatArray(400 * 300) {
            val x = it % 400
            val y = it / 400
            val edge = 400 * (1f - window)
            val wall = if (y > 250) 0.05f else 0.2f * (1.35f - 0.75f * x / 400f) * (1f + 0.06f * sin(x * 0.9f + y * 0.4f))
            val away = hypot(x - 60f, y - 50f) - 12f
            val there = if (x > edge && y < 230) 6f * 6f.pow(-y / 230f) else wall + 0.06f / (1f + maxOf(0f, edge - x) / 30f)
            light * (if (lamp && away <= 0f) 6f else there + if (lamp) 0.05f / (1f + away / 12f).pow(2) else 0f) / 8f
        })
        for (native in listOf(false, true)) for (lamp in listOf(false, true)) for (grows in listOf(false, true)) {
            val walls = (0..24).map { step ->
                val drawn = if (grows) room(0.03f + 0.01f * step, 1f, lamp) else room(0.2f, 0.5f * 1.06f.pow(step), lamp)
                develop(MergedRaw(drawn, 1f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = -1.2f), native).rgb(200, 60)[1] * 255
            }
            val most = walls.zipWithNext().maxOf { (a, b) -> abs(a - b) }
            assertTrue("native $native lamp $lamp grows $grows: $most in $walls", most < if (grows) 16f else 8f)
        }
    }

    /** The wall lit by a lamp is no window. A lamp makes the camera measure as much light as by day, and with the rule for windows its room got lighter. */
    @Test fun aWallLitByALampIsNoWindow() {
        fun lamp(x: Int, y: Int) = minOf(hypot(x - 512f, y - 220f), hypot(x - 512f, y - 380f))
        for (native in listOf(false, true)) {
            fun shown(wide: Float) = develop(MergedRaw(BayerImage(1024, 768, FloatArray(1024 * 768) {
                val x = it % 1024
                val y = it / 1024
                val there = when {
                    lamp(x, y) < 24f -> 8f
                    x in 472 until 552 && y in 260 until 340 -> 0.002f
                    y > 720 -> 0.002f
                    y > 480 -> 0.035f
                    else -> 0.06f + 2.5f * exp(-(lamp(x, y) / wide).pow(4))
                }
                (there + 0.1f * exp(-lamp(x, y) / 110f)) / 8f
            }), 30f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = -1f), native).rgb(60, 600)[1] * 255
            val wall = shown(110f)
            // it came out at 90 with the rule for windows
            assertTrue("native $native: the wall is at $wall", wall in 80f..88f)
        }
    }

    /** In the evening and with a view that is most of the picture, the bright part still counts for how light the room may get. */
    @Test fun theEveningAndAWideViewStillCountTheBrightPart() {
        for (native in listOf(false, true)) {
            fun wall(share: Float, dim: Float) = develop(MergedRaw(roomWithAWindow(share, 8f), 1f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = dim), native).rgb(40, 60)[1] * 255
            val evening = listOf(0.12f, 0.3f, 0.4f).map { wall(it, 0f) }
            // with the rule for the day it was 124, 139 and 134, and white walls came out too light
            assertTrue("native $native: evening $evening", evening.all { it in 90f..108f })
            val view = listOf(0.12f, 0.4f, 0.55f).map { wall(it, -1.3f) }
            assertTrue("native $native: view $view", view[0] - view[1] > 5f && view[1] - view[2] > 10f)
        }
    }

    /** Whoever is in the room stays as light as before. */
    @Test fun aRoomByDayLeavesAFaceAlone() {
        val face = com.xlab.core.face.Area(0.03f, 0.3f, 0.2f, 0.7f)
        for (native in listOf(false, true)) for (skin in listOf(0.03f, 0.09f)) for (times in listOf(1f, 4f)) {
            val room = bedroom(times)
            for (y in 115 until 269) for (x in 15 until 103) room.data[y * 512 + x] = skin
            val (before, now) = listOf(0f, -1.39f).map { byDay(room, it, native, face).rgb(60, 190)[1] * 255 }
            println("SHEET native $native skin $skin x$times: $before $now")
            assertEquals("native $native skin $skin x$times", before, now, 3f)
        }
    }

    @Test fun aWrongReadingIsMostlyPutRight() {
        // the same place, once read a stop brighter than the other time
        for (native in listOf(false, true)) {
            fun shown(gain: Float, auto: Float) = develop(MergedRaw(hall(1f), 1f), quiet(), DevelopParams(gain, 0.35f, 0f, auto = auto), native).rgb(200, 200)[1]
            val corrected = shown(2f, 1f) - shown(1f, 1f)
            val asRead = shown(2f, 0f) - shown(1f, 0f)
            assertTrue("native $native: $corrected of $asRead", asRead > 0.15f && corrected < 0.5f * asRead)
        }
    }

    @Test fun theDarkLeavesMoreToTheCamerasReading() {
        assertEquals(1f, autoFor(2_000_000, 50), 0f)
        assertEquals(1f, autoFor(20_000_000, 457), 0f) // a room by day
        assertEquals(0.5f, autoFor(33_333_333, 6400), 1e-6f)
        assertTrue(autoFor(33_333_333, 1600) in 0.6f..0.9f)
    }

    @Test fun aTapOnlyChangesWhatIsBadlyLit() {
        fun shown(scene: BayerImage, gain: Float, spot: Spot?, native: Boolean, x: Int) = develop(MergedRaw(scene, 1f), quiet(), DevelopParams(gain, 0.35f, 0f, spot = spot), native).rgb(x, 200)[1]
        for (native in listOf(false, true)) {
            // most people tap to focus. On something that is well lit already nothing may change
            assertEquals("native $native", shown(hall(1f), 1f, null, native, 200), shown(hall(1f), 1f, Spot(0.4f, 0.5f), native, 200), 0.03f)
            // tapping the sky makes the camera read the whole scene three stops darker, which must not leave the shade black
            val shade = shown(roof(1f), 0.125f, Spot(0.93f, 0.5f), native, 150)
            assertTrue("native $native shade $shade", shade > 0.15f)
            // what was tapped in deep shade comes up a little further than it would by itself
            val alone = shown(roof(0.4f), 1f, null, native, 150)
            val tapped = shown(roof(0.4f), 1f, Spot(0.3f, 0.5f), native, 150)
            assertTrue("native $native $alone -> $tapped", tapped - alone in 0.03f..0.08f)
        }
    }

    @Test fun aTapOnSomethingTooLightMakesThePhotoDarker() {
        for (native in listOf(false, true)) {
            fun shown(spot: Spot?) = develop(MergedRaw(roof(1f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, spot = spot), native).let { p -> listOf(150, 450).map { p.rgb(it, 200)[1] * 255 } }
            val (shade, sky) = shown(null)
            val (darker, tapped) = shown(Spot(0.93f, 0.5f))
            assertTrue("native $native: what was tapped, $sky -> $tapped", tapped < sky - 20f && tapped > 180f)
            assertTrue("native $native: the rest, $shade -> $darker", darker < shade - 8f && darker > 50f)
        }
    }

    /** A room by day: a pale wall, black wood below it, a bed and a small window. */
    private fun roomWithBlackWood() = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        if (x in 200 until 250 && y in 40 until 110) 1f else if (y < 160) 0.1f else if (y < 230) 0.015f else 0.07f
    })

    @Test fun aTapOnBlackWoodDoesNotWashOutTheRoom() {
        val tap = Spot(0.6f, 0.5f)
        // the camera reads only the black wood and asks for more than twice the light
        val before = com.xlab.core.night.Shot(20_000_000, 950)
        for (native in listOf(false, true)) for ((more, asked) in listOf(2.5f to 0f, 6f to 0f, 2.5f to 1f, 2.5f to -1f)) {
            val by = Math.pow(2.0, asked.toDouble()).toFloat()
            val now = com.xlab.core.night.Shot(40_000_000, (950 / 2 * more).toInt())
            fun shown(light: com.xlab.core.night.Shot, spot: Spot?) = develop(
                MergedRaw(roomWithBlackWood(), 1f), quiet(),
                DevelopParams((2 * by * light.light / before.light).toFloat(), 0.35f, 0f, auto = autoFor(light.exposureNs, light.iso), asked = asked, spot = spot, dim = dimFor(light.exposureNs, light.iso)), native,
            ).let { p -> listOf(400 to 80, 300 to 192, 400 to 300).map { (x, y) -> p.rgb(x, y)[1] * 255 } }
            val alone = shown(before, null)
            val was = shown(now, tap)
            val tapped = shown(com.xlab.core.camera.readingFor(now, before), tap)
            println("WOOD native $native, $more times the light, asked $asked: wall, wood, bed alone $alone, by the camera's reading $was, tapped $tapped")
            for (i in 0..2) assertTrue("native $native $i: ${alone[i]} -> ${tapped[i]}", tapped[i] - alone[i] in -1f..22f)
            assertTrue("native $native: what was tapped comes up a little, ${alone[1]} -> ${tapped[1]}", tapped[1] > alone[1])
        }
    }

    /** Someone in the middle of a picture, before a wall: skin and the wall in light, 0 to 1, and a dark coat below. */
    private fun portrait(skin: Float, wall: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        if (x in 180 until 330 && y in 80 until 250) skin else if (x in 100 until 410 && y >= 250) 0.02f * wall else wall
    })

    @Test fun aFaceIsLitWellAgainstTheLightAndInIt() {
        val face = com.xlab.core.face.Area(0.4f, 0.3f, 0.6f, 0.6f)
        fun shown(skin: Float, wall: Float, face: com.xlab.core.face.Area?, native: Boolean, auto: Float = 0.6f) =
            develop(MergedRaw(portrait(skin, wall), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, auto = auto, face = face), native).let { it.rgb(255, 170)[1] to it.rgb(50, 170)[1] }
        for (native in listOf(false, true)) {
            // against a window or a lit wall a face came out nearly black
            val (dark, before) = shown(0.045f, 0.4f, null, native)
            val (lit, after) = shown(0.045f, 0.4f, face, native)
            assertTrue("native $native against the light: $dark -> $lit", dark < 0.4f && lit in 0.42f..0.56f)
            assertTrue("native $native wall: $before -> $after", after in before - 0.01f..0.9f)
            // and in the light of a window, in a dark room, white like paper
            val (white, _) = shown(0.45f, 0.03f, null, native)
            val (skin, room) = shown(0.45f, 0.03f, face, native)
            assertTrue("native $native in the light: $white -> $skin", white > 0.72f && skin in 0.6f..0.69f)
            assertTrue("native $native room: $room", room > 0.15f)
            // one that is fine stays as it is
            val (fine, _) = shown(0.17f, 0.3f, null, native)
            assertEquals("native $native", fine, shown(0.17f, 0.3f, face, native).first, 0.02f)
        }
    }

    /**
     * Someone with black hair and a black shirt before a pale wall, a lamp above and behind. The lens spreads a little of all light over
     * the whole picture and more of it around the lamp. [haze] 0 is a perfect lens. [near] is how much of the wall's light reaches what is close.
     */
    private fun lampBehind(haze: Float, near: Float = 0f, tint: Float = 0f): BayerImage {
        fun there(x: Int, y: Int) = when {
            hypot(x - 256f, y - 40f) < 16f -> 8f
            x in 200 until 312 && y in 120 until 170 -> 0.008f
            x in 200 until 312 && y in 170 until 260 -> 0.065f
            x in 110 until 402 && y >= 260 -> 0.012f
            else -> 0.5f
        }
        var spread = FloatArray(512 * 384) { minOf(there(it % 512, it / 512), 1f) }
        // three averages over 25 pixels, one after the other, make a soft spot of 12 pixels
        if (near > 0f) repeat(3) {
            for (step in intArrayOf(1, 512)) {
                val old = spread
                spread = FloatArray(old.size) { i ->
                    val at = if (step == 1) i % 512 else i / 512
                    val last = if (step == 1) 511 else 383
                    (-12..12).sumOf { d -> old[i + ((at + d).coerceIn(0, last) - at) * step].toDouble() }.toFloat() / 25f
                }
            }
        }
        return BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            (there(x, y) + near * spread[it] + haze * (1f + tint * (Cfa.RGGB.channel(x, y) - 1)) * (0.016f + 0.09f / (1f + ((x - 256f).pow(2) + (y - 40f).pow(2)) / 90f.pow(2)))) / 4f
        })
    }

    @Test fun aLampBehindSomeoneLeavesNoHaze() {
        val face = com.xlab.core.face.Area(0.42f, 0.5f, 0.58f, 0.64f)
        for (native in listOf(false, true)) {
            fun shown(haze: Float) = develop(MergedRaw(lampBehind(haze), 1f), quiet(), DevelopParams(4f, 0.35f, 0f, face = face), native).let { p -> { x: Int, y: Int -> p.rgb(x, y)[1] } }
            val p = shown(1f)
            val clear = shown(0f)
            val all = "native $native hair ${p(256, 145)} face ${p(256, 215)} shirt ${p(256, 330)} wall ${p(40, 200)}, without haze ${clear(256, 145)} ${clear(256, 215)} ${clear(256, 330)} ${clear(40, 200)}"
            assertTrue("$all: hair and shirt must be black", p(256, 145) < 0.22f && p(256, 330) < 0.2f)
            assertTrue("$all: the face must be clear", p(256, 215) in 0.42f..0.58f)
            assertTrue("$all: the wall must be white", p(40, 200) > 0.72f)
            // and no light edge around the head
            assertEquals("$all: halo", p(120, 200), p(190, 200), 0.03f)
        }
    }

    /**
     * A pale wall with a bright window in a black frame and black panels below it. The lens spreads the window's light: most of it close by.
     * [glow] 1 is about what this phone's camera does, 0 a perfect lens.
     */
    private fun windowInAWall(glow: Float, frame: Float = 0.006f): BayerImage {
        val wall = 0.12f
        fun beyond(at: Int, from: Int, until: Int) = maxOf(from - at, at - until + 1, 0).toFloat()
        return BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val out = hypot(beyond(x, 216, 296), beyond(y, 90, 190))
            val there = if (out == 0f) 8f else if (out < 10f) frame else if (y > 270) 0.01f else wall
            (there + glow * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 8f
        })
    }

    /** The glow of a window is taken out of the wall beside it, but whoever stands there was lit on purpose. */
    @Test fun aFaceBesideAWindowStaysLight() {
        val room = windowInAWall(1f)
        for (native in listOf(false, true)) {
            val scene = BayerImage(512, 384, FloatArray(512 * 384) { if (it % 512 in 306 until 386 && it / 512 in 80 until 200) room.data[it] + 0.03f / 8f else room.data[it] })
            val p = develop(MergedRaw(scene, 1f), quiet(), DevelopParams(8f, 0.35f, 0f, face = com.xlab.core.face.Area(0.61f, 0.25f, 0.74f, 0.48f)), native)
            val (beside, away) = listOf(312, 345).map { p.rgb(it, 140)[1] * 255 }
            // it came out at 165 with the glow taken out of the skin as well, and at 181 without
            assertTrue("native $native: beside the window $beside, away from it $away", beside > 174f && away in 135f..160f)
        }
    }

    /** The wall is lit by the room, not by the window in it. What lies on it there is the lens, and the phone's own camera does not show it. */
    @Test fun aWindowDoesNotGlowOnTheWallAroundIt() {
        for (native in listOf(false, true)) {
            fun shown(glow: Float) = develop(MergedRaw(windowInAWall(glow), 1f), quiet(), DevelopParams(8f, 0.35f, 0f), native).let { p -> { x: Int, y: Int -> p.rgb(x, y)[1] * 255 } }
            val p = shown(1f)
            val clear = shown(0f)
            val all = "WINDOWGLOW native $native beside ${p(200, 140)} next ${p(180, 140)} away ${p(60, 140)} frame ${p(211, 140)} panel ${p(256, 280)}, perfect lens ${clear(200, 140)} ${clear(180, 140)} ${clear(60, 140)} ${clear(211, 140)} ${clear(256, 280)}"
            println(all)
            // without looking for the glow itself it was 44 brighter
            assertTrue(all, p(200, 140) < p(60, 140) + 20f && p(180, 140) < p(60, 140) + 8f)
            assertTrue("$all: no dark hole around the window", p(200, 140) > p(60, 140) - 35f && p(180, 140) > p(60, 140) - 35f)
            assertEquals("$all: without glow the wall is even", clear(60, 140), clear(200, 140), 12f)
            assertTrue("$all: the window is white", p(256, 140) > 245f)
        }
    }

    /**
     * A window whose glow is bluer [near] it than [far] from it, over black hair, a black frame, a [cup] and a [shirt]. At dusk the whole [room] is a
     * little blue, and a grey ring around the window would look yellow.
     */
    private fun windowGlow(near: Float, far: Float, room: Float, cup: FloatArray, shirt: FloatArray): BayerImage {
        fun beyond(at: Int, from: Int, until: Int) = maxOf(from - at, at - until + 1, 0).toFloat()
        return BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val c = Cfa.RGGB.channel(x, y)
            val out = hypot(beyond(x, 216, 296), beyond(y, 90, 190))
            val there = when {
                out == 0f -> 8f
                out < 10f || hypot(x - 256f, y - 250f) < 60f -> 0.006f
                x in 316 until 346 && y in 120 until 160 -> cup[c]
                x in 313 until 400 && y in 165 until 190 -> shirt[c]
                y > 270 -> 0.01f
                else -> 0.12f
            }
            (there * (if (out == 0f) 1f else 1f + room * (c - 1)) + 0.35f * exp(-out / 14f) * (1f + near * (c - 1)) + 0.1f * exp(-out / 45f) * (1f + far * (c - 1))) / 8f
        })
    }

    /**
     * Daylight spread by the lens is far bluer right beside a window than what reaches the rest of the room. Black hair below the window and
     * its black frame came out deep blue: the color taken out was that of the whole room, and only a part of the glow can be proven.
     * A blue cup and a blue shirt in the same glow are really blue and stay so.
     */
    @Test fun blackThingsBesideAWindowAreNotBlue() {
        val cup = floatArrayOf(0.02f, 0.06f, 0.2f)
        val shirt = floatArrayOf(0.03f, 0.06f, 0.14f)
        for (native in listOf(false, true)) for (near in listOf(0.3f, 0.5f)) for (room in listOf(0f, 0.12f)) {
            fun shown(near: Float, far: Float) = develop(MergedRaw(windowGlow(near, far, room, cup, shirt), 1f), quiet(), DevelopParams(8f, 0.35f, 0f), native)
            val p = shown(near, 0.15f)
            val grey = shown(0f, 0f)
            fun PackedImage.blue(x: Int, y: Int) = rgb(x, y).let { (it[2] - it[0]) * 255 }
            fun PackedImage.light(x: Int, y: Int) = rgb(x, y).let { 0.2126f * it[0] + 0.7152f * it[1] + 0.0722f * it[2] } * 255
            val places = mapOf("hair" to (256 to 202), "lower hair" to (256 to 215), "deep hair" to (256 to 240), "frame" to (211 to 140), "wall" to (190 to 140), "near wall" to (165 to 140), "far wall" to (60 to 140), "cup" to (330 to 140), "shirt" to (340 to 177), "panel" to (100 to 330))
            val all = "native $native near $near room $room: " + places.map { (n, at) -> "$n blue %.0f light %.0f (grey glow %.0f %.0f)".format(p.blue(at.first, at.second), p.light(at.first, at.second), grey.blue(at.first, at.second), grey.light(at.first, at.second)) }
            println("WINDOWBLUE $all")
            fun blue(name: String) = places.getValue(name).let { p.blue(it.first, it.second) }
            for (dark in listOf("hair", "lower hair", "deep hair", "frame")) assertTrue("$dark: $all", blue(dark) in -6f..14f + 200f * room)
            for (wall in listOf("wall", "near wall")) assertEquals("no ring: $all", blue("far wall"), blue(wall), 6f)
            assertTrue("the shirt: $all", blue("shirt") > 0.6f * places.getValue("shirt").let { grey.blue(it.first, it.second) })
            assertTrue("the cup: $all", blue("cup") > 0.8f * places.getValue("cup").let { grey.blue(it.first, it.second) })
        }
    }

    /** The wall that a cold lamp lights is blue by that light, not by the lens. Only a window's glow loses its color. */
    @Test fun aColdLampKeepsItsLightOnTheWall() {
        fun lamp(x: Int, y: Int) = minOf(hypot(x - 512f, y - 300f), hypot(x - 512f, y - 460f))
        val scene = BayerImage(1024, 768, FloatArray(1024 * 768) {
            val x = it % 1024
            val y = it / 1024
            val there = when {
                lamp(x, y) < 24f -> 6f
                x in 472 until 552 && y in 340 until 420 -> 0.002f
                y > 680 -> 0.002f
                else -> 0.03f + 0.35f * exp(-lamp(x, y) / 90f)
            }
            (there + 0.1f * exp(-lamp(x, y) / 110f)) / 6f * (if (lamp(x, y) < 24f) 1f else 1f + 0.4f * exp(-lamp(x, y) / 100f) * (Cfa.RGGB.channel(x, y) - 1))
        })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(scene, 30f), quiet(), DevelopParams(6f, 0.5f, 0f), native)
            val blue = listOf(570, 600, 640, 700).map { x -> p.rgb(x, 300).let { (it[2] - it[0]) * 255 } }
            // with the rule for windows it was 22, 9 and 4
            assertTrue("native $native: $blue", blue[0] > 30f && blue[1] > 19f && blue[2] > 9f)
        }
    }

    /** A lamp on a pale ceiling that is a bit lighter around it. Dark things are only far below, so nothing tells how much the lamp glows. */
    private fun lampOnACeiling(glow: Float, ceiling: Float, lighter: Float, radius: Float, lamp: Float = 8f, floor: Int = 300) = BayerImage(512, 384, FloatArray(512 * 384) {
        val away = hypot(it % 512 - 256f, it / 512 - 120f)
        val out = maxOf(0f, away - radius)
        val there = if (out == 0f) lamp else if (it / 512 > floor) 0.01f else ceiling + lighter / (1f + (away / 50f).pow(2))
        (there + glow * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 8f
    })

    @Test fun aLampOnACeilingGetsNoDarkRing() {
        for (native in listOf(false, true)) for (glow in listOf(0f, 0.15f, 0.3f, 1f)) for (ceiling in listOf(0.02f, 0.04f, 0.12f)) for (radius in listOf(8f, 20f)) for (lighter in listOf(0f, 0.05f)) {
            val p = develop(MergedRaw(lampOnACeiling(glow, ceiling, lighter, radius), 1f), quiet(), DevelopParams(8f, 0.35f, 0f), native)
            fun at(out: Int) = p.rgb((256 + radius + out).toInt(), 120)[1] * 255
            val darkest = (4..24 step 4).minOf { at(it) }
            assertTrue("native $native glow $glow ceiling $ceiling radius $radius lighter $lighter: $darkest beside the lamp, ${at(86)} further out", darkest > at(86) - 12f)
        }
    }

    @Test fun leavesAroundAGapStayAsLightAsTheOthers() {
        for (native in listOf(false, true)) for (glow in listOf(0f, 0.12f, 0.4f)) {
            val p = develop(MergedRaw(lampOnACeiling(glow, 0.08f, 0f, 20f, lamp = 3f), 1f), quiet(), DevelopParams(8f, 0.35f, 0f), native)
            assertTrue("native $native glow $glow: ${p.rgb(288, 120)[1] * 255} beside the gap, ${p.rgb(370, 120)[1] * 255} further out", p.rgb(288, 120)[1] > p.rgb(370, 120)[1] - 12f / 255)
        }
    }

    @Test fun theGlowOfAWindowIsTakenOutAlikeInBothLanguages() {
        for (glow in listOf(0f, 0.3f, 1f, 2f)) for (tone in listOf(0.35f, 0.5f)) {
            val (a, b) = listOf(false, true).map { develop(MergedRaw(windowInAWall(glow), 1f), quiet(), DevelopParams(8f, tone, 0f), it) }
            val apart = (0 until 384 step 3).maxOf { y -> (0 until 512 step 3).maxOf { x -> (0..2).maxOf { c -> abs(a.rgb(x, y)[c] - b.rgb(x, y)[c]) } } }
            assertTrue("glow $glow, tone $tone: $apart", apart < 1.5f / 255)
            val (c, d) = listOf(false, true).map { develop(MergedRaw(lampOnACeiling(glow, 0.04f, 0.02f, 14f), 1f), quiet(), DevelopParams(8f, tone, 0f), it) }
            val other = (0 until 384 step 3).maxOf { y -> (0 until 512 step 3).maxOf { x -> (0..2).maxOf { k -> abs(c.rgb(x, y)[k] - d.rgb(x, y)[k]) } } }
            assertTrue("a lamp, glow $glow, tone $tone: $other", other < 1.5f / 255)
        }
    }

    /**
     * The light of a lamp on a warm wall grows until the sensor is full. The warm color has to go over into white little by little, or a
     * white shape with a hard edge lies on the wall. A quarter below full the color still has to be there: warm light stays warm.
     */
    @Test fun warmLightTurnsWhiteWithoutAnEdge() {
        // a lamp in the middle of the left side, and the wall that gets darker away from it
        fun wall(light: FloatArray) = BayerImage(1024, 768, FloatArray(1024 * 768) {
            val away = hypot(it % 1024 - 0f, it / 1024 - 384f)
            minOf(1f, (if (away < 24f) 8f else maxOf(0.02f, 1.25f - 1.2f * away / 280f)) * light[Cfa.RGGB.channel(it % 1024, it / 1024)])
        })
        for (native in listOf(false, true)) {
            // how much more red than blue there is, every 4 pixels towards the lamp, which is 2 % more light
            fun apart(vararg light: Float) = develop(MergedRaw(wall(light), 5f), quiet(), DevelopParams(3f, 0.35f, 0f), native).let { p ->
                (60 downTo 8).map { k -> (0 until 16).map { p.rgb(k * 4 + it / 4, 382 + it % 4).let { c -> (c[0] - c[2]) * 255 } }.average() }
            }
            val apart = apart(1.15f, 1f, 0.75f)
            val step = apart.zipWithNext { a, b -> a - b }.max()
            println("WARMEDGE native $native: largest step $step, ${apart.map { it.toInt() }}")
            assertTrue("native $native: the color falls by $step at once", step < 4)
            // red is at 1.15 times the light, so it is three quarters full 140 pixels away
            assertTrue("native $native: only ${apart[25]} of ${apart.max()} left", apart[25] > apart.max() / 3)
            val sunset = apart(1.15f, 0.6f, 0.15f)
            assertTrue("native $native: ${sunset[25]} of ${sunset.max()} left of an evening sky", sunset[25] > sunset.max() * 0.9)
        }
    }

    /**
     * With darker frames the sensor's limit is many times brighter than white. The wall between a lamp and its beam then came out as bright
     * as can be and still cream, and the beam beyond it, where even those frames are full, was a white shape of its own.
     */
    @Test fun aBeamDoesNotEndInAWhiteShapeOfItsOwn() {
        val light = floatArrayOf(1.15f, 1f, 0.8f)
        fun lamp(x: Int, y: Int) = minOf(hypot(x - 512f, y - 300f), hypot(x - 512f, y - 460f))
        val scene = BayerImage(1024, 768, FloatArray(1024 * 768) {
            val x = it % 1024
            val y = it / 1024
            val there = when {
                lamp(x, y) < 24f || y in 190 until 230 && abs(x - 512) < (230 - y) / 3f -> 12f
                x in 472 until 552 && y in 340 until 420 || y > 680 -> 0.002f
                else -> 0.03f + 0.35f * exp(-lamp(x, y) / 90f) + if (y < 300) 2f * exp(-(abs(x - 512) / 25f).pow(2) - (maxOf(0, 230 - y) / 15f).pow(2)) else 0f
            }
            minOf(1f, (there + 0.1f * exp(-lamp(x, y) / 110f)) / 6f * light[Cfa.RGGB.channel(x, y)])
        })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(scene, 30f), quiet(), DevelopParams(6f, 0.5f, 0f), native)
            fun at(x: Int, y: Int) = (0 until 16).map { p.rgb(x + it / 4, y + it % 4).let { c -> (c[0] - c[2]) * 255 } }.average()
            val (gap, beam, wall) = listOf(at(510, 248), at(510, 200), at(300, 380))
            println("WARMEDGE beam native $native: beside the lamp $gap, in the beam $beam, on the wall $wall")
            assertTrue("native $native: $gap beside the lamp, $beam in the beam", gap - beam < 12)
            assertTrue("native $native: the wall lost its warm color, $wall", wall > 18)
        }
    }

    /** Outside a window things are shown brighter than white as well, but no lamp makes them so. A yellow wall in the sun stays yellow. */
    @Test fun aYellowWallOutsideAWindowStaysYellow() {
        val room = windowInAWall(1f)
        val yellow = floatArrayOf(1.05f, 1f, 0.75f)
        val scene = BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            if (x in 236 until 276 && y in 120 until 160) 0.4f * yellow[Cfa.RGGB.channel(x, y)] else room.data[it]
        })
        for (native in listOf(false, true)) {
            val c = develop(MergedRaw(scene, 1f), quiet(), DevelopParams(8f, 0.35f, 0f), native).rgb(256, 140)
            println("WARMEDGE window native $native: ${c.map { (it * 255).toInt() }}")
            assertTrue("native $native: ${c.toList()}", (c[0] - c[2]) * 255 > 18)
        }
    }

    /** Two strong white lamps in front of black leaves, all frames alike as in Night. The leaves around them stay dark and without color. */
    @Test fun leavesAroundWhiteLampsStayDark() {
        val random = java.util.Random(4)
        val leaves = FloatArray(128 * 96) { 0.004f + 0.02f * random.nextFloat().pow(3) }
        val scene = BayerImage(1024, 768, FloatArray(1024 * 768) {
            val x = it % 1024
            val y = it / 1024
            val out = maxOf(0f, minOf(hypot(x - 380f, y - 300f), hypot(x - 640f, y - 340f)) - 30f)
            minOf(1f, (if (out == 0f) 20f else leaves[y / 8 * 128 + x / 8]) + 0.3f * exp(-out / 14f) + 0.03f * exp(-out / 60f))
        })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(scene, 15f), quiet(), DevelopParams(8f, 0.3f, 0f), native)
            for (away in listOf(60, 100, 160)) {
                val c = (0 until 3).map { k -> (0 until 256).map { p.rgb(380 - 30 - away - it % 16, 292 + it / 16)[k] * 255 }.average() }
                println("WARMEDGE leaves native $native $away: $c")
                assertTrue("native $native, $away pixels away: $c", c.max() < 130 && c.max() - c.min() < 6)
            }
        }
    }

    /** Skin is pale and warm like a wall beside a lamp, but it is shown at a middle brightness. There is no white to go over into, only grey. */
    @Test fun brightSkinKeepsItsColor() {
        val face = com.xlab.core.face.Area(0.35f, 0.3f, 0.65f, 0.7f)
        for (native in listOf(false, true)) for (known in listOf(true, false)) for (skin in listOf(floatArrayOf(1f, 0.75f, 0.62f), floatArrayOf(1f, 0.68f, 0.5f), floatArrayOf(1f, 0.55f, 0.33f))) {
            fun shown(red: Float): Float {
                val scene = BayerImage(512, 384, FloatArray(512 * 384) {
                    val x = it % 512
                    val y = it / 512
                    if (x in 179 until 333 && y in 115 until 269) red * skin[Cfa.RGGB.channel(x, y)] else 0.12f
                })
                val c = develop(MergedRaw(scene, 5f), quiet(), DevelopParams(1f, 0.35f, 0f, face = if (known) face else null), native).rgb(256, 192)
                return (c[0] - c[2]) / c[0]
            }
            val plain = shown(0.45f)
            for (red in listOf(0.7f, 0.8f, 0.85f)) shown(red).let {
                println("SKINFADE native $native known $known ${skin.toList()} at $red: $it of $plain")
                assertTrue("native $native, face known $known, ${skin.toList()} at $red: $it of $plain left", it > 0.75f * plain)
            }
        }
    }

    /** A known face right beside a lamp, where the wall may turn white early: the face keeps its color, however much brighter the picture is made. */
    @Test fun aFaceBesideALampKeepsItsColor() {
        val skin = floatArrayOf(1f, 0.68f, 0.5f)
        for (native in listOf(false, true)) for (gain in listOf(2f, 4f, 16f)) {
            fun shown(red: Float): Float {
                val scene = BayerImage(512, 384, FloatArray(512 * 384) {
                    val x = it % 512
                    val y = it / 512
                    val lamp = hypot(x - 200f, y - 150f)
                    val out = maxOf(0f, lamp - 12f)
                    val there = if (out == 0f) 8f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
                    if (x in 226 until 286 && y in 115 until 185) red * skin[Cfa.RGGB.channel(x, y)] else (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 8f
                })
                val face = com.xlab.core.face.Area(226 / 512f, 115 / 384f, 286 / 512f, 185 / 384f)
                val c = develop(MergedRaw(scene, 10f), quiet(), DevelopParams(gain, 0.5f, 0f, face = face), native).rgb(240, 150)
                return (c[0] - c[2]) / c[0]
            }
            val plain = shown(0.45f)
            val bright = shown(0.8f)
            println("SKINFADE beside a lamp, native $native, gain $gain: $bright of $plain")
            assertTrue("native $native, gain $gain: $bright of $plain left", bright > 0.7f * plain)
        }
    }

    /**
     * Face detection can miss a profile at the edge of the picture. In HDR that face may be shown brighter than white, right beside a
     * lamp. Pale warm light there must not lose its color the way a cream wall does, or the skin turns grey.
     */
    @Test fun aMissedFaceBesideALampKeepsItsColor() {
        for (native in listOf(false, true)) for (skin in listOf(floatArrayOf(1f, 0.75f, 0.62f), floatArrayOf(1f, 0.68f, 0.5f))) for (gain in listOf(4f, 6f, 8f)) {
            fun shown(red: Float): Float {
                val scene = BayerImage(512, 384, FloatArray(512 * 384) {
                    val x = it % 512
                    val y = it / 512
                    val lamp = hypot(x - 70f, y - 150f)
                    val out = maxOf(0f, lamp - 12f)
                    val there = if (out == 0f) 8f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
                    // a profile cut off at the left edge, right beside the lamp
                    if (x in 0 until 48 && y in 115 until 185) red * skin[Cfa.RGGB.channel(x, y)] else (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 6f
                })
                val c = develop(MergedRaw(scene, 30f), quiet(), DevelopParams(gain, 0.5f, 0f), native).rgb(24, 150)
                return (c[0] - c[2]) / c[0]
            }
            val plain = shown(0.45f)
            val bright = shown(0.8f)
            println("SKINFADE missed face beside a lamp, native $native ${skin.toList()} gain $gain: $bright of $plain")
            assertTrue("native $native, ${skin.toList()}, gain $gain: $bright of $plain left", bright > 0.7f * plain)
        }
    }

    /**
     * Pale and very pale skin look almost as warm as a cream wall, if only red minus blue is used. Beside a lamp in HDR they must keep
     * at least as much color as on main, and the color must not drop to white in the middle of one face.
     */
    @Test fun paleMissedFacesKeepAtLeastAsMuchColorAsMain() {
        fun edge(skin: FloatArray, red: Float, gain: Float, native: Boolean) = develop(MergedRaw(BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val lamp = hypot(x - 70f, y - 150f)
            val out = maxOf(0f, lamp - 12f)
            val there = if (out == 0f) 8f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
            if (x in 0 until 48 && y in 115 until 185) red * skin[Cfa.RGGB.channel(x, y)] else (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 6f
        }), 30f), quiet(), DevelopParams(gain, 0.5f, 0f), native).rgb(24, 150).let { (it[0] - it[2]) * 255 }
        fun unknown(skin: FloatArray, red: Float, gain: Float, native: Boolean) = develop(MergedRaw(BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val lamp = hypot(x - 200f, y - 150f)
            val out = maxOf(0f, lamp - 12f)
            val there = if (out == 0f) 8f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
            if (x in 226 until 286 && y in 115 until 185) red * skin[Cfa.RGGB.channel(x, y)] else (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 8f
        }), 10f), quiet(), DevelopParams(gain, 0.5f, 0f), native).rgb(240, 150).let { (it[0] - it[2]) * 255 }
        val reds = listOf(0.48f, 0.50f, 0.55f, 0.60f, 0.65f, 0.70f, 0.72f)
        // red minus blue on main, 0 to 255, edge profile then unknown face
        val paleMain = mapOf(
            6f to listOf(23.18f to 23.43f, 23.18f to 23.18f, 22.43f to 22.43f, 20.69f to 20.69f, 17.95f to 17.95f, 14.71f to 14.46f, 13.46f to 13.21f),
            8f to listOf(22.93f to 22.93f, 22.93f to 22.93f, 22.18f to 22.68f, 20.19f to 20.19f, 17.70f to 17.70f, 14.46f to 14.46f, 13.21f to 13.21f),
            16f to listOf(22.43f to 22.68f, 22.43f to 22.68f, 21.69f to 22.68f, 19.94f to 19.94f, 17.45f to 17.45f, 14.46f to 14.46f, 12.96f to 12.96f),
        )
        val veryPaleMain = mapOf(
            6f to listOf(14.21f to 14.21f, 14.46f to 14.46f, 13.96f to 14.21f, 12.71f to 12.71f, 10.97f to 10.97f, 13.96f to 9.22f, 13.96f to 7.98f),
            8f to listOf(14.21f to 14.21f, 14.21f to 14.21f, 13.71f to 13.96f, 12.46f to 12.46f, 10.97f to 10.72f, 8.97f to 8.97f, 13.71f to 7.98f),
            16f to listOf(13.96f to 13.96f, 13.96f to 13.96f, 13.46f to 13.71f, 12.21f to 12.21f, 10.97f to 10.72f, 13.71f to 8.72f, 13.71f to 7.98f),
        )
        for (native in listOf(false, true)) for (gain in listOf(6f, 8f, 16f)) {
            for ((skin, floors) in listOf(floatArrayOf(1f, 0.80f, 0.70f) to paleMain, floatArrayOf(1f, 0.86f, 0.80f) to veryPaleMain)) {
                val edge = reds.map { edge(skin, it, gain, native) }
                val unknown = reds.map { unknown(skin, it, gain, native) }
                println("PALEFACE native $native ${skin.toList()} gain $gain edge $edge unknown $unknown")
                for ((i, red) in reds.withIndex()) {
                    val (edgeMain, unknownMain) = floors.getValue(gain)[i]
                    assertTrue("native $native ${skin.toList()} gain $gain red $red edge ${edge[i]} of $edgeMain", edge[i] + 1f >= edgeMain)
                    assertTrue("native $native ${skin.toList()} gain $gain red $red unknown ${unknown[i]} of $unknownMain", unknown[i] + 1f >= unknownMain)
                }
                val edgeStep = edge.zipWithNext { a, b -> kotlin.math.abs(a - b) }.max()
                val unknownStep = unknown.zipWithNext { a, b -> kotlin.math.abs(a - b) }.max()
                assertTrue("native $native ${skin.toList()} gain $gain edge step $edgeStep", edgeStep < 5f)
                assertTrue("native $native ${skin.toList()} gain $gain unknown step $unknownStep", unknownStep < 5f)
            }
        }
    }

    /**
     * Missed faces of every drawn skin tone, beside a lamp in HDR, must keep at least as much color as on main. The color must not
     * fall to white in the middle of one face and come back.
     */
    @Test fun missedFacesOfEveryToneKeepAtLeastAsMuchColorAsMain() {
        fun edge(skin: FloatArray, red: Float, gain: Float, native: Boolean) = develop(MergedRaw(BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val lamp = hypot(x - 70f, y - 150f)
            val out = maxOf(0f, lamp - 12f)
            val there = if (out == 0f) 8f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
            if (x in 0 until 48 && y in 115 until 185) red * skin[Cfa.RGGB.channel(x, y)] else (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 6f
        }), 30f), quiet(), DevelopParams(gain, 0.5f, 0f), native).rgb(24, 150).let { (it[0] - it[2]) * 255 }
        fun unknown(skin: FloatArray, red: Float, gain: Float, native: Boolean) = develop(MergedRaw(BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val lamp = hypot(x - 200f, y - 150f)
            val out = maxOf(0f, lamp - 12f)
            val there = if (out == 0f) 8f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
            if (x in 226 until 286 && y in 115 until 185) red * skin[Cfa.RGGB.channel(x, y)] else (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 8f
        }), 10f), quiet(), DevelopParams(gain, 0.5f, 0f), native).rgb(240, 150).let { (it[0] - it[2]) * 255 }
        val reds = listOf(0.40f, 0.45f, 0.50f, 0.55f, 0.60f, 0.65f, 0.70f, 0.75f, 0.80f, 0.85f)
        // red minus blue on main, 0 to 255, edge profile then unknown face
        val floors = listOf(
            Triple(floatArrayOf(1f, 0.86f, 0.80f), 6f, floatArrayOf(14.71f, 14.46f, 14.46f, 13.96f, 12.71f, 10.97f, 13.96f, 13.96f, 13.96f, 13.96f) to floatArrayOf(14.46f, 14.46f, 14.46f, 14.21f, 12.71f, 10.97f, 9.22f, 6.73f, 4.99f, 13.96f)),
            Triple(floatArrayOf(1f, 0.86f, 0.80f), 8f, floatArrayOf(14.21f, 14.21f, 14.21f, 13.71f, 12.46f, 10.97f, 8.97f, 13.71f, 13.71f, 13.71f) to floatArrayOf(14.46f, 14.21f, 14.21f, 13.96f, 12.46f, 10.72f, 8.97f, 6.73f, 4.99f, 13.71f)),
            Triple(floatArrayOf(1f, 0.86f, 0.80f), 16f, floatArrayOf(13.96f, 13.96f, 13.96f, 13.46f, 12.21f, 10.97f, 13.71f, 13.71f, 13.46f, 13.71f) to floatArrayOf(13.96f, 13.96f, 13.96f, 13.71f, 12.21f, 10.72f, 8.72f, 6.73f, 4.74f, 13.71f)),
            Triple(floatArrayOf(1f, 0.80f, 0.70f), 6f, floatArrayOf(24.43f, 23.43f, 23.18f, 22.43f, 20.69f, 17.95f, 14.71f, 22.68f, 22.68f, 22.68f) to floatArrayOf(24.18f, 23.18f, 23.18f, 22.43f, 20.69f, 17.95f, 14.46f, 10.97f, 7.73f, 4.74f)),
            Triple(floatArrayOf(1f, 0.80f, 0.70f), 8f, floatArrayOf(23.18f, 23.18f, 22.93f, 22.18f, 20.19f, 17.70f, 14.46f, 22.68f, 22.68f, 22.43f) to floatArrayOf(23.18f, 23.18f, 22.93f, 22.68f, 20.19f, 17.70f, 14.46f, 11.22f, 7.73f, 4.74f)),
            Triple(floatArrayOf(1f, 0.80f, 0.70f), 16f, floatArrayOf(22.68f, 22.68f, 22.43f, 21.69f, 19.94f, 17.45f, 14.46f, 22.18f, 22.18f, 22.18f) to floatArrayOf(22.68f, 22.68f, 22.68f, 22.68f, 19.94f, 17.45f, 14.46f, 10.97f, 7.48f, 4.74f)),
            Triple(floatArrayOf(1f, 0.75f, 0.62f), 6f, floatArrayOf(33.15f, 32.16f, 31.16f, 30.16f, 27.92f, 24.43f, 19.94f, 15.21f, 30.66f, 30.66f) to floatArrayOf(32.65f, 31.66f, 31.41f, 30.41f, 31.16f, 24.18f, 19.94f, 15.21f, 10.47f, 6.48f)),
            Triple(floatArrayOf(1f, 0.75f, 0.62f), 8f, floatArrayOf(31.91f, 31.16f, 31.16f, 29.91f, 27.42f, 23.93f, 19.69f, 14.96f, 10.72f, 30.41f) to floatArrayOf(31.16f, 31.16f, 31.16f, 30.91f, 30.66f, 23.93f, 19.69f, 14.96f, 10.47f, 6.23f)),
            Triple(floatArrayOf(1f, 0.75f, 0.62f), 16f, floatArrayOf(30.66f, 30.66f, 30.41f, 29.66f, 27.17f, 23.68f, 19.19f, 14.96f, 30.16f, 29.91f) to floatArrayOf(30.66f, 30.66f, 30.41f, 30.41f, 30.41f, 23.68f, 19.19f, 14.71f, 10.47f, 6.23f)),
            Triple(floatArrayOf(1f, 0.84f, 0.58f), 6f, floatArrayOf(37.64f, 36.14f, 35.89f, 34.65f, 31.66f, 27.42f, 22.18f, 16.70f, 35.15f, 35.15f) to floatArrayOf(37.64f, 35.89f, 35.89f, 34.65f, 35.65f, 27.17f, 21.94f, 16.45f, 11.47f, 6.73f)),
            Triple(floatArrayOf(1f, 0.84f, 0.58f), 8f, floatArrayOf(35.89f, 35.65f, 35.40f, 34.15f, 31.16f, 26.92f, 21.94f, 16.45f, 34.90f, 34.65f) to floatArrayOf(35.89f, 35.65f, 35.40f, 35.15f, 35.15f, 26.92f, 21.69f, 16.45f, 11.22f, 6.73f)),
            Triple(floatArrayOf(1f, 0.84f, 0.58f), 16f, floatArrayOf(35.15f, 35.15f, 34.90f, 33.90f, 30.66f, 26.67f, 21.69f, 34.40f, 34.65f, 34.40f) to floatArrayOf(35.15f, 35.15f, 34.90f, 34.90f, 34.65f, 26.67f, 21.69f, 16.20f, 11.22f, 6.73f)),
            Triple(floatArrayOf(1f, 0.82f, 0.55f), 6f, floatArrayOf(41.88f, 40.38f, 39.38f, 39.38f, 34.90f, 30.16f, 24.43f, 18.45f, 38.64f, 38.64f) to floatArrayOf(41.38f, 39.63f, 39.38f, 39.38f, 39.13f, 29.91f, 24.18f, 18.20f, 12.71f, 7.73f)),
            Triple(floatArrayOf(1f, 0.82f, 0.55f), 8f, floatArrayOf(39.38f, 39.13f, 38.89f, 38.89f, 34.40f, 29.66f, 23.93f, 18.20f, 38.39f, 38.14f) to floatArrayOf(39.38f, 39.13f, 39.13f, 38.89f, 38.64f, 29.66f, 23.93f, 18.20f, 12.46f, 7.48f)),
            Triple(floatArrayOf(1f, 0.82f, 0.55f), 16f, floatArrayOf(38.64f, 38.39f, 38.39f, 38.39f, 33.90f, 29.41f, 23.68f, 17.95f, 37.89f, 37.89f) to floatArrayOf(38.64f, 38.64f, 38.39f, 38.39f, 38.14f, 29.41f, 23.93f, 17.95f, 12.46f, 7.23f)),
            Triple(floatArrayOf(1f, 0.78f, 0.50f), 6f, floatArrayOf(48.61f, 46.86f, 45.62f, 45.62f, 45.62f, 37.14f, 28.42f, 21.19f, 44.87f, 44.87f) to floatArrayOf(48.36f, 46.61f, 45.87f, 45.62f, 45.37f, 37.14f, 28.17f, 21.44f, 14.71f, 8.97f)),
            Triple(floatArrayOf(1f, 0.78f, 0.50f), 8f, floatArrayOf(46.61f, 45.37f, 45.37f, 45.12f, 44.87f, 36.64f, 27.92f, 21.19f, 14.46f, 44.62f) to floatArrayOf(45.62f, 45.37f, 45.37f, 45.37f, 44.87f, 36.64f, 27.92f, 21.19f, 14.46f, 8.72f)),
            Triple(floatArrayOf(1f, 0.78f, 0.50f), 16f, floatArrayOf(44.87f, 44.62f, 44.62f, 44.37f, 44.37f, 36.39f, 27.42f, 20.94f, 44.12f, 43.87f) to floatArrayOf(44.87f, 44.62f, 44.62f, 44.37f, 44.37f, 36.39f, 27.42f, 20.94f, 14.21f, 8.72f)),
            Triple(floatArrayOf(1f, 0.80f, 0.60f), 6f, floatArrayOf(35.65f, 34.40f, 33.65f, 32.40f, 29.66f, 25.67f, 20.94f, 15.95f, 32.90f, 32.90f) to floatArrayOf(35.15f, 33.65f, 33.65f, 32.40f, 33.40f, 25.67f, 20.94f, 15.95f, 10.97f, 6.73f)),
            Triple(floatArrayOf(1f, 0.80f, 0.60f), 8f, floatArrayOf(33.40f, 33.40f, 33.15f, 32.16f, 29.41f, 25.43f, 20.69f, 15.70f, 32.65f, 32.40f) to floatArrayOf(33.40f, 33.40f, 33.40f, 33.15f, 32.90f, 25.43f, 20.69f, 15.70f, 10.97f, 6.73f)),
            Triple(floatArrayOf(1f, 0.80f, 0.60f), 16f, floatArrayOf(32.90f, 32.90f, 32.65f, 31.66f, 28.91f, 25.18f, 20.44f, 15.45f, 32.40f, 32.16f) to floatArrayOf(32.90f, 32.90f, 32.65f, 32.65f, 32.40f, 25.18f, 20.44f, 15.45f, 10.72f, 6.48f)),
            Triple(floatArrayOf(1f, 0.68f, 0.50f), 6f, floatArrayOf(49.35f, 48.11f, 46.61f, 45.62f, 45.37f, 37.64f, 28.91f, 22.18f, 15.45f, 9.22f) to floatArrayOf(48.11f, 47.61f, 45.87f, 45.62f, 45.37f, 45.37f, 28.91f, 22.18f, 15.45f, 9.22f)),
            Triple(floatArrayOf(1f, 0.68f, 0.50f), 8f, floatArrayOf(46.61f, 45.62f, 45.12f, 45.12f, 45.12f, 37.14f, 28.91f, 21.94f, 15.21f, 9.22f) to floatArrayOf(46.11f, 45.37f, 45.37f, 45.12f, 45.12f, 44.87f, 28.67f, 21.94f, 15.21f, 9.22f)),
            Triple(floatArrayOf(1f, 0.68f, 0.50f), 16f, floatArrayOf(44.62f, 44.62f, 44.62f, 44.37f, 44.37f, 36.64f, 28.42f, 21.44f, 14.96f, 9.22f) to floatArrayOf(44.62f, 44.62f, 44.62f, 44.37f, 44.12f, 44.12f, 28.17f, 21.44f, 14.96f, 9.22f)),
            Triple(floatArrayOf(1f, 0.55f, 0.33f), 6f, floatArrayOf(79.27f, 78.27f, 76.03f, 74.53f, 71.79f, 71.79f, 71.54f, 71.54f, 66.80f, 46.86f) to floatArrayOf(78.52f, 76.77f, 75.28f, 72.54f, 71.79f, 71.79f, 71.54f, 71.54f, 71.29f, 46.86f)),
            Triple(floatArrayOf(1f, 0.55f, 0.33f), 8f, floatArrayOf(77.02f, 74.78f, 72.79f, 71.29f, 71.29f, 71.04f, 70.79f, 70.79f, 66.30f, 46.61f) to floatArrayOf(75.53f, 74.78f, 71.54f, 71.29f, 71.29f, 71.04f, 70.79f, 70.79f, 70.54f, 46.61f)),
            Triple(floatArrayOf(1f, 0.55f, 0.33f), 16f, floatArrayOf(71.79f, 70.29f, 70.29f, 70.04f, 69.79f, 69.79f, 70.04f, 69.79f, 65.31f, 45.87f) to floatArrayOf(70.29f, 70.29f, 70.29f, 70.04f, 70.04f, 70.04f, 69.79f, 69.55f, 69.79f, 45.87f)),
            Triple(floatArrayOf(1f, 0.45f, 0.28f), 6f, floatArrayOf(92.98f, 89.49f, 88.49f, 86.25f, 84.75f, 82.76f, 81.26f, 81.26f, 81.01f, 69.55f) to floatArrayOf(93.48f, 88.24f, 86.74f, 85.50f, 84.75f, 81.76f, 81.51f, 81.26f, 81.01f, 80.76f)),
            Triple(floatArrayOf(1f, 0.45f, 0.28f), 8f, floatArrayOf(89.49f, 86.50f, 84.50f, 82.26f, 80.76f, 80.76f, 80.51f, 80.51f, 80.51f, 69.05f) to floatArrayOf(86.99f, 85.50f, 84.50f, 81.01f, 80.76f, 80.76f, 80.51f, 80.51f, 80.26f, 80.01f)),
            Triple(floatArrayOf(1f, 0.45f, 0.28f), 16f, floatArrayOf(81.01f, 81.01f, 79.52f, 79.27f, 79.52f, 79.02f, 79.02f, 79.27f, 79.02f, 68.05f) to floatArrayOf(80.26f, 79.52f, 79.52f, 79.27f, 79.52f, 79.27f, 79.27f, 79.27f, 79.02f, 79.02f)),
        )
        for (native in listOf(false, true)) for ((skin, gain, main) in floors) {
            val edge = reds.map { edge(skin, it, gain, native) }
            val unknown = reds.map { unknown(skin, it, gain, native) }
            println("TONE native $native ${skin.toList()} gain $gain edge $edge unknown $unknown")
            for (i in reds.indices) {
                assertTrue("native $native ${skin.toList()} gain $gain red ${reds[i]} edge ${edge[i]} of ${main.first[i]}", edge[i] + 1f >= main.first[i])
                assertTrue("native $native ${skin.toList()} gain $gain red ${reds[i]} unknown ${unknown[i]} of ${main.second[i]}", unknown[i] + 1f >= main.second[i])
            }
            fun cliff(now: List<Float>, was: FloatArray) = now.indices.any { i ->
                now[i] < 2f && was[i] > 8f
            }
            assertTrue("native $native ${skin.toList()} gain $gain edge fell to white", !cliff(edge, main.first))
            assertTrue("native $native ${skin.toList()} gain $gain unknown fell to white", !cliff(unknown, main.second))
        }
    }

    /**
     * A wall lit by nothing but the lamp on it, whose black box is small and full of the lens' glow. Nothing else in the picture tells how
     * strong that glow is, and the lit wall looks just like it. So the box has to stay dark grey, as other cameras show it, not a black hole.
     */
    @Test fun theBoxOfALampIsNoBlackHole() {
        // light comes out above and below the box
        fun lamp(x: Int, y: Int) = minOf(hypot(x - 512f, y - 300f), hypot(x - 512f, y - 460f))
        val scene = BayerImage(1024, 768, FloatArray(1024 * 768) {
            val x = it % 1024
            val y = it / 1024
            val there = when {
                lamp(x, y) < 24f -> 6f
                x in 472 until 552 && y in 340 until 420 -> 0.002f
                y > 680 -> 0.002f
                else -> 0.03f + 0.35f * exp(-lamp(x, y) / 90f)
            }
            (there + 0.1f * exp(-lamp(x, y) / 110f)) / 6f
        })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(scene, 30f), quiet(), DevelopParams(6f, 0.5f, 0f), native)
            val (box, wall, wood) = listOf(p.rgb(512, 380), p.rgb(300, 380), p.rgb(100, 730)).map { it[1] * 255 }
            println("LAMPHOLE native $native: box $box, wall $wall, wood $wood")
            assertTrue("native $native: the box is at $box", box in 40f..90f)
            assertTrue("native $native: the black wood is at $wood", wood < 25f)
        }
    }

    /**
     * Black hair in a dark room beside a small lamp. Only what is right at the lamp may keep some of its glow, hair a bit away has to stay
     * black. Right at the lamp hair looks just like a black thing there, but a known face tells that it is hair.
     */
    @Test fun blackHairNearALampStaysBlack() {
        for (native in listOf(false, true)) for (radius in listOf(6, 12)) for ((away, known) in listOf(60 to false, 40 to true)) {
            val from = 200 + radius + away
            val scene = BayerImage(512, 384, FloatArray(512 * 384) {
                val x = it % 512
                val y = it / 512
                val lamp = hypot(x - 200f, y - 150f)
                val out = maxOf(0f, lamp - radius)
                val there = if (out == 0f) 8f else if (x in from until from + 90 && y in 110 until 190) 0.006f else 0.02f + 0.12f / (1f + (lamp / 50f).pow(2))
                (there + 0.3f * (0.35f * exp(-out / 14f) + 0.1f * exp(-out / 45f))) / 8f
            })
            val face = if (known) com.xlab.core.face.Area((from + 15) / 512f, 0.37f, (from + 75) / 512f, 0.5f) else null
            val hair = develop(MergedRaw(scene, 10f), quiet(), DevelopParams(16f, 0.5f, 0f, face = face), native).rgb(from + 4, 114)[1] * 255
            println("LAMPHAIR native $native, lamp $radius, $away pixels away, face known $known: $hair")
            assertTrue("native $native, lamp $radius, $away pixels away, face known $known: the hair is at $hair", hair < if (known) 50f else 35f)
        }
    }

    /**
     * A dim wall with a small lamp on it, a dark box below the lamp and a black corner far away, with the sensor's noise. All of it is
     * warm and the haze is grey. The black corner is nothing but noise, and the color of the haze must not come from there.
     */
    @Test fun noiseInTheDarkDoesNotColorTheHaze() {
        val (s, o) = 5.075e-5f to 5.206e-7f
        val gain = 5.6f
        val frames = 3f
        val warm = floatArrayOf(1.2f, 1f, 0.8f)
        for (seed in 1L..3L) {
            val rnd = java.util.Random(seed)
            val scene = BayerImage(1024, 768, FloatArray(1024 * 768) {
                val x = it % 1024
                val y = it / 1024
                val lamp = hypot(x - 512f, y - 300f)
                val there = when {
                    lamp < 30f -> 4.3f
                    x in 472 until 552 && y in 340 until 420 -> 0.01f
                    x > 924 && y > 708 -> 0.0001f
                    else -> 0.02f + 0.1f * exp(-lamp / 60f)
                }
                val v = (there * warm[Cfa.RGGB.channel(x, y)] + 0.05f * exp(-lamp / 60f)) / gain
                v + rnd.nextGaussian().toFloat() * sqrt((s * v + o) / frames)
            })
            for (native in listOf(false, true)) {
                val p = develop(MergedRaw(scene, frames), meta().copy(noiseS = s, noiseO = o), DevelopParams(gain, 0.5f, 0.6f), native)
                val c = FloatArray(3)
                for (y in 360 until 400) for (x in 492 until 532) p.rgb(x, y).forEachIndexed { i, v -> c[i] += v * 255 / 1600 }
                println("LAMPBOX seed $seed native $native: ${c.toList()}")
                assertTrue("seed $seed native $native: all of the haze is left, ${c.toList()}", c[1] < 90f)
                assertTrue("seed $seed native $native: the box is not warm, ${c.toList()}", c[0] > c[1] - 1.5f && c[2] < c[1] + 1.5f)
            }
        }
    }

    /** Daylight from a window is bluer than the lamps the picture is made for. Taken out as grey, its haze would leave black hair blue. */
    @Test fun hazeIsTakenOutInItsOwnColor() {
        for (native in listOf(false, true)) for (tint in listOf(-0.2f, 0f, 0.2f)) {
            fun shown(tint: Float) = develop(MergedRaw(lampBehind(1f, tint = tint), 1f), quiet(), DevelopParams(4f, 0.35f, 0f), native)
            val plain = shown(0f)
            val p = shown(tint)
            for ((name, x, y) in listOf(Triple("hair", 256, 145), Triple("shirt", 256, 330))) {
                // each on its own: too much of one must not make up for too little of the other
                fun PackedImage.apart() = rgb(x, y).let { listOf(it[0] - it[1], it[2] - it[1]) }.map { it * 255 }
                println("HAZECOLOR native $native tint $tint: $name ${p.apart()}, in grey haze ${plain.apart()}")
                p.apart().zip(plain.apart()).forEach { (now, grey) -> assertEquals("native $native tint $tint: $name ${p.apart()}", grey, now, 2.5f) }
            }
        }
    }

    /**
     * A cold lamp in a warm room spreads blue light. Weak glow was already taken out in its own color. Strong glow left the search
     * unable to trust the darker strengths, so hair and shirt stayed bright and blue. Warm glow has the same fault the other way.
     */
    @Test fun theGlowOfALampIsTakenOutInItsOwnColor() {
        val wrong = mutableListOf<String>()
        for (native in listOf(false, true)) for (haze in listOf(1f, 2f, 3f)) for (tint in listOf(-0.5f, -0.2f, 0.2f, 0.5f)) {
            fun shown(tint: Float) = develop(MergedRaw(lampBehind(haze, tint = tint), 1f), quiet(), DevelopParams(4f, 0.35f, 0f), native)
            val plain = shown(0f)
            val p = shown(tint)
            for ((name, x, y) in listOf(Triple("hair", 256, 145), Triple("shirt", 256, 330))) {
                fun PackedImage.apart() = rgb(x, y).let { listOf(it[0] - it[1], it[2] - it[1]) }.map { it * 255 }
                val now = p.apart()
                val grey = plain.apart()
                val light = p.rgb(x, y)[1] * 255
                val greyLight = plain.rgb(x, y)[1] * 255
                println("LAMPGLOW native $native haze $haze tint $tint $name $now light $light, grey $grey light $greyLight")
                val colorLimit = when {
                    haze < 1.5f -> 7f
                    haze < 2.5f -> 9f
                    else -> 20f
                }
                now.zip(grey).forEach { (got, want) ->
                    if (abs(got - want) > colorLimit) wrong += "native $native haze $haze tint $tint $name color $now grey $grey"
                }
                if (abs(light - greyLight) > 6f) wrong += "native $native haze $haze tint $tint $name light $light grey $greyLight"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** Both languages give a face the same light, also where haze lies over it and says that less of it is real. */
    @Test fun aFaceInHazeIsLitAlikeInBothLanguages() {
        val face = com.xlab.core.face.Area(0.42f, 0.5f, 0.58f, 0.64f)
        for (haze in listOf(0f, 1f, 3f)) for (gain in listOf(0.3f, 0.6f, 4f)) {
            val (a, b) = listOf(false, true).map { develop(MergedRaw(lampBehind(haze, 0.02f), 1f), quiet(), DevelopParams(gain, 0.35f, 0f, auto = 0f, face = face), it) }
            val apart = (0 until 384 step 3).maxOf { y -> (0 until 512 step 3).maxOf { x -> abs(a.rgb(x, y)[1] - b.rgb(x, y)[1]) } }
            println("face in haze $haze, gain $gain: $apart, face ${a.rgb(256, 215)[1]}")
            assertTrue("haze $haze, gain $gain: $apart", apart < 0.006f)
        }
    }

    @Test fun hairStaysBlackBesideTheWallWhenTheFaceIsLit() {
        val face = com.xlab.core.face.Area(0.42f, 0.5f, 0.58f, 0.64f)
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(lampBehind(1f, 0.08f), 1f), quiet(), DevelopParams(4f, 0.35f, 0f, face = face), native)
            fun at(x: Int, y: Int) = p.rgb(x, y)[1]
            val all = "native $native rim ${at(206, 150)} ${at(305, 150)} middle ${at(256, 150)} wall ${at(190, 150)} ${at(150, 150)}"
            val before = develop(MergedRaw(lampBehind(1f, 0.08f), 1f), quiet(), DevelopParams(4f, 0.35f, 0f), native)
            // lighting the face must not bring the haze back
            assertTrue("$all: rim ${before.rgb(206, 150)[1]} and face ${before.rgb(256, 215)[1]} before, face ${at(256, 215)}", at(206, 150) - before.rgb(206, 150)[1] < at(256, 215) - before.rgb(256, 215)[1])
            assertTrue("$all: the rim must be black", maxOf(at(206, 150), at(305, 150)) < 0.25f)
            assertEquals("$all: halo", at(150, 150), at(190, 150), 0.03f)
        }
    }

    @Test fun lightingAFaceBringsUpSkinAndNothingElse() {
        // skin in shade, hair and a grey shirt that are just as light, an arm further away and a bright wall
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.55f)
        fun isSkin(x: Int, y: Int) = x in 200 until 312 && y in 130 until 260 || x in 60 until 150 && y in 300 until 370
        fun there(x: Int, y: Int) = when {
            isSkin(x, y) -> 0.05f
            x in 200 until 312 && y in 70 until 130 -> 0.045f
            x in 40 until 472 && y >= 260 -> 0.045f
            x < 20 && y > 340 -> 0.0005f
            else -> 0.5f
        }
        // red, green and blue of skin compared with grey
        val tint = floatArrayOf(1.45f, 0.87f, 0.87f, 0.81f)
        val scene = BayerImage(512, 384, FloatArray(512 * 384) { val x = it % 512; val y = it / 512; there(x, y) * if (isSkin(x, y)) tint[Cfa.RGGB.plane(x, y)] else 1f })
        for (native in listOf(false, true)) {
            val (before, after) = listOf(null, area).map { develop(MergedRaw(scene, 1f), quiet(), DevelopParams(1f, 0.35f, 0f, face = it), native) }
            fun change(x: Int, y: Int) = after.rgb(x, y)[1] - before.rgb(x, y)[1]
            val all = "native $native face ${before.rgb(256, 190)[1]} ${change(256, 190)} arm ${change(105, 335)} hair ${change(256, 85)} beside the wall ${change(206, 80)} shirt ${change(400, 330)} wall ${change(100, 100)}"
            assertTrue("$all: the face must come up", change(256, 190) > 0.08f)
            assertTrue("$all: the arm must come up with it", change(105, 335) > 0.6f * change(256, 190))
            for ((x, y) in listOf(256 to 85, 206 to 80, 400 to 330, 100 to 100)) assertEquals("$all: $x $y must stay", 0f, change(x, y), 0.02f)
        }
    }

    @Test fun howDimARoomIsComesFromWhatTheCameraMeasured() {
        assertTrue("a room by day", dimFor(20_000_000, 457) < -1f)
        assertTrue("a room with its lamps on", dimFor(33_333_333, 2468) in -0.5f..0f)
        assertTrue("fewer lamps", dimFor(33_333_333, 11_500) in 0.4f..0.6f)
        assertEquals("one lamp", 1f, dimFor(69_998_000, 16187), 0f)
    }

    /** Someone in a room with one lamp: a pale wall, its darker corner, a face, a black shirt and a dark rug. [face] is how much light falls on the face. */
    private fun oneLamp(face: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        val skin = x in 200 until 312 && y in 130 until 260
        val tint = floatArrayOf(1.45f, 0.87f, 0.87f, 0.6f)
        when {
            skin -> face * tint[Cfa.RGGB.plane(x, y)]
            x in 100 until 412 && y >= 260 -> 0.02f
            y > 330 -> 0.008f
            x < 100 -> 0.3f
            else -> 0.5f
        }
    })

    @Test fun aDimRoomStaysDimAndItsBlacksBlack() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        for (native in listOf(false, true)) {
            fun shown(dim: Float) = develop(MergedRaw(oneLamp(0.16f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, auto = 0.5f, face = area, dim = dim), native).let { p -> { x: Int, y: Int -> p.rgb(x, y)[1] * 255 } }
            val (lit, dim) = shown(0f) to shown(1f)
            val all = "native $native, lit and dim: wall ${lit(450, 60)} ${dim(450, 60)}, face ${lit(256, 190)} ${dim(256, 190)}, shirt ${lit(256, 320)} ${dim(256, 320)}"
            println("LAMP $all")
            assertTrue("$all: the wall must keep its color", dim(450, 60) in 160f..200f)
            assertTrue("$all: the shirt must be black", dim(256, 320) < 30f)
            assertTrue("$all: the face must stay well lit", dim(256, 190) in 105f..150f)
        }
    }

    /**
     * A white wall with two small lamps on it, above dark wood and a bed, in a room with its lamps on. The wood pulls the middle of the
     * picture down, and the wall must not glare for it: 150 here is about 170 in the photo, and 170 is almost 200. By day nothing changes, and whoever stands in front of it stays as light.
     */
    @Test fun aLargeWallInALitRoomDoesNotGlare() {
        fun scene(wall: Float) = BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val lamp = minOf(hypot(x - 60f, y - 90f), hypot(x - 450f, y - 90f))
            when {
                x in 230 until 290 && y in 260 until 330 -> 0.1f
                y > 270 -> if ((x / 40 + y / 30) % 3 == 0) 0.05f else 0.12f
                y > 165 -> 0.01f
                else -> wall + 3.2f * exp(-lamp / 8f)
            } / 4f
        })
        val area = com.xlab.core.face.Area(230 / 512f, 260 / 384f, 290 / 512f, 330 / 384f)
        for (native in listOf(false, true)) {
            fun shown(dim: Float, face: com.xlab.core.face.Area? = null, wall: Float = 0.27f) = develop(MergedRaw(scene(wall), 5f), quiet(), DevelopParams(4f, 0.35f, 0f, auto = 0.83f, dim = dim, face = face), native).let { p -> listOf(p.rgb(250, 60)[1] * 255, p.rgb(260, 290)[1] * 255) }
            val (lit, day, someone) = listOf(shown(-0.9f), shown(-1.5f), shown(-0.9f, area))
            // a wall that is white already loses 0.4 stops at most: with 0.6 it was 179
            val lighter = shown(-0.9f, null, 0.45f)[0]
            assertTrue("native $native: the lighter wall is at $lighter", lighter in 183f..191f)
            println("LAMPWALL native $native: wall and bed lit $lit, by day $day, with someone $someone")
            assertTrue("native $native: the lit wall is at ${lit[0]}", lit[0] in 143f..161f)
            assertTrue("native $native: by day the wall is at ${day[0]}", day[0] > 163f)
            assertEquals("native $native: the wall with someone", lit[0], someone[0], 2f)
        }
    }

    /** A pale room with a window or two small lamps, and maybe someone in a dark coat with [skin] times the light on it. */
    private fun roomWithSomeone(window: Boolean, wall: Float, skin: Float?) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        val k = Cfa.RGGB.channel(x, y)
        val lamp = minOf(hypot(x - 60f, y - 90f), hypot(x - 450f, y - 90f))
        when {
            skin != null && hypot((x - 256f) / 30f, (y - 200f) / 42f) < 1f -> skin * floatArrayOf(1.5f, 1f, 0.75f)[k]
            y > 235 && abs(x - 256) < 70 -> 0.02f
            window && x in 370 until 480 && y in 60 until 200 -> 4f
            y > 270 -> if ((x / 40 + y / 30) % 3 == 0) 0.05f else 0.1f
            y > 215 -> 0.01f
            else -> (wall + if (window) 0f else 3.2f * exp(-lamp / 8f)) * floatArrayOf(1.03f, 1f, 0.92f)[k]
        } / 4f
    })

    /**
     * A room that measures bright only for its window or its lamps gets darker. With a known face in it that was left out, and white walls came
     * out up to 30 levels lighter. Now the wall is the same whether the face is known or not, and the face as light as it was.
     */
    @Test fun aKnownFaceDoesNotMakeTheWallLighter() {
        val area = com.xlab.core.face.Area(226 / 512f, 158 / 384f, 286 / 512f, 242 / 384f)
        for (native in listOf(false, true)) for (window in listOf(true, false)) for (dim in listOf(-1.5f, -0.9f, -0.6f, -0.3f, 0.4f)) for (wall in listOf(0.12f, 0.27f)) for (skin in listOf(0.03f, 0.1f)) {
            val scene = roomWithSomeone(window, wall, skin)
            fun shown(face: com.xlab.core.face.Area?) = develop(MergedRaw(scene, 5f), quiet(), DevelopParams(4f, 0.35f, 0f, auto = 0.9f, dim = dim, face = face), native).let { p -> listOf(p.rgb(130, 130)[1] * 255, p.rgb(256, 200)[1] * 255) }
            val (unknown, known) = shown(null) to shown(area)
            val all = "native $native window $window dim $dim wall $wall skin $skin: unknown $unknown, known $known"
            assertEquals("the wall, $all", unknown[0], known[0], 3f)
            // 104 to 113 and 122 to 129 before, only a dark face before a light wall in a dim room was at 94
            assertTrue("the face, $all", known[1] in if (skin < 0.05f) (if (dim > 0f && wall > 0.2f) 91f..105f else 101f..116f) else 117f..133f)
        }
    }

    /** A head [size] pixels wide with [hair] pixels of black hair around it, before a [wall] that is white or [warm], with a window that fills 6 % of the picture. In [cold] light the left half of the face is as grey as the wall. */
    private fun headBeforeAWall(wall: Float, warm: Float, size: Int, hair: Int, cold: Boolean = false) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        val k = Cfa.RGGB.channel(x, y)
        val r = size / 2f
        when {
            hypot((x - 280f) / r, (y - 190f) / (1.35f * r)) < 1f -> if (cold && x < 280) 0.12f else 0.12f * floatArrayOf(1.5f, 1f, 0.7f)[k]
            hypot((x - 280f) / (r + hair), (y - 190f + hair) / (1.35f * r + hair)) < 1f -> 0.006f
            y > 190 + 1.6f * r && abs(x - 280) < 2.4f * r -> 0.012f
            x in 20 until 120 && y in 40 until 158 -> 4f
            y > 340 -> if ((x / 40 + y / 30) % 3 == 0) 0.05f else 0.1f
            else -> wall * floatArrayOf(1f + warm, 1f, 1f - warm)[k]
        } / 4f
    })

    /**
     * The room before a window gets darker and whoever is in it does not. The light for their skin used to spill onto the wall behind the head as a
     * ring up to 23 levels lighter, and the skin itself came out up to 13 levels lighter than it was.
     */
    @Test fun aHeadHasNoLightRingAndKeepsItsLight() {
        // face and hair in pixels, wall, dim, and how light the skin was before the room got darker
        val scenes = listOf(listOf(60f, 8f, 0.12f, -0.3f, 138f), listOf(60f, 8f, 0.05f, -0.6f, 134f), listOf(60f, 8f, 0.05f, 0f, 134f),
            listOf(100f, 4f, 0.12f, -0.3f, 137f), listOf(100f, 4f, 0.05f, -0.6f, 135f), listOf(100f, 4f, 0.05f, 0f, 130f))
        for (native in listOf(false, true)) for ((size, hair, wall, dim, was) in scenes) for (warm in listOf(0f, 0.17f)) {
            val r = size.toInt() / 2
            val area = com.xlab.core.face.Area((280 - r) / 512f, (190 - 1.35f * r) / 384f, (280 + r) / 512f, (190 + 1.35f * r) / 384f)
            val p = develop(MergedRaw(headBeforeAWall(wall, warm, size.toInt(), hair.toInt()), 5f), quiet(), DevelopParams(4f, 0.35f, 0f, auto = 0.9f, dim = dim, face = area), native)
            val beside = listOf(6, 14, 22, 30, 38, 150).map { p.rgb(280 + r + hair.toInt() + it, 180)[1] * 255 }
            val skin = listOf(280, 280 + r * 3 / 4).map { p.rgb(it, 190)[1] * 255 }
            val all = "native $native, face $size, wall $wall, warm $warm, dim $dim: wall $beside, skin $skin"
            assertTrue(all, beside.max() - beside.last() < 7f)
            for (v in skin) assertEquals(all, was, v, 4f)
        }
    }

    /** Cold light from a window takes the color of skin away on one side. It still belongs to the face. */
    @Test fun theColdSideOfAFaceStaysAsLight() {
        val area = com.xlab.core.face.Area(230 / 512f, 122 / 384f, 330 / 512f, 258 / 384f)
        for (native in listOf(false, true)) for (dim in listOf(-0.6f, 0f)) {
            val p = develop(MergedRaw(headBeforeAWall(0.05f, 0f, 100, 4, cold = true), 5f), quiet(), DevelopParams(4f, 0.35f, 0f, auto = 0.9f, dim = dim, face = area), native)
            val (cold, warm) = listOf(258, 302).map { p.rgb(it, 190)[1] * 255 }
            assertTrue("native $native, dim $dim: cold side $cold, warm side $warm", cold > 126f && warm > 126f)
        }
    }

    /** The light of a window lies over the forehead, so it looks blue. It still belongs to the face. */
    @Test fun aForeheadInTheHazeOfAWindowStaysAsLight() {
        val area = com.xlab.core.face.Area(206 / 512f, 170 / 384f, 306 / 512f, 306 / 384f)
        val scene = BayerImage(512, 384, FloatArray(512 * 384) {
            val x = it % 512
            val y = it / 512
            val k = Cfa.RGGB.channel(x, y)
            val there = when {
                hypot((x - 256f) / 50f, (y - 238f) / 82f) < 1f -> 0.08f * floatArrayOf(1.5f, 1f, 0.7f)[k]
                y > 310 -> 0.012f
                x in 190 until 322 && y in 30 until 150 -> 4f
                else -> 0.12f
            }
            // how far away the window is
            val away = hypot(maxOf(190f - x, 0f, x - 322f), maxOf(30f - y, 0f, y - 150f))
            (there + 0.25f * exp(-away / 25f) * floatArrayOf(0.6f, 1f, 1.5f)[k]) / 4f
        })
        // as light as it was before the room got darker
        for (native in listOf(false, true)) for ((dim, was) in listOf(-0.6f to 145f, -0.3f to 146f, 0f to 133f)) {
            val p = develop(MergedRaw(scene, 5f), quiet(), DevelopParams(4f, 0.35f, 0f, auto = 0.9f, dim = dim, face = area), native)
            val forehead = p.rgb(256, 162)[1] * 255
            assertEquals("native $native, dim $dim", was, forehead, 4f)
        }
    }

    /** A dark room with things in it, and maybe a lamp of [size] by [size] points that is far too bright for the sensor. */
    private fun darkRoom(lamp: Boolean, size: Int = 32) = BayerImage(512, 384, FloatArray(512 * 384) {
        val x = it % 512
        val y = it / 512
        when {
            lamp && x in 300 until 300 + size && y in 40 until 40 + size -> 2f
            y > 300 -> 0.004f
            x < 280 -> 0.012f
            else -> 0.2f
        }
    })

    /** With a lamp in the picture the camera measures a bright place. The room around it is as dim as without. */
    @Test fun aLampInThePictureDoesNotMakeTheRoomBright() {
        for (native in listOf(false, true)) {
            fun shown(lamp: Boolean, dim: Float) = develop(MergedRaw(darkRoom(lamp), 1f), quiet(), DevelopParams(2f, 0.35f, 0f, auto = 0.7f, dim = dim), native).rgb(400, 200)[1] * 255
            val lit = shown(true, -2f)
            val dim = shown(true, -0.3f)
            println("LAMPROOM native $native: by day $lit, measured as a lit room $dim, dim ${shown(true, 1f)}, no lamp ${shown(false, -2f)} ${shown(false, -0.3f)}")
            assertTrue("native $native: the wall beside the lamp $lit $dim", lit - dim > 12f)
            assertEquals("native $native: as in a room that is known to be dim", shown(true, 1f), dim, 3f)
            assertEquals("native $native: without a lamp nothing changes", shown(false, -2f), shown(false, -0.3f), 0f)
            fun someone(dim: Float) = develop(MergedRaw(darkRoom(true), 1f), quiet(), DevelopParams(2f, 0.35f, 0f, auto = 0.7f, dim = dim, face = com.xlab.core.face.Area(0.6f, 0.4f, 0.7f, 0.6f)), native).rgb(333, 192)[1] * 255
            assertEquals("native $native: who is in it stays as light", someone(-2f), someone(-0.3f), 4f)
        }
    }

    /** The same room must not look like another one because a little more of the lamp is in the picture. */
    @Test fun nothingJumpsWhenALampEntersThePicture() {
        for (native in listOf(false, true)) {
            // from 0.01 to 3 % of the picture. Every fourth pixel is looked at, so other sizes would count as one of these
            val sizes = listOf(4, 8, 12, 16, 20, 24, 28, 32, 40, 48, 60, 76)
            for ((name, x) in listOf("shade" to 100, "wall" to 450)) {
                val seen = sizes.map { develop(MergedRaw(darkRoom(true, it), 1f), quiet(), DevelopParams(2f, 0.35f, 0f, auto = 0.7f, dim = -0.3f), native).rgb(x, 250)[1] * 255 }
                println("LAMPGROWS native $native $name: ${seen.map { it.toInt() }}")
                val steps = seen.zipWithNext { a, b -> abs(a - b) }.zip(sizes.zipWithNext { a, b -> 2f * kotlin.math.log2(b.toFloat() / a) }) { change, doublings -> change / doublings }
                assertTrue("native $native: the $name jumps, by $steps each time the lamp doubles", steps.all { it < 12f })
            }
        }
    }

    @Test fun bothWaysAgreeOnARoomWithALamp() {
        for (dim in floatArrayOf(-2f, -0.7f, -0.3f, 0.2f)) {
            val (a, b) = listOf(false, true).map { develop(MergedRaw(darkRoom(true), 1f), quiet(), DevelopParams(2f, 0.35f, 0f, auto = 0.7f, dim = dim), it) }
            for ((x, y) in listOf(400 to 200, 100 to 200, 400 to 350)) assertEquals("dim $dim at $x $y", a.rgb(x, y)[1], b.rgb(x, y)[1], 1.5f / 255)
        }
    }

    @Test fun someoneBeforeALampInADimRoomComesFirst() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        for (native in listOf(false, true)) {
            fun shown(dim: Float) = develop(MergedRaw(oneLamp(0.05f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, auto = 0.5f, face = area, dim = dim), native).let { p -> { x: Int, y: Int -> p.rgb(x, y)[1] * 255 } }
            val (lit, dim) = shown(0f) to shown(1f)
            val all = "native $native, lit and dim: wall ${lit(450, 60)} ${dim(450, 60)}, face ${lit(256, 190)} ${dim(256, 190)}"
            println("LAMP $all")
            assertTrue("$all: the wall must give way", lit(450, 60) - dim(450, 60) > 25f)
            assertTrue("$all: the face must hardly", lit(256, 190) - dim(256, 190) < 20f)
        }
    }

    @Test fun aTapOnAFaceInADimRoomDoesNotWashItOut() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        val tap = Spot(0.5f, 0.5f)
        // the camera reads only the face and asks for four times the light
        val (now, before) = com.xlab.core.night.Shot(50_000_000, 6400) to com.xlab.core.night.Shot(50_000_000, 1600)
        for (native in listOf(false, true)) {
            fun shown(light: com.xlab.core.night.Shot, spot: Spot?) = develop(
                MergedRaw(oneLamp(0.05f), 1f), quiet(),
                DevelopParams((light.light / before.light).toFloat(), 0.35f, 0f, auto = autoFor(light.exposureNs, light.iso), spot = spot, face = area, dim = dimFor(light.exposureNs, light.iso)), native,
            ).let { p -> listOf(256 to 190, 450 to 60, 256 to 320).map { (x, y) -> p.rgb(x, y)[1] * 255 } }
            val alone = shown(before, null)
            val m = com.xlab.core.camera.meteringFor(now, before, tap, area)
            println("TAP native $native: face, wall, shirt alone $alone, as it was ${shown(now, tap)}, tapped ${shown(m.light, m.spot)}, without the reading from before ${shown(now, null)}")
            assertEquals("native $native", alone, shown(m.light, m.spot))
            assertTrue("the case is a real one: ${shown(now, tap)}", shown(now, tap)[1] > alone[1] + 15f)
        }
    }

    /** Every third pixel, all three colors. */
    private fun sameInBothLanguages(what: String, show: (native: Boolean) -> PackedImage) {
        val (a, b) = listOf(false, true).map(show)
        for (y in 0 until a.height step 3) for (x in 0 until a.width step 3) for (c in 0..2) assertEquals("$what at $x $y, color $c", a.rgb(x, y)[c], b.rgb(x, y)[c], 1.5f / 255)
    }

    /** What the lens spreads beside a window loses its color by how much it is like daylight. A green and a red thing lie between like and unlike. */
    @Test fun bothWaysAgreeBesideAWindow() {
        val things = listOf(floatArrayOf(0.02f, 0.06f, 0.2f), floatArrayOf(0.03f, 0.06f, 0.05f), floatArrayOf(0.06f, 0.05f, 0.09f), floatArrayOf(0.02f, 0.05f, 0.05f))
        for (near in listOf(0.3f, 0.5f)) for ((cup, shirt) in things.zipWithNext()) sameInBothLanguages("near $near cup ${cup.toList()}") {
            develop(MergedRaw(windowGlow(near, 0.15f, 0f, cup, shirt), 1f), quiet(), DevelopParams(8f, 0.35f, 0f), it)
        }
    }

    /** Only glow of a certain strength tells the color of what reaches the room. Here the glow is far bluer in a ring just above that. */
    @Test fun bothWaysAgreeInTheGlowFurtherFromAWindow() {
        for (ring in listOf(0.03f, 0.05f)) for (blue in listOf(0.3f, 0.9f)) sameInBothLanguages("ring $ring blue $blue") {
            develop(MergedRaw(BayerImage(512, 384, FloatArray(512 * 384) {
                val x = it % 512
                val y = it / 512
                val out = hypot(maxOf(216 - x, x - 295, 0).toFloat(), maxOf(90 - y, y - 189, 0).toFloat())
                val glow = exp(-out / 30f)
                val there = if (out == 0f) 8f else if (out < 10f || (x / 24 + y / 24) % 2 == 0) 0.004f else 0.06f
                (there + glow * (1f + (if (glow in ring..2 * ring) blue else 0.03f) * (Cfa.RGGB.channel(x, y) - 1))) / 8f
            }), 1f), quiet(), DevelopParams(8f, 0.35f, 0f), it)
        }
    }

    /** Without a tap a dark picture is lifted by 1.15 stops at most, or its noise would show. */
    @Test fun aDarkPictureIsOnlyLiftedSoFar() {
        fun shown(light: Float, native: Boolean) = develop(
            MergedRaw(BayerImage(256, 192, FloatArray(256 * 192) { (if (it % 256 < 128) light else light * 0.6f) / 8f }), 1f), quiet(), DevelopParams(8f, 0.35f, 0f, auto = 1f), native,
        ).rgb(60, 90)[1] * 255
        for (native in listOf(false, true)) shown(0.005f, native).let { assertTrue("native $native: $it", it in 40f..56f) }
    }

    /** By day the lightest twentieth of the room beside a window tells how light it may get. Here another tenth of it is lighter than the rest. */
    @Test fun bothWaysAgreeOnTheLightestPartOfARoomWithAWindow() {
        for (share in listOf(0.08f, 0.12f)) for (light in listOf(0.3f, 0.6f)) {
            val room = roomWithAWindow(share, 8f)
            for (y in 0 until 384) for (x in 0 until 50) room.data[y * 512 + x] = light / 8f
            sameInBothLanguages("window $share, light part $light") { develop(MergedRaw(room, 1f), quiet(), DevelopParams(8f, 0.35f, 0f, dim = -1.3f), it) }
        }
    }

    @Test fun bothWaysAgreeOnFacesInADimRoom() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        // from a face in the dark to one right under the lamp
        for (face in floatArrayOf(0.01f, 0.03f, 0.05f, 0.16f, 0.4f, 0.8f)) for (dim in floatArrayOf(0.4f, 1f)) {
            fun shown(native: Boolean) = develop(MergedRaw(oneLamp(face), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, auto = 0.5f, face = area, dim = dim), native)
            for ((x, y) in listOf(256 to 190, 450 to 60, 50 to 200, 256 to 320)) for (c in 0..2) assertEquals("face $face dim $dim at $x $y", shown(false).rgb(x, y)[c], shown(true).rgb(x, y)[c], 1.5f / 255)
        }
    }

    @Test fun aFaceRightUnderTheLampDoesNotGlare() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        for (native in listOf(false, true)) {
            fun shown(dim: Float) = develop(MergedRaw(oneLamp(0.4f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, auto = 0.5f, face = area, dim = dim), native).rgb(256, 190)[1] * 255
            val (lit, dim) = shown(0f) to shown(1f)
            println("LAMP under native $native $lit $dim")
            assertTrue("native $native: $lit $dim", lit - dim in 8f..40f)
        }
    }

    /** Night is a third of a stop brighter than the camera measured. That is for the room: a face in the light may not burn out for it, a dark one gets it. */
    @Test fun nightBrightensTheRoomAndNotALightFace() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        val stops = 0.33f
        for (native in listOf(false, true)) for (dim in floatArrayOf(0f, 0.42f)) {
            fun shown(face: Float, asked: Float, forShade: Float) =
                develop(MergedRaw(oneLamp(face), 1f), quiet(), DevelopParams(2f.pow(asked), 0.35f, 0f, auto = 0.5f, asked = asked, face = area, dim = dim, forShade = forShade), native)
                    .let { p -> listOf(p.rgb(256, 190)[0] * 255, p.rgb(50, 200)[1] * 255) }
            val (usual, before, now) = listOf(shown(0.4f, 0f, 0f), shown(0.4f, stops, 0f), shown(0.4f, stops, stops))
            val all = "native $native, dim $dim: face and wall $usual, asked for more $before, in Night $now"
            println("NIGHTFACE $all")
            assertTrue("$all: this face was too light", before[0] > usual[0] + 6f)
            assertEquals("$all: the face", usual[0], now[0], 2f)
            assertEquals("$all: the wall", before[1], now[1], 1.5f)
            val dark = shown(0.03f, stops, stops)[0] to shown(0.03f, stops, 0f)[0]
            assertEquals("native $native, dim $dim: a dark face", dark.second, dark.first, 0.5f)
            // with the slider far up the two limits of a face meet, and below 0 it may not make a face lighter
            for (dimmer in listOf(dim, 1f)) for (much in listOf(1f, 2f)) {
                val far = develop(MergedRaw(oneLamp(0.4f), 1f), quiet(), DevelopParams(2f.pow(much), 0.35f, 0f, auto = 0.5f, asked = much, face = area, dim = dimmer, forShade = much), native).rgb(256, 190)[0]
                val without = develop(MergedRaw(oneLamp(0.4f), 1f), quiet(), DevelopParams(2f.pow(much), 0.35f, 0f, auto = 0.5f, asked = much, face = area, dim = dimmer), native).rgb(256, 190)[0]
                assertTrue("native $native, dim $dimmer, slider $much: $far, $without without", far < without && far > 0.5f)
            }
            assertEquals("native $native, dim $dim: slider below 0", shown(0.4f, -0.5f, 0f)[0], shown(0.4f, -0.5f, -0.5f)[0], 0.01f)
        }
    }

    @Test fun theSameDimRoomTwiceLooksTheSame() {
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        val room = oneLamp(0.16f)
        for (native in listOf(false, true)) {
            // the camera measures a third of a stop less the second time, or no face is found
            fun wall(iso: Int, face: com.xlab.core.face.Area?) =
                develop(MergedRaw(room, 1f), quiet(), DevelopParams(iso / 9000f, 0.35f, 0f, auto = 0.5f, face = face, dim = dimFor(100_000_000, iso)), native).rgb(450, 60)[1] * 255
            val first = wall(7000, area)
            val second = wall(5600, area)
            val unseen = wall(7000, null)
            println("LAMP twice native $native: $first $second, no face $unseen")
            assertEquals("native $native: measured differently", first, second, 14f)
            assertEquals("native $native: no face found", first, unseen, 14f)
        }
    }

    @Test fun aPaleRoomWithOneLampMayGetMuchDarker() {
        // pale everywhere, so the camera made it too bright, and by more than would be put right in a lit room
        val scene = BayerImage(512, 384, FloatArray(512 * 384) { 0.62f + 0.1f * (it % 512) / 512 })
        for (native in listOf(false, true)) {
            fun shown(dim: Float) = develop(MergedRaw(scene, 1f), quiet(), DevelopParams(3f, 0.35f, 0f, auto = 1f, dim = dim), native).rgb(256, 190)[1] * 255
            val (lit, dim) = shown(-2f) to shown(1f)
            println("LAMP pale native $native $lit $dim")
            assertTrue("native $native: $lit $dim", lit - dim > 50f)
        }
    }

    @Test fun anExposureSetByHandIsNeverDimmed() {
        for (native in listOf(false, true)) {
            fun shown(dim: Float) = develop(MergedRaw(oneLamp(0.16f), 1f), quiet(), DevelopParams(1f, 0.35f, 0f, fixed = true, dim = dim), native).data.toList()
            assertEquals("native $native", shown(0f), shown(1f))
        }
    }

    @Test fun aFaceInTheLightOfAWindowLeavesTheRoomBehindItDim() {
        // the light falls on the face from behind the camera and reaches hair and shirt too. The numbers are those of a real photo
        val area = com.xlab.core.face.Area(0.42f, 0.4f, 0.58f, 0.6f)
        fun isSkin(x: Int, y: Int) = x in 200 until 312 && y in 130 until 260
        fun there(x: Int, y: Int) = when {
            isSkin(x, y) -> 0.37f
            x in 200 until 312 && y in 70 until 130 -> 0.036f
            x in 100 until 412 && y >= 260 -> 0.065f
            x < 180 && y > 130 -> 0.02f
            x > 500 && y > 370 -> 0.0005f
            else -> 0.115f
        }
        val tint = floatArrayOf(1.45f, 0.87f, 0.87f, 0.81f)
        val scene = BayerImage(512, 384, FloatArray(512 * 384) { val x = it % 512; val y = it / 512; there(x, y) * if (isSkin(x, y)) tint[Cfa.RGGB.plane(x, y)] else 1f })
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(scene, 1f), quiet(), DevelopParams(1f, 0.35f, 0f, auto = 0.7f, face = area), native)
            fun at(x: Int, y: Int) = p.rgb(x, y)[1]
            val all = "native $native face ${at(256, 190)} hair ${at(256, 95)} shirt ${at(256, 320)} furniture ${at(80, 250)} wall ${at(420, 100)}"
            assertTrue("$all: the face must be well lit", at(256, 190) in 0.5f..0.72f)
            assertTrue("$all: black hair must be black", at(256, 95) < 0.19f)
            assertTrue("$all: the shirt must be black", at(256, 320) < 0.29f)
            assertTrue("$all: the wall must be there, but dimmer than the face", at(420, 100) in 0.3f..0.47f)
        }
    }

    /** Moving the slider makes the camera expose longer. That does not make the place any darker. */
    @Test fun theExposureSliderIsEvenInEveryRoom() {
        for (native in listOf(false, true)) for ((place, iso) in listOf("outdoors" to 50, "by day" to 1000, "at dusk" to 2400, "by lamplight" to 9000)) {
            val wall = List(5) { i ->
                val asked = (i - 2) / 2f
                val brighter = 2f.pow(asked)
                val (ns, sensitivity) = (20_000_000 * brighter).toLong() to iso
                develop(MergedRaw(bedroom(2.5f), 1f), quiet(), DevelopParams(4f * brighter, 0.35f, 0f, 0.3f, auto = autoFor(ns, sensitivity, asked), asked = asked, dim = dimFor(ns, sensitivity, asked)), native).rgb(150, 60)[1] * 255
            }
            val steps = wall.zipWithNext { a, b -> b - a }
            println("SLIDER native $native $place: $wall")
            assertTrue("native $native $place: $steps", steps.min() > 0.6f * steps.max())
        }
    }

    @Test fun theExposureSliderKeepsItsFullEffect() {
        for (native in listOf(false, true)) for (scene in listOf(hall(0.5f), roof(0.5f))) {
            // the camera's reading already holds what was asked for, so the gain changes along with it
            val (less, normal, more) = listOf(-1f, 0f, 1f).map { develop(MergedRaw(scene, 1f), quiet(), DevelopParams(2f * 2f.pow(it), 0.35f, 0f, asked = it), native).rgb(200, 200)[1] }
            // one stop is 0.16 to 0.2 at middle grey, and less in the dark
            val step = if (normal > 0.4f) 0.13f else 0.07f
            assertTrue("native $native: $less $normal $more", normal - less > step && more - normal > step)
        }
    }

    @Test fun darkCornersOfANightBurstComeOutClean() {
        val real = noiseFor(6400, 2.87e-3f, 0f)
        val frames = List(15) { n ->
            val rnd = java.util.Random(n.toLong())
            ArrayRaw(256, 128, ShortArray(256 * 128) {
                (64f + (0.002f + rnd.nextGaussian().toFloat() * sqrt(real.first * 0.002f + real.second)) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
            })
        }
        fun speckle(s: Float, o: Float): Float {
            val m = meta().copy(noiseS = s, noiseO = o)
            return grain(develop(mergeBurst(frames, m), m, DevelopParams(8f, 0f, 0.6f)), 20, 236)
        }
        val left = speckle(real.first, real.second)
        assertTrue("$left", left < 0.008f) // was 0.023
    }

    /** Five frames of a room so dark that ISO is at its limit, as they come from this phone: what the sensor sees before white balance. */
    private fun darkRoom(noise: Boolean, stuck: Map<Int, Float> = emptyMap(), native: Boolean = false, scene: (Int, Int) -> FloatArray): Pair<MergedRaw, RawMeta> {
        val real = noiseFor(6400, 0f, 0f)
        val m = RawMeta(
            Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(1.4f, 1f, 1f, 2.6f), floatArrayOf(1.46f, -0.56f, 0.1f, -0.36f, 1.12f, 0.24f, -0.04f, -1.45f, 2.49f),
            null, real.first, real.second,
        )
        val light = FloatArray(512 * 384) { scene(it % 512, it / 512)[m.cfa.channel(it % 512, it / 512)] / m.wbGains[m.cfa.plane(it % 512, it / 512)] }
        if (!noise) return MergedRaw(BayerImage(512, 384, light), 5f) to m
        val frames = List(5) { n ->
            val rnd = java.util.Random(n + 3L)
            ArrayRaw(512, 384, ShortArray(512 * 384) {
                val v = light[it] + (stuck[it] ?: 0f)
                (64f + (v + rnd.nextGaussian().toFloat() * sqrt(real.first * v + real.second)) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
            })
        }
        return mergeBurst(if (native) frames.map { com.xlab.core.NativeTest.Direct(it) } else frames, m, native = native) to m
    }

    /** How much red and blue differ from green, on average over a square, in levels of 255. */
    private fun PackedImage.colorOf(x0: Int, y0: Int, size: Int): Pair<Double, Double> {
        var r = 0.0
        var b = 0.0
        for (y in y0 until y0 + size) for (x in x0 until x0 + size) rgb(x, y).let { c -> r += c[0] - c[1]; b += c[2] - c[1] }
        return r * 255 / (size * size) to b * 255 / (size * size)
    }

    @Test fun aDarkRoomHasNoColoredBlotches() {
        // black cloth, an arm in the shade and a grey wall
        val surfaces = listOf(floatArrayOf(0.0022f, 0.002f, 0.0021f), floatArrayOf(0.02f, 0.0125f, 0.0085f), floatArrayOf(0.04f, 0.04f, 0.038f))
        val (merged, m) = darkRoom(true) { x, _ -> surfaces[minOf(x / 170, 2)] }
        for (native in listOf(false, true)) {
            val p = develop(merged, m, DevelopParams(4.7f, 0.35f, 0.6f, auto = 0.5f), native)
            // was 14.3, 12.7 and 3.5
            for ((i, most) in listOf(4.5, 5.0, 1.0).withIndex()) {
                val blocks = (24..136 step 16).flatMap { x -> (24 until 350 step 16).map { y -> p.colorOf(170 * i + x, y, 16) } }
                fun spread(of: (Pair<Double, Double>) -> Double) = blocks.map(of).let { v -> sqrt(v.sumOf { (it - v.average()).pow(2) } / v.size) }
                val blotches = hypot(spread { it.first }, spread { it.second })
                println("BLOTCH native $native surface $i: $blotches")
                assertTrue("native $native, surface $i differs by $blotches from place to place", blotches < most)
            }
        }
    }

    @Test fun smallColoredThingsInADarkRoomKeepTheirColor() {
        // spines of books, 16 and 8 pixels wide
        val books = listOf(floatArrayOf(0.03f, 0.008f, 0.008f), floatArrayOf(0.008f, 0.012f, 0.03f), floatArrayOf(0.03f, 0.024f, 0.006f), floatArrayOf(0.007f, 0.02f, 0.01f))
        for (wide in listOf(16, 8)) {
            val scene = { x: Int, y: Int -> if (y < 100 || y >= 280) floatArrayOf(0.004f, 0.004f, 0.004f) else books[x / wide % 4] }
            for (native in listOf(false, true)) {
                fun shown(noise: Boolean) = darkRoom(noise, scene = scene).let { (merged, m) -> develop(merged, m, DevelopParams(4.7f, 0.35f, if (noise) 0.6f else 0f, auto = 0.5f), native) }
                val clean = shown(false)
                val noisy = shown(true)
                for (k in 0 until 4) {
                    fun color(p: PackedImage) = (64 / wide until 448 / wide step 4).flatMap { n -> (110 until 270 step 8).map { y -> p.colorOf((n + k) * wide + wide / 4, y, wide / 2) } }.let { c -> c.map { it.first }.average() to c.map { it.second }.average() }
                    val (a, b) = color(clean) to color(noisy)
                    val kept = (a.first * b.first + a.second * b.second) / (a.first * a.first + a.second * a.second)
                    println("BOOKS native $native, $wide px, book $k: $a -> $b, kept $kept")
                    assertTrue("native $native, $wide px, book $k kept $kept", kept > if (wide == 16) 0.86 else 0.78)
                }
            }
        }
    }

    @Test fun faintStuckPixelsDoNotShineInADarkRoom() {
        // too weak to be told from noise in a single frame, on cloth and on skin, one in each square of an uneven grid, of every color
        val lines = listOf(3, 53, 117, 163, 239, 291, 343, 412, 450, 505)
        val stuck = (0 until 48).associate { ((lines[it / 8] + 25 + it / 2 % 2) * 512 + lines[it % 8] + 20 + it / 8 % 2) to 0.02f + 0.005f * (it % 7) }
        val scene = { x: Int, y: Int -> if (lines.any { x - it in 0..2 || y - it in 0..2 }) floatArrayOf(0.05f, 0.05f, 0.05f) else if (x < 239) floatArrayOf(0.0022f, 0.002f, 0.0021f) else floatArrayOf(0.02f, 0.0125f, 0.0085f) }
        for (native in listOf(false, true)) {
            fun shown(stuck: Map<Int, Float>) = darkRoom(true, stuck, native, scene).let { (merged, m) -> develop(merged, m, DevelopParams(4.7f, 0.35f, 0.6f, auto = 0.5f), native) }
            val without = shown(emptyMap())
            val with = shown(stuck)
            // how much brighter any color is at most there or beside it, in levels of 255
            val shines = stuck.keys.map { i ->
                (0..8).maxOf { n -> (i % 512 + n % 3 - 1 to i / 512 + n / 3 - 1).let { (x, y) -> with.rgb(x, y).zip(without.rgb(x, y)).maxOf { (a, b) -> a - b } } } * 255
            }.sorted()
            val seen = shines.count { it > 25 }
            println("DOTS native $native: ${shines.map { it.toInt() }}")
            assertTrue("native $native: $seen of ${stuck.size} stuck pixels show", seen <= 6) // was 26
        }
    }

    @Test fun skinAndWoodKeepTheirFineTextureAtNight() {
        val real = noiseFor(6400, 0f, 0f)
        val m = meta().copy(noiseS = real.first, noiseO = real.second)
        // a lit surface with lines a tenth brighter and darker, two pixels wide, in five frames
        fun surface(depth: Float) = mergeBurst(List(5) { n ->
            val rnd = java.util.Random(n + 3L)
            ArrayRaw(256, 128, ShortArray(256 * 128) {
                val v = 0.05f * if (it % 256 / 2 % 2 == 0) 1f - depth else 1f + depth
                (64f + (v + rnd.nextGaussian().toFloat() * sqrt(real.first * v + real.second)) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
            })
        }, m)
        val (lined, plain) = surface(0.1f) to surface(0f)
        for (native in listOf(false, true)) {
            fun green(merged: MergedRaw, denoise: Float) = develop(merged, m, DevelopParams(4f, 0f, denoise), native).let { p -> List(224 * 108) { p.rgb(16 + it % 224, 10 + it / 224)[1].toDouble() } }
            fun depth(denoise: Float) = green(lined, denoise).withIndex().groupBy({ (it.index % 224) / 2 % 2 }, { it.value }).let { it.getValue(1).average() - it.getValue(0).average() }
            fun grain(denoise: Float) = green(plain, denoise).let { v -> val a = v.average(); sqrt(v.sumOf { (it - a) * (it - a) } / v.size) }
            val (kept, left) = depth(0.6f) / depth(0f) to grain(0.6f) / grain(0f)
            println("TEXTURE native $native: lines kept $kept, grain left $left")
            assertTrue("native $native lines $kept", kept > 0.56)
            assertTrue("native $native grain $left", left < 0.55)
        }
    }

    @Test fun faintTextureInTheDarkSurvivesNoiseReduction() {
        val real = noiseFor(6400, 0f, 0f)
        val m = meta().copy(noiseS = real.first, noiseO = real.second)
        // kept now: 0.39, 0.58 and 0.80. Until 0.18 it was 0.41, 0.62 and 0.81, with three to five times as much color noise
        for ((width, least) in listOf(3 to 0.38, 4 to 0.56, 6 to 0.77)) {
            // stripes a quarter brighter and darker than a very dark surface, buried in the noise of a single frame
            val frames = List(15) { n ->
                val rnd = java.util.Random(n + 9L)
                ArrayRaw(256, 128, ShortArray(256 * 128) {
                    val v = 0.004f * if (it % 256 / width % 2 == 0) 0.75f else 1.25f
                    (64f + (v + rnd.nextGaussian().toFloat() * sqrt(real.first * v + real.second)) * 959f + 0.5f).toInt().coerceIn(0, 1023).toShort()
                })
            }
            val merged = mergeBurst(frames, m)
            fun contrast(denoise: Float, native: Boolean): Double {
                val p = develop(merged, m, DevelopParams(8f, 0f, denoise), native)
                fun stripes(odd: Int) = (16 until 240).filter { it / width % 2 == odd && it % width in 1..width - 2 }.flatMap { x -> (10 until 118).map { y -> p.rgb(x, y)[1].toDouble() } }.average()
                return stripes(1) - stripes(0)
            }
            for (native in listOf(false, true)) {
                val kept = contrast(0.6f, native) / contrast(0f, native)
                assertTrue("native $native, $width px kept $kept", kept > least)
            }
        }
    }

    @Test fun aPhoneThatClaimsNoNoiseInTheDarkIsNotBelieved() {
        val (s, o) = noiseFor(6400, 2.87e-3f, 0f)
        // measured on real frames: three to six of 959 steps in the dark, and grain that grows with light
        assertTrue("dark $o", sqrt(o) * 959f in 3f..6f)
        assertTrue("light $s", s in 1e-3f..2.5e-3f)
        val (day, _) = noiseFor(50, 8.36e-4f, 0f)
        assertTrue("daylight $day", day < 5e-5f)
        assertEquals(1e-4f to 1e-6f, noiseFor(400, 1e-4f, 1e-6f))
    }

    @Test fun aCutLensMapCorrectsTheSamePlacesAlike() {
        val map = ShadingMap(17, 13, FloatArray(17 * 13 * 4) { 1f + 0.02f * (it / 4 % 17 - 8) * (it / 4 % 17 - 8) + 0.02f * (it / 68 - 6) * (it / 68 - 6) + 0.01f * (it % 4) })
        val c = zoomCrop(4080, 3060, 2f)
        val cut = map.part(c, 4080, 3060)
        for (y in 0 until c.height step 51) for (x in 0 until c.width step 51) for (p in 0..3) {
            val whole = map.gain(p, (x + c.x) / 4079f, (y + c.y) / 3059f)
            assertEquals(1f, cut.gain(p, x / (c.width - 1f), y / (c.height - 1f)) / whole, 0.005f)
        }
    }

    /** With a shutter time or ISO chosen by hand, twice the light has to look like twice the light. */
    @Test fun aChosenExposureIsTakenAtItsWord() {
        fun linear(v: Float) = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
        for (native in listOf(false, true)) for (tone in listOf(0.1f, 0.35f, 0.5f)) {
            fun shade(light: Float) = linear(develop(MergedRaw(roof(light), 1f), quiet(), DevelopParams(1f, tone, 0f, 0f, fixed = true), native).rgb(200, 200)[1])
            val stops = listOf(0.25f, 0.5f, 1f).map(::shade).zipWithNext { a, b -> log2(b / a) }
            println("chosen exposure, native $native, tone $tone: $stops")
            for (s in stops) assertEquals("native $native tone $tone", 1f, s, 0.1f)
        }
    }
}
