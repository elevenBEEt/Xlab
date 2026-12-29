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

    /**
     * Someone before a white wall under warm lamps. The wall keeps its warmth, right up to the head, but skin is warm already and would
     * turn orange. The colors are those of this phone, and yellow wood has to stay as it is as well. An arm far from the face is skin too.
     */
    @Test fun skinUnderWarmLampsIsNotOrangeAndTheRoomStaysWarm() {
        val matrix = floatArrayOf(745f, -279f, 46f, -186f, 576f, 122f, -18f, -704f, 1234f).map { it / 512 }.toFloatArray()
        val skin = floatArrayOf(0.15f, 0.112f, 0.096f)
        val area = com.xlab.core.face.Area(0.4f, 0.35f, 0.6f, 0.65f)
        for (native in listOf(false, true)) for (lamp in listOf(floatArrayOf(1.54f, 1f, 1f, 2.42f), floatArrayOf(1.34f, 1f, 1f, 2.63f))) {
            fun shown(gains: FloatArray, warm: Float, face: com.xlab.core.face.Area? = area): PackedImage {
                val m = meta(Cfa.GRBG, gains).let { RawMeta(it.cfa, it.black, it.white, gains, matrix, null, it.noiseS, it.noiseO) }
                val image = BayerImage(512, 384, FloatArray(512 * 384) { i ->
                    val (x, y) = i % 512 to i / 512
                    val c = m.cfa.channel(x, y)
                    val light = when {
                        x in 205 until 307 && y in 134 until 250 -> skin[c]
                        x in 180 until 332 && y >= 250 -> 0.004f
                        x < 60 -> floatArrayOf(0.1f, 0.095f, 0.045f)[c]
                        x > 450 && y > 200 || x in 380 until 392 && y > 200 -> skin[c] * 0.7f
                        else -> 0.2f
                    }
                    light / lamp[m.cfa.plane(x, y)]
                })
                return develop(MergedRaw(image, 5f), m, DevelopParams(2f, 0.35f, 0f, 0.3f, face = face, warm = warm), native)
            }
            fun bright(p: PackedImage) = p.rgb(256, 190).let { 0.2126f * it[0] + 0.7152f * it[1] + 0.0722f * it[2] }
            fun lean(p: PackedImage, x: Int, y: Int) = p.rgb(x, y).let { (it[0] - it[2]) * 255 }
            val kept = keepWarm(lamp)
            val (white, before, now) = listOf(shown(lamp, 1f), shown(kept, 1f), shown(kept, warmthKept(lamp, kept)))
            val all = "native $native, lamp ${lamp.toList()}: skin ${lean(white, 256, 190)} without the warmth, ${lean(before, 256, 190)} with it, now ${lean(now, 256, 190)}, wall ${lean(before, 400, 60)} ${lean(now, 400, 60)}, beside the head ${lean(before, 200, 190)} ${lean(now, 200, 190)}, door ${lean(before, 30, 190)} ${lean(now, 30, 190)}"
            println("WARMSKIN $all")
            val added = lean(before, 256, 190) - lean(white, 256, 190)
            assertTrue(all, lean(now, 256, 190) - lean(white, 256, 190) in 0.1f * added..0.4f * added)
            assertEquals(all, lean(before, 400, 60), lean(now, 400, 60), 0.01f)
            assertEquals(all, lean(before, 200, 190), lean(now, 200, 190), 1.5f)
            assertEquals(all, lean(before, 30, 190), lean(now, 30, 190), 6f)
            assertTrue("$all, arm ${lean(before, 480, 300)} ${lean(now, 480, 300)}", lean(now, 480, 300) < lean(before, 480, 300) - 0.5f * added)
            assertTrue("$all, thin arm ${lean(before, 386, 300)} ${lean(now, 386, 300)}", lean(now, 386, 300) < lean(before, 386, 300) - 0.45f * added)
            assertEquals("$all: as bright", bright(before), bright(now), 0.03f)
            assertTrue("native $native: without a face nothing changes", shown(kept, 1f, null).data.contentEquals(shown(kept, warmthKept(lamp, kept), null).data))
        }
    }

    /**
     * Beside a second, warmer lamp a white wall is as warm as skin, but by having little blue and not much red. With someone in the picture it
     * lost its warmth partway and got a greenish band.
     */
    @Test fun aWallNearAWarmerLampGetsNoGreenBand() {
        val matrix = floatArrayOf(745f, -279f, 46f, -186f, 576f, 122f, -18f, -704f, 1234f).map { it / 512 }.toFloatArray()
        val skins = listOf(floatArrayOf(0.15f, 0.112f, 0.096f), floatArrayOf(0.24f, 0.19f, 0.165f), floatArrayOf(0.075f, 0.052f, 0.043f))
        val area = com.xlab.core.face.Area(0.7f, 0.35f, 0.9f, 0.65f)
        val lamp = floatArrayOf(1.4f, 1f, 1f, 2.55f)
        val kept = keepWarm(lamp)
        for (native in listOf(false, true)) for (skin in skins) for (much in listOf(1f, 1.5f, 2f)) {
            fun shown(warm: Float): PackedImage {
                val m = meta(Cfa.GRBG, kept).let { RawMeta(it.cfa, it.black, it.white, kept, matrix, null, it.noiseS, it.noiseO) }
                val image = BayerImage(512, 384, FloatArray(512 * 384) { i ->
                    val (x, y) = i % 512 to i / 512
                    val c = m.cfa.channel(x, y)
                    val near = (1f - x / 300f).coerceIn(0f, 1f) * much
                    val light = if (x in 358 until 460 && y in 134 until 250) skin[c] else 0.2f * (1f - floatArrayOf(0f, 0.1f, 0.3f)[c] * near)
                    light / lamp[m.cfa.plane(x, y)]
                })
                return develop(MergedRaw(image, 5f), m, DevelopParams(2f, 0.35f, 0f, 0.3f, face = area, warm = warm), native)
            }
            val (before, now) = shown(1f) to shown(warmthKept(lamp, kept))
            val places = (10..330 step 20).toList()
            fun of(p: PackedImage) = places.map { x -> p.rgb(x, 60).map { it * 255 } }
            val all = "native $native skin ${skin.toList()} light $much: before ${of(before).map { c -> c.map { it.toInt() } }}, now ${of(now).map { c -> c.map { it.toInt() } }}"
            for ((b, n) in of(before).zip(of(now))) for (k in 0..2) assertEquals(all, b[k], n[k], 6f)
            // from far away toward the lamp
            fun rises(p: PackedImage) = of(p).zipWithNext { near, far -> near[0] - near[2] - far[0] + far[2] }
            for ((b, n) in rises(before).zip(rises(now))) assertTrue("warmth falls: $all", n > minOf(b, 0f) - 1.5f)
            for ((b, n) in of(before).zip(of(now))) assertTrue("less red: $all", n[0] > b[0] - 3f)
        }
    }

    /** Both ways of developing have to cool skin alike, with haze, noise reduction and an edge between skin and wall. */
    @Test fun bothWaysCoolSkinAlike() {
        // the paler ones are only half sure to turn orange, or not at all
        for (skin in listOf(floatArrayOf(0.15f, 0.112f, 0.096f), floatArrayOf(0.116f, 0.112f, 0.105f), floatArrayOf(0.11f, 0.112f, 0.105f), floatArrayOf(0.1f, 0.112f, 0.106f))) bothWaysCoolSkinAlike(skin)
    }

    private fun bothWaysCoolSkinAlike(skin: FloatArray) {
        val area = com.xlab.core.face.Area(0.4f, 0.35f, 0.6f, 0.65f)
        val lamp = floatArrayOf(1.4f, 1f, 1f, 2.5f)
        val kept = keepWarm(lamp)
        val m = meta(Cfa.GRBG, kept)
        val image = BayerImage(512, 384, FloatArray(512 * 384) { i ->
            val (x, y) = i % 512 to i / 512
            val c = m.cfa.channel(x, y)
            val away = kotlin.math.hypot(x - 256f, y - 190f)
            val light = if (away < 60) skin[c] * (0.4f + away / 60f) else if (y > 280) 0.006f else 0.2f
            (light + 0.6f * kotlin.math.exp(-kotlin.math.hypot(x - 420f, y - 60f) / 30f) + 0.002f * ((i * 7919) % 13 - 6)) / lamp[m.cfa.plane(x, y)]
        })
        val (a, b) = listOf(false, true).map { develop(MergedRaw(image, 5f), m, DevelopParams(2f, 0.35f, 0.6f, 0.3f, face = area, warm = warmthKept(lamp, kept)), it) }
        for (y in 0 until 384 step 3) for (x in 0 until 512 step 3) for (k in 0..2) assertEquals("skin ${skin.toList()} at $x $y", a.rgb(x, y)[k], b.rgb(x, y)[k], 1.5f / 255)
    }

    /**
     * Orange cloth right above or below skin has its hue but is far more colorful, so it does not count as skin and only loses warmth by the skin beside it.
     * So the nodes above and below a row have to differ, and by a strong lamp red and blue change by different steps.
     */
    @Test fun bothWaysCoolSkinAlikeUnderOrangeCloth() {
        val lamp = floatArrayOf(1.4f, 1f, 1f, 2.5f)
        val m = meta(Cfa.GRBG, keepWarm(lamp))
        val skin = floatArrayOf(0.15f, 0.112f, 0.096f)
        val cloth = floatArrayOf(0.34f, 0.112f, 0.02f)
        for (flipped in listOf(false, true)) for (edge in listOf(150, 166, 182, 198)) {
            fun row(y: Int) = if (flipped) 383 - y else y
            val image = BayerImage(512, 384, FloatArray(512 * 384) { i ->
                val (x, y) = i % 512 to i / 512
                val c = m.cfa.channel(x, y)
                (if (row(y) > 320) 0.006f else if (x !in 170 until 342) 0.2f else if (row(y) < edge) cloth[c] else skin[c]) / lamp[m.cfa.plane(x, y)]
            })
            val top = edge / 384f + 0.1f
            val area = com.xlab.core.face.Area(0.4f, if (flipped) 0.2f else top, 0.6f, if (flipped) 1f - top else 0.8f)
            val shown = listOf(1.5f, 1f).map { warm -> listOf(false, true).map { develop(MergedRaw(image, 5f), m, DevelopParams(2f, 0.35f, 0f, 0.3f, face = area, warm = warm), it) } }
            val (a, b) = shown[0]
            for (y in 0 until 384 step 2) for (x in 0 until 512 step 3) for (k in 0..2) assertEquals("flipped $flipped edge $edge at $x $y, color $k", a.rgb(x, y)[k], b.rgb(x, y)[k], 1.5f / 255)
            fun cooled(y: Int) = (shown[1][0].rgb(256, row(y))[0] - a.rgb(256, row(y))[0]) * 255
            assertTrue("the skin is cooled, or this tests nothing: ${cooled(260)}", cooled(260) > 4f)
        }
    }
}
