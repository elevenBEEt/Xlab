package com.xlab.core.night

import com.xlab.core.raw.part
import com.xlab.core.camera.zoomCrop
import com.xlab.core.NativeTest.Direct
import com.xlab.core.raw.ArrayRaw
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.DevelopParams
import com.xlab.core.raw.MergedRaw
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.develop
import com.xlab.core.raw.noiseFor
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** One short frame for the highlights and longer ones for everything else. */
class BracketTest {
    private val w = 256
    private val h = 192
    private val noise = noiseFor(50, 0f, 0f)
    private val m = meta().copy(noiseS = noise.first, noiseO = noise.second)

    /** A frame that received [light] times the scene's light and is cut off where the sensor is full. */
    private fun frame(light: Float, seed: Long, scene: (Int, Int) -> Float): ArrayRaw {
        val rnd = Random(seed)
        return ArrayRaw(w, h, ShortArray(w * h) {
            val v = scene(it % w, it / w) * light
            val p = (it / w and 1) * 2 + (it % w and 1)
            val noisy = v + rnd.nextGaussian().toFloat() * sqrt(m.noiseS * v + m.noiseO)
            (m.black[p] + noisy * (m.white - m.black[p]) + 0.5f).toInt().coerceIn(0, m.white.toInt()).toShort()
        })
    }

    private fun merge(frames: List<ArrayRaw>, ratios: List<Float>, native: Boolean, reference: Int? = 1): MergedRaw =
        mergeBurst(frames.map { Direct(it) }, m, reference, native, ratios.map { FrameLight(it, m.noiseS, m.noiseO) })

    private fun error(a: MergedRaw, truth: Float) = sqrt(a.image.data.sumOf { ((it - truth) * (it - truth)).toDouble() } / a.image.data.size)

    @Test fun threeFramesAreCleanerInTheShadeThanSixDarkOnes() {
        val shade = 0.004f
        val old = mergeBurst(List(6) { Direct(frame(0.6f, it + 1L) { _, _ -> shade }) }, m)
        val new = merge(listOf(frame(0.25f, 7) { _, _ -> shade }, frame(2f, 8) { _, _ -> shade }, frame(2f, 9) { _, _ -> shade }), listOf(1f, 8f, 8f), true)
        val before = error(old, shade * 0.6f) / 0.6
        val after = error(new, shade * 0.25f) / 0.25
        assertTrue("$before -> $after", after < before * 0.7)
    }

    @Test fun whatTheLongFramesBlowOutComesFromTheShortOne() {
        val scene = { x: Int, _: Int -> if (x < 128) 0.1f else 2.4f }
        for (native in listOf(false, true)) {
            val out = merge(listOf(frame(0.25f, 1, scene), frame(1f, 2, scene), frame(1f, 3, scene)), listOf(1f, 4f, 4f), native).image
            for (y in 8 until h - 8) for (x in 140 until w - 8) assertEquals("native $native at $x,$y", 0.6f, out.data[y * w + x], 0.03f)
        }
    }

    @Test fun blownBordersAreFilledEvenWhenTheShortFrameDoesNotReachThem() {
        // bright patches everywhere, with a dark pattern to align on
        val still = { x: Int, y: Int -> if ((x / 24 + y / 24) % 3 == 0) 0.2f + 0.1f * ((x / 8 + y / 8) % 2) else 2f }
        val moved = { x: Int, y: Int -> still(x + 12 + 240, y + 8 + 240) }
        val here = { x: Int, y: Int -> still(x + 240, y + 240) }
        for (native in listOf(false, true)) {
            val out = merge(listOf(frame(0.25f, 1, moved), frame(1f, 2, here)), listOf(1f, 4f), native).image
            var wrong = 0
            var dark = 0
            for (y in 0 until h) for (x in 0 until w) if (here(x, y) == 2f) {
                if (abs(out.data[y * w + x] - 0.25f) < 0.02f) wrong++
                if (out.data[y * w + x] < 0.23f) dark++
            }
            // unfilled borders were 2900. What is left lies beside dark patches in the corner, where the pattern lines up a little off
            assertTrue("native $native: $wrong pixels left at the long frame's limit", wrong < 60)
            assertEquals("native $native: pixels darker than that", 0, dark)
        }
    }

    @Test fun movingSquareLeavesNoGhost() {
        fun scene(i: Int) = { x: Int, y: Int -> if (x - i * 12 in 40..79 && y in 60..99) 0.7f else 0.1f }
        val out = merge(listOf(frame(0.25f, 1, scene(0)), frame(1f, 2, scene(1)), frame(1f, 3, scene(2))), listOf(1f, 4f, 4f), true).image
        for (by in 0 until 24) for (bx in 0 until 32) {
            var sum = 0f
            for (y in by * 8 until by * 8 + 8) for (x in bx * 8 until bx * 8 + 8) sum += out.data[y * w + x] * 4 - scene(1)(x, y)
            assertTrue("block $bx,$by off by ${sum / 64}", abs(sum / 64) < 0.04f)
        }
    }

    @Test fun aWronglyReportedExposureIsMeasured() {
        val scene = { x: Int, y: Int -> if (x >= 128) 2f else 0.15f + 0.1f * ((x / 16 + y / 16) % 2) }
        // reported as four times the light, really 4.4 times
        val out = merge(listOf(frame(0.25f, 1, scene), frame(1.1f, 2, scene)), listOf(1f, 4f), true).image
        fun average(from: Int, until: Int) = (8 until 184).flatMap { y -> (from until until).map { out.data[y * w + it].toDouble() } }.average()
        // both halves must come out equally bright, although one is made from the long frame and the other from the short one
        assertEquals(0.2 / 2, average(0, 112) / average(144, 256), 0.002)
    }

    /** Green fills up first. Unless it still reads as full after merging, the developer cannot tell and the place turns pink. */
    @Test fun aSkyTooBrightEvenForTheShortFrameStillReadsAsFull() {
        val part = floatArrayOf(1 / 2.03f, 1f, 1f, 1 / 1.69f)
        // a window with a soft edge, and hands that move a little between the frames
        fun scene(moved: Int) = { x: Int, y: Int ->
            val edge = minOf(minOf(x + moved - 60, 200 - x - moved), minOf(y - 40, 150 - y))
            val wall = 0.25f + 0.08f * (((x + moved) / 8 + y / 8) % 2)
            (wall + (8f - wall) * (0.5f + edge / 12f).coerceIn(0f, 1f)) * part[(y and 1) * 2 + (x and 1)]
        }
        // the short frame really got a bit more light than reported
        val frames = listOf(frame(0.19f, 1, scene(0)), frame(1f, 2, scene(2)), frame(1f, 3, scene(4)))
        for (native in listOf(false, true)) {
            val out = merge(frames, listOf(1f, 5.67f, 5.67f), native).image.data
            var inside = 0
            var pink = 0
            for (y in 8 until h - 8 step 2) for (x in 8 until w - 8 step 2) {
                val i = y * w + x
                val green = (out[i + 1] + out[i + w]) / 2
                val others = (out[i] * 2.03f + out[i + w + 1] * 1.69f) / 2
                if (x in 80..180 && y in 60..130) {
                    inside++
                    if (green < 0.985f) pink++
                }
                if (green in 0.3f..0.9f && others > 1.25f * green) pink++
            }
            assertTrue("native $native: $pink pink blocks, $inside in the sky", pink < 15)
        }
    }

    /** Where two tiles place the edge of a full area differently, a pixel is one or the other. Half full is a pink line. */
    @Test fun tilesThatDisagreeAboutAFullPlaceAreNotMixed() {
        // the long frames see nothing in the window but white, the short one sees that its upper part is not quite full
        fun scene(moved: (Int) -> Int) = { x: Int, y: Int ->
            val v = y + moved(x)
            // the wall moves, what is far behind the window does not
            if (v !in 40..151) 0.1f + 0.06f * ((x / 6 + v / 6) % 2) else if (y >= 60) 6f else 2f
        }
        val frames = listOf(frame(0.25f, 1, scene { if (it < 128) 0 else 12 }), frame(2f, 2, scene { 0 }), frame(2f, 3, scene { 0 }))
        for (native in listOf(false, true)) {
            val out = merge(frames, listOf(1f, 8f, 8f), native).image.data
            var mixed = 0
            for (y in 56 until 130) for (x in 8 until w - 8) if (out[y * w + x] in 0.56f..0.94f) mixed++
            assertTrue("native $native: $mixed mixed", mixed < 12)
        }
    }

    /** Nothing in a blown out sky tells how the camera moved there, so it has to follow what is around it. */
    @Test fun cloudsOnlyTheShortFrameSeesStayInOnePiece() {
        // red and blue are not full where green is, as with a real sensor
        val part = floatArrayOf(1 / 2.03f, 1f, 1f, 1 / 1.69f)
        val clouds = { x: Int, y: Int -> 1.3f + 0.4f * sin(x / 9f) * sin(y / 11f) }
        val ground = texture(400, 220).data
        val scene = { x: Int, y: Int -> if (y < 140) clouds(x, y) else 0.05f + 0.35f * ground[y * 400 + x] }
        val moved = { x: Int, y: Int -> scene(x + 100 + 10, y + 6) * part[(y and 1) * 2 + (x and 1)] }
        val here = { x: Int, y: Int -> scene(x + 100, y) * part[(y and 1) * 2 + (x and 1)] }
        for (native in listOf(false, true)) {
            val out = merge(listOf(frame(0.25f, 1, moved), frame(1.5f, 2, here), frame(1.5f, 3, here)), listOf(1f, 6f, 6f), native).image.data
            var wrong = 0
            for (y in 12 until 124) for (x in 16 until w - 16) if (abs(out[y * w + x] - 0.25f * here(x, y)) > 0.05f) wrong++
            assertTrue("native $native: $wrong pixels of sky out of place", wrong < 100)
        }
    }

    /** Someone dark walks past a blown out wall. The short frame saw them where the others saw only the wall. */
    @Test fun whoWalksPastABlownOutWallLeavesNoHoleAndNoGhost() {
        val wb = floatArrayOf(2f, 1f, 1f, 1.6f)
        val metaWb = meta(gains = wb).copy(noiseS = m.noiseS, noiseO = m.noiseO)
        fun scene(at: Int) = { x: Int, y: Int ->
            // a white wall, so green reaches the limit first
            val v = if (x - at in 0..47 && y in 60..131) 0.06f else if (y > 150) 0.3f + 0.2f * ((x / 6 + y / 6) % 2) else 5f
            v / wb[(y and 1) * 2 + (x and 1)]
        }
        for (native in listOf(false, true)) {
            val frames = listOf(frame(0.25f, 1, scene(60)), frame(1.5f, 2, scene(130)), frame(1.5f, 3, scene(130)))
            val out = mergeBurst(frames.map { Direct(it) }, metaWb, 1, native, listOf(1f, 6f, 6f).map { FrameLight(it, m.noiseS, m.noiseO) }).image.data
            fun shown(x: Int, y: Int) = FloatArray(4) { out[(y + it / 2) * w + x + it % 2] * wb[it] }
            var holes = 0
            var tinted = 0
            var ghosts = 0
            for (y in 40 until 144 step 2) for (x in 40 until 220 step 2) {
                val c = shown(x, y)
                // in front of the wall nothing may be darker than what blew out the long frames, one sixth of the short one's range
                if (x !in 126..181 || y !in 56..135) {
                    if (c.min() < 0.15f) holes++
                    if (c.max() > 1.35f * c.min()) tinted++
                }
                if (x in 134..173 && y in 64..127 && c.max() > 0.05f) ghosts++
            }
            assertEquals("native $native: holes, tinted, ghosts", listOf(0, 0, 0), listOf(holes, tinted, ghosts))
        }
    }

    /** Bright panes with bars between them, [soft] pixels from dark to bright, seen by a camera that has moved by ([dx], [dy]). */
    private fun panes(soft: Float, dx: Float, dy: Float) = { x: Int, y: Int -> pane(soft, x + dx, y + dy) }

    private fun pane(soft: Float, across: Float, down: Float): Float {
        fun rise(v: Float) = (v / soft + 0.5f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        fun beside(v: Float, size: Float) = ((v % size + size) % size).let { minOf(it, size - it) }
        val open = rise(beside(across + 0.06f * down, 88f) - 8f - soft / 2f) * rise(beside(down - 0.05f * across, 70f) - 7f - soft / 2f)
        return 0.04f + 0.015f * sin(across / 5f) * sin(down / 7f) + (3f - 0.04f) * open
    }

    /** The largest step between the result and the truth, as a share, averaged over strips along the edges so that noise does not count. */
    private fun worstStrip(out: MergedRaw, truth: (Int, Int) -> Float): Float {
        var worst = 0f
        for (x in 16 until w - 16) for (top in 16 until h - 32 step 16) {
            var a = 0f
            var b = 0f
            for (y in top until top + 16) {
                a += out.image.data[y * w + x]
                b += minOf(truth(x, y) / 4f, 1f)
            }
            worst = maxOf(worst, abs(a / b - 1f))
        }
        return worst
    }

    @Test fun noOutlineWhereTheShortFrameTakesOver() {
        val truth = panes(24f, 0f, 0f)
        for (native in listOf(false, true)) for ((dx, dy) in listOf(3f to -2f, 5f to 1f, 9.4f to 6.7f, -2.6f to 3.3f)) {
            val out = merge(listOf(frame(0.25f, 1, panes(24f, dx, dy)), frame(1f, 2, truth), frame(1f, 3, panes(24f, 1.4f, 0.7f))), listOf(1f, 4f, 4f), native)
            val worst = worstStrip(out, truth)
            assertTrue("native $native, moved $dx,$dy: $worst", worst < 0.07f)
        }
    }

    @Test fun sharpEdgesBeforeABrightSkyStayInPlace() {
        val truth = panes(1.6f, 0f, 0f)
        for (native in listOf(false, true)) for ((dx, dy) in listOf(3f to -2f, 5f to 1f, 9.4f to 6.7f, -2.6f to 3.3f)) {
            val out = merge(listOf(frame(0.25f, 1, panes(1.6f, dx, dy)), frame(1f, 2, truth), frame(1f, 3, panes(1.6f, 1.4f, 0.7f))), listOf(1f, 4f, 4f), native)
            // more than twice too bright or too dark counts as wrong
            var wrong = 0
            for (y in 16 until h - 16) for (x in 16 until w - 16) {
                val t = truth(x, y) / 4f
                if (out.image.data[y * w + x] !in t / 2f - 0.01f..2f * t + 0.01f) wrong++
            }
            assertTrue("native $native, moved $dx,$dy: $wrong", wrong < 20)
        }
    }

    /** A window as a shaking hand records it: every frame is smeared along its own way of ([sx], [sy]) pixels. */
    private fun shaken(dx: Float, dy: Float, sx: Float, sy: Float, scene: (Float, Float) -> Float): (Int, Int) -> Float = { x, y ->
        (-3..3).sumOf { scene(x + dx + sx * it / 6f, y + dy + sy * it / 6f).toDouble() }.toFloat() / 7f
    }

    private val shakes = listOf(floatArrayOf(6f, 2f, -4f, 9f), floatArrayOf(1f, 1f, 9f, 0f), floatArrayOf(8f, -3f, 1f, 1f), floatArrayOf(0f, 7f, 7f, 0f))

    /** The short frame and two long ones, of white light, as the sensor sees that: red and blue fill up later than green. */
    private fun shakenBurst(shake: FloatArray, wb: FloatArray, scene: (Float, Float) -> Float): List<ArrayRaw> {
        fun seen(of: (Int, Int) -> Float) = { x: Int, y: Int -> of(x, y) / wb[(y and 1) * 2 + (x and 1)] }
        return listOf(
            frame(0.25f, 1, seen(shaken(5f, 1f, shake[0], shake[1], scene))), frame(1f, 2, seen(shaken(0f, 0f, shake[2], shake[3], scene))),
            frame(1f, 3, seen(shaken(1.4f, 0.7f, shake[1], shake[0], scene))),
        )
    }

    @Test fun aShakingHandPaintsNoColorsAlongAWindow() {
        val wb = floatArrayOf(2f, 1f, 1f, 1.7f)
        val lit = meta(gains = wb).copy(noiseS = m.noiseS, noiseO = m.noiseO)
        for (native in listOf(false, true)) for (shake in shakes) {
            val out = mergeBurst(shakenBurst(shake, wb) { x, y -> pane(1.6f, x, y) }.map { Direct(it) }, lit, 1, native, listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) })
            val picture = develop(out, lit, DevelopParams(4f), native)
            var tinted = 0
            for (y in 16 until h - 16) for (x in 16 until w - 16) if (picture.rgb(x, y).let { it.max() - it.min() } > 0.12f) tinted++
            assertTrue("native $native, shaken ${shake.toList()}: $tinted", tinted < 60)
        }
    }

    private val pale = RawMeta(Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(2.12f, 1f, 1f, 1.53f), floatArrayOf(1.63f, -0.68f, 0.05f, -0.19f, 1.15f, 0.04f, 0.12f, -1.14f, 2.02f), null, m.noiseS, m.noiseO)

    /** Pale and orange things in [bright] light, as a camera sees them that moves by ([sx], [sy]) pixels during the frame. */
    private fun swung(bright: Float, dx: Float, dy: Float, sx: Float, sy: Float): (Int, Int) -> Float {
        // red, green and blue of white light, an orange cloth, a pale blue pane, a pale pink wall and dark wood
        val colors = listOf(floatArrayOf(1f, 1f, 1f), floatArrayOf(0.8f, 0.45f, 0.3f), floatArrayOf(0.7f, 1f, 1.05f), floatArrayOf(1f, 0.85f, 0.95f), floatArrayOf(0.1f, 0.08f, 0.07f))
        return { x, y ->
            val k = pale.cfa.channel(x, y)
            (0..12).sumOf {
                val ax = x + dx + sx * it / 12f
                val px = floor((ax + 600f) / 27f).toInt()
                val py = floor((y + dy + sy * it / 12f + 600f + 0.2f * ax) / 21f).toInt()
                (bright * colors[(px * 7 + py * 5 + px * py) % 5][k]).toDouble()
            }.toFloat() / 13f / pale.wbGains[pale.cfa.plane(x, y)]
        }
    }

    private fun mergedSwing(frames: List<(Int, Int) -> Float>, native: Boolean) = develop(
        mergeBurst(frames.mapIndexed { i, f -> Direct(frame(if (i == 0) 0.25f else 1f, 1L + i, f)) }, pale, 1, native, listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) }),
        pale, DevelopParams(4f, 0.35f, 0.6f), native,
    )

    /**
     * The camera swings far during every frame. The dark frame then shows another color where the reference is partly blown out, and mixing
     * both came out as glowing green, yellow or pink.
     */
    @Test fun aSwingingCameraPaintsNoGlowingBlotches() {
        for (native in listOf(false, true)) {
            val glowing = swings.sumOf { (bright, a) ->
                val p = mergedSwing(listOf(swung(bright, 9f, -7f, a[0], a[1]), swung(bright, 0f, 0f, a[2], a[3]), swung(bright, 5f, 12f, a[2], a[3])), native)
                // nothing in the scene is green, pink or yellow
                (0 until w * h).count { i -> p.rgb(i % w, i / w).let { (r, g, b) -> g - maxOf(r, b) > 0.15f || minOf(r, b) - g > 0.15f || minOf(r, g) - b > 0.4f } }
            }
            // 382 before
            assertTrue("native $native: $glowing", glowing < 200)
        }
    }

    /** Both ways of merging have to mend alike, after a swing and with a hand that is nearly still. */
    @Test fun bothWaysMendASwingAlike() {
        for ((bright, all) in swings) for (much in listOf(1f, 0.3f)) {
            val a = all.map { it * much }
            val frames = listOf(swung(bright, 9f * much, -7f * much, a[0], a[1]), swung(bright, 0f, 0f, a[2], a[3]), swung(bright, 5f, 12f, a[2], a[3])).mapIndexed { i, f -> Direct(frame(if (i == 0) 0.25f else 1f, 1L + i, f)) }
            val (k, c) = listOf(false, true).map { mergeBurst(frames, pale, 1, it, listOf(1f, 4f, 4f).map { l -> FrameLight(l, m.noiseS, m.noiseO) }).image.data }
            // where two choices are equally good, rounding decides in a few places
            val apart = k.indices.count { abs(k[it] - c[it]) > 0.001f }
            assertTrue("light $bright, swing x$much: $apart pixels differ", apart < 25)
        }
    }

    /**
     * Someone walks past a window that is just full, with a steady hand. Beside them the dark frame shows another place or nothing at all, and that
     * must not land on the window. What is wrong there already without looking at swings is the limit.
     */
    @Test fun whoWalksPastAWindowPutsNoWallOnIt() {
        fun scene(light: Float, at: Int) = { x: Int, y: Int ->
            val v = if (x in at until at + 46 && y > 50) 0.05f else if (x < 96) 0.25f + 0.2f * ((x / 7 + y / 9) % 2) + 0.1f * ((x / 3 + y / 5) % 3) else light
            v / pale.wbGains[pale.cfa.plane(x, y)]
        }
        val limits = listOf(Triple(1.1f, 12, 30), Triple(1.1f, 40, 260), Triple(1.1f, 60, 2030), Triple(1.4f, 40, 1680), Triple(1.4f, 60, 3750), Triple(1.05f, -70, 70), Triple(1.05f, 50, 340))
        for ((light, moved, most) in limits) for (native in listOf(false, true)) {
            val frames = listOf(frame(0.25f, 1, scene(light, 150 - moved)), frame(1f, 2, scene(light, 150)), frame(1f, 3, scene(light, 153)))
            val out = mergeBurst(frames.map { Direct(it) }, pale, 1, native, listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) }).image.data
            val wrong = (0 until w * h).count { i ->
                val (x, y) = i % w to i / w
                x >= 100 && x !in 145 until 200 && y in 4 until h - 4 && abs(out[i] * 4f - scene(light, 150)(x, y)) > 0.06f
            }
            assertTrue("light $light, moved $moved, native $native: $wrong", wrong <= most)
        }
    }

    /** With a steady hand the frames only disagree at edges, by a pixel. Taking the dark frame there draws outlines. */
    @Test fun aSteadyHandKeepsColoredEdgesClean() {
        for (native in listOf(false, true)) {
            val off = swings.sumOf { (bright, all) ->
                val a = all.map { it * 0.03f }
                val p = mergedSwing(listOf(swung(bright, 3f, -2f, a[0], a[1]), swung(bright, 0f, 0f, a[2], a[3]), swung(bright, 5f, 12f, a[2], a[3])), native)
                val view = swung(bright, 0f, 0f, a[2], a[3])
                val truth = develop(MergedRaw(com.xlab.core.raw.BayerImage(w, h, FloatArray(w * h) { minOf(1f, view(it % w, it / w) * 0.25f) }), 5f), pale, DevelopParams(4f, 0.35f, 0.6f), native)
                (0 until w * h).count { i -> (0..2).maxOf { abs(p.rgb(i % w, i / w)[it] - truth.rgb(i % w, i / w)[it]) } > 0.1f }
            }
            // 4405 when edges do not count
            assertTrue("native $native: $off", off < 4200)
        }
    }

    private val swings = listOf(
        1.54f to floatArrayOf(3f, -12f, -17f, -36f), 1.87f to floatArrayOf(5f, -9f, 19f, -34f), 1.88f to floatArrayOf(8f, -17f, -30f, -35f), 1.57f to floatArrayOf(-19f, -18f, 33f, -23f),
        1.02f to floatArrayOf(-4f, 15f, -29f, 31f), 2.31f to floatArrayOf(10f, -1f, 31f, -15f),
    )

    /** A thin bar drowns in the light around it when the long frames shake. The short frame still has it. */
    @Test fun thinBarsBeforeABrightSkyAreNotEatenUp() {
        val wall = texture(300, 240).data
        val scene = { x: Float, y: Float ->
            val bar = (y - 0.08f * x + 400f) % 40f
            if (x < 40f || x > 216f) 0.05f + 0.3f * wall[(y.toInt() + 20) * 300 + x.toInt() + 20] else if (bar < 5f) 0.3f else 6f
        }
        for (native in listOf(false, true)) {
            val out = merge(shakenBurst(floatArrayOf(2f, 1f, 1f, 9f), FloatArray(4) { 1f }, scene), listOf(1f, 4f, 4f), native).image.data
            var eaten = 0
            var all = 0
            for (x in 56 until 200) for (y in 20 until h - 20) {
                val bar = (y - 0.08f * x + 400f) % 40f
                if (bar !in 2f..3f) continue
                all++
                if ((-1..1).minOf { out[(y + it) * w + x] } > 0.7f) eaten++
            }
            assertTrue("native $native: $eaten of $all", eaten < all / 10)
        }
    }

    /** A white lamp that lies elsewhere in the short frame than what is around it. Each color chosen on its own drew a yellow ring round it. */
    @Test fun aLampKeepsItsColorAllTheWayToItsEdge() {
        val phone = RawMeta(Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(2.17f, 1f, 1f, 1.73f), floatArrayOf(1.63f, -0.68f, 0.05f, -0.19f, 1.15f, 0.04f, 0.12f, -1.14f, 2.02f), null, m.noiseS, m.noiseO)
        for (soft in listOf(2f, 6f)) for (moved in listOf(5f, -4f)) {
            fun scene(dx: Float) = { x: Int, y: Int ->
                val out = hypot(x + dx - 128f, y - 96f) - 40f
                (0.08f + 0.04f * ((x / 6 + y / 9) % 2) + 0.15f * exp(-maxOf(out, 0f) / 30f) + 6f / (1f + exp(out / soft * 2f))) / phone.wbGains[phone.cfa.plane(x, y)]
            }
            val frames = listOf(frame(1f, 1, scene(moved)), frame(4f, 2, scene(0f)), frame(4f, 3, scene(1f)))
            for (native in listOf(false, true)) {
                val merged = mergeBurst(frames.map { Direct(it) }, phone, 1, native, listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) })
                val picture = develop(merged, phone, DevelopParams(4f, 0.35f, 0.6f), native)
                val colored = (0 until w * h).count { i -> picture.rgb(i % w, i / w).let { it.max() - it.min() > 0.2f } }
                // 246 to 327 before. What is left at a sharp edge lies where three of four pixels are blown out
                assertTrue("soft $soft, moved $moved, native $native: $colored colored pixels", colored < if (soft > 4f) 10 else 90)
            }
        }
    }

    /** Light behind something dark: 1 where the dark covers everything, 0 where it leaves all light through, softened by a lens. */
    private fun hair(x: Float, y: Float): Float {
        var open = 1f
        for (n in 0 until 14) {
            val lean = ((n * 5) % 7 - 3) * 0.17f
            val away = abs(x - (30f + n * 14f + lean * y)) / sqrt(1f + lean * lean)
            open *= 1f - 1f / (1f + exp((away - 0.8f - (n % 4) * 0.4f) / 0.45f))
        }
        return 1f - open
    }

    private fun net(x: Float, y: Float): Float {
        val u = ((x + 3f * kotlin.math.floor(y / 9f)) % 7f + 7f) % 7f - 3.5f
        val v = (y % 9f + 9f) % 9f - 4.5f
        return 1f - 1f / (1f + exp((hypot(u / 1.1f, v / 2.2f) - 1f) * 3f))
    }

    @Test fun thinThingsBeforeABrightWindowTakeNoColor() {
        val phone = RawMeta(Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(2.17f, 1f, 1f, 1.73f), floatArrayOf(1.63f, -0.68f, 0.05f, -0.19f, 1.15f, 0.04f, 0.12f, -1.14f, 2.02f), null, m.noiseS, m.noiseO)
        for ((name, cover) in listOf<Pair<String, (Float, Float) -> Float>>("hair" to ::hair, "net" to ::net)) for (window in listOf(0.5f, 1.2f, 3f, 8f)) {
            fun scene(dx: Float, dy: Float) = { x: Int, y: Int -> cover(x + dx, y + dy).let { it * 0.03f + (1f - it) * window } / phone.wbGains[phone.cfa.plane(x, y)] }
            val frames = listOf(frame(1f, 1, scene(0f, 0f)), frame(4f, 2, scene(0.4f, -0.3f)), frame(4f, 3, scene(-1.6f, 0.7f)))
            for (native in listOf(false, true)) {
                val merged = mergeBurst(frames.map { Direct(it) }, phone, 1, native, listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) })
                val picture = develop(merged, phone, DevelopParams(4f, 0.35f, 0.6f), native)
                val colored = (0 until w * h).count { i -> picture.rgb(i % w, i / w).let { it.max() - it.min() > 0.16f } }
                // up to 4075 for hair and 29471 for the net before
                assertTrue("$name before a window of $window, native $native: $colored colored pixels", colored < 700)
            }
        }
    }

    @Test fun colorsBesideABrightWindowStay() {
        // an orange door and green leaves before a white window, dark branches before a blue sky
        val phone = RawMeta(Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(2f, 1f, 1f, 1.7f), floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), null, m.noiseS, m.noiseO)
        val door = floatArrayOf(0.12f, 0.045f, 0.045f, 0.02f)
        val leaves = floatArrayOf(0.05f, 0.1f, 0.1f, 0.03f)
        val sky = floatArrayOf(0.1f, 0.16f, 0.16f, 0.3f)
        val scene = { x: Int, y: Int ->
            val k = phone.cfa.plane(x, y)
            when {
                x < 60 -> door[k]
                x in 100 until 130 -> leaves[k]
                x < 170 -> 1.2f
                (x - 170) % 12 < 3 -> 0.01f
                else -> sky[k]
            } / phone.wbGains[k]
        }
        for (native in listOf(false, true)) {
            val p = develop(MergedRaw(com.xlab.core.raw.BayerImage(w, h, FloatArray(w * h) { minOf(1f, scene(it % w, it / w)) }), 3f), phone, DevelopParams(4f, 0.35f, 0.6f), native)
            fun of(x: Int) = p.rgb(x, 96)
            for (x in listOf(30, 52)) assertTrue("native $native door at $x: ${of(x).toList()}", of(x)[0] > of(x)[2] + 0.3f)
            for (x in listOf(108, 115)) assertTrue("native $native leaves at $x: ${of(x).toList()}", of(x)[1] > of(x)[2] + 0.2f)
            for (x in listOf(178, 190, 202)) assertTrue("native $native sky at $x: ${of(x).toList()}", of(x)[2] > of(x)[0] + 0.15f)
        }
    }

    @Test fun nativeMatches() {
        val scene = { x: Int, y: Int -> 0.02f + 0.3f * ((x / 20 + y / 14) % 3) + if ((x / 40 + y / 40) % 5 == 0) 1.8f else 0f }
        val frames = List(4) { n -> frame(if (n == 0) 0.25f else 1f, 5L + n) { x, y -> scene(x + 2 * n + 60, y + 2 * (n % 2) + 60) } }
        for (r in listOf(null, 0, 2)) {
            val a = merge(frames, listOf(1f, 4f, 4f, 4f), false, r)
            val b = merge(frames, listOf(1f, 4f, 4f, 4f), true, r)
            assertTrue("reference $r", a.image.data.indices.sumOf { abs(a.image.data[it] - b.image.data[it]).toDouble() } / (w * h) < 1e-4)
            assertTrue("reference $r weights", a.weights!!.indices.count { abs(a.weights!![it] / b.weights!![it] - 1) > 0.02f } < a.weights!!.size / 500)
        }
    }

    @Test fun nativeMatchesAfterAShake() {
        val frames = shakenBurst(shakes[0], floatArrayOf(2f, 1f, 1f, 1.7f)) { x, y -> pane(1.6f, x, y) }
        val (a, b) = listOf(false, true).map { merge(frames, listOf(1f, 4f, 4f), it) }
        assertTrue(a.image.data.indices.sumOf { abs(a.image.data[it] - b.image.data[it]).toDouble() } / (w * h) < 1e-4)
        assertTrue(a.weights!!.indices.count { abs(a.weights!![it] / b.weights!![it] - 1) > 0.02f } < a.weights!!.size / 500)
    }

    @Test fun planKeepsTheMeteredBrightnessAndProtectsHighlights() {
        // the phone's own readings from the test photos
        for ((ns, iso) in listOf(10_000_000L to 53, 2_280_000L to 50, 33_333_333L to 1600, 100_000L to 50, 66_000_000L to 6400)) {
            val p = planBracket(ns, iso, 50, 6400, 100_000L, 3, 2f)
            assertEquals(3, p.size)
            val metered = ns.toDouble() * iso
            assertTrue("$p", p[0].light <= metered / 4 * 1.05 || p[0] == Shot(100_000L, 50))
            for (s in p) {
                assertTrue("$s", s.iso in 50..6400 && s.exposureNs in 100_000L..50_000_000L)
                // longer than metered only while that still freezes movement
                assertTrue("$s", s.exposureNs <= maxOf(ns, 10_000_000L))
            }
            assertTrue("$p", p[1].light >= p[0].light && p[1].light <= metered * 2.05)
        }
    }

    @Test fun daylightFramesTakeTwiceTheLight() {
        val p = planBracket(2_280_000, 50, 50, 6400, 100_000L, 3, 2f)
        assertEquals(Shot(4_560_000, 50), p[1])
        assertEquals(Shot(570_000, 50), p[0])
    }

    @Test fun lampLightKeepsWholeFlickerPeriods() = assertEquals(10_000_000L, planBracket(10_000_000, 400, 50, 6400, 100_000L, 3, 2f)[1].exposureNs)

    @Test fun dimRoomsGetALongerShutter() {
        fun plan(ns: Long, iso: Int) = planBracket(ns, iso, 50, 6400, 100_000L, 5, 2f)
        // far too dark for this sensor: as much light as there is, and no frame wasted on being darker
        assertEquals(List(5) { Shot(50_000_000, 6400) }, plan(69_998_000, 21800))
        assertEquals(List(5) { Shot(50_000_000, 6400) }, plan(60_000_000, 16700))
        // a lamp in the picture: the short frame stays for it, the others get the same light with less gain
        assertEquals(listOf(Shot(33_333_333, 1409)) + List(4) { Shot(50_000_000, 3757) }, plan(33_333_333, 5635))
        // and where there is light enough, movement comes first
        assertEquals(33_333_333L, plan(33_333_333, 3000).last().exposureNs)
        assertEquals(33_333_333L, plan(33_333_333, 4700).last().exposureNs)
        assertEquals(50_000_000L, plan(33_333_333, 4900).last().exposureNs)
        // whole flicker periods, at 50 Hz and at 60 Hz
        assertEquals(0L, plan(69_998_000, 21800)[0].exposureNs % 10_000_000)
        assertEquals(0L, plan(69_998_000, 21800)[0].exposureNs * 120 % 1_000_000_000)
    }

    @Test fun whoHoldsStillInADimRoomGetsTwiceTheLight() {
        fun plan(ns: Long, iso: Int, still: Boolean) = planBracket(ns, iso, 50, 6400, 100_000L, 5, 2f, still = still)
        // as dark as it gets: there is enough light now for a shorter frame that keeps the lamps
        assertEquals(listOf(Shot(33_333_333, 6400)) + List(4) { Shot(100_000_000, 6400) }, plan(69_998_000, 16700, true))
        // a little lighter: the same light with less gain
        assertEquals(Shot(100_000_000, 1878), plan(33_333_333, 5635, true).last())
        // where there is light enough holding still changes nothing
        for ((ns, iso) in listOf(33_333_333L to 3000, 10_000_000L to 100)) assertEquals(plan(ns, iso, false), plan(ns, iso, true))
    }

    @Test fun peopleGetAShorterShutter() {
        fun plan(ns: Long, iso: Int, person: Boolean) =
            planBracket(ns, iso, 50, 6400, 100_000L, 5, 2f, longest = if (person) shutterForPeople(ns.toDouble() * iso, 6400) else null)
        // a room by day: the same light from more gain, in the short frame too
        assertEquals(listOf(Shot(20_000_000, 1041)) + List(4) { Shot(20_000_000, 4166) }, plan(39_997_000, 2083, true))
        // the sensor is at its limit, which costs a fifth of the light at most
        assertEquals(Shot(20_000_000, 6400), plan(39_997_000, 3900, true).last())
        // darker, where 1/50 s would lose too much
        assertEquals(Shot(33_333_333, 6400), plan(39_997_000, 6000, true).last())
        // by lamplight nothing changes, and nothing where the shutter is short already
        for ((ns, iso) in listOf(69_998_000L to 16700, 39_997_000L to 7600, 20_000_000L to 700, 10_000_000L to 400, 2_280_000L to 50)) {
            assertEquals("$ns ns, ISO $iso", plan(ns, iso, false), plan(ns, iso, true))
        }
    }

    @Test fun theShutterForPeopleKeepsWholeFlickersOfALamp() {
        assertEquals(20_000_000L, shutterForPeople(20e-3 * 1e9 * 6400, 6400))
        // a sensor with less gain needs more time
        assertEquals(33_333_333L, shutterForPeople(20e-3 * 1e9 * 6400, 4000))
        assertEquals(null, shutterForPeople(20e-3 * 1e9 * 6400, 1600))
    }

    @Test fun lightsComeFromWhatTheCameraReports() {
        val l = frameLights(listOf(Shot(1_000_000, 50), Shot(4_000_000, 50), Shot(4_000_000, 100))) { i -> i + 1f to i + 2f }
        assertEquals(listOf(FrameLight(1f, 1f, 2f), FrameLight(4f, 2f, 3f), FrameLight(8f, 3f, 4f)), l)
    }

    /** Around a lamp of another color than daylight the frames have to agree on the tint, which Kotlin and C++ work out alike. */
    @Test fun aTintedLampMergesAlikeInBothLanguages() {
        val wb = floatArrayOf(2f, 1f, 1f, 1.7f)
        val lit = meta(gains = wb).copy(noiseS = m.noiseS, noiseO = m.noiseO)
        val warm = floatArrayOf(1.5f, 1f, 1f, 0.45f)
        // several lamps of different softness over a room, seen from a hand that moves between the frames
        fun scene(dx: Float, dy: Float) = { x: Int, y: Int ->
            var v = 0.05f + 0.03f * sin((x + dx) / 7f) * sin((y + dy) / 9f)
            for (k in 0 until 6) {
                val d = hypot(x + dx - 40f - 45f * k, y + dy - 50f - 25f * (k % 3))
                v += (1.5f + k) * (1f - (d - 9f) / (2f + 2f * k)).coerceIn(0f, 1f)
            }
            val p = (y and 1) * 2 + (x and 1)
            v * warm[p] / wb[p]
        }
        val frames = listOf(frame(0.25f, 1, scene(2.6f, -1.4f)), frame(1f, 2, scene(0f, 0f)), frame(1f, 3, scene(-1.2f, 0.8f))).map { Direct(it) }
        val (a, b) = listOf(false, true).map { native -> mergeBurst(frames, lit, 1, native, listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) }) }
        val apart = a.image.data.indices.map { abs(a.image.data[it] - b.image.data[it]) }
        println("tinted lamps: average difference ${apart.average()}, largest ${apart.max()}")
        assertTrue("${apart.average()}", apart.average() < 1e-6)
        assertTrue("${apart.max()}", apart.max() < 1e-3f)
    }

    /** A zoomed photo is cut before the merge, which must not change what is in it. */
    @Test fun aCutBurstMergesLikeTheMiddleOfTheWholeOne() {
        val scene = { x: Int, y: Int -> 0.1f + 0.12f * (sin(x * 0.21f) * sin(y * 0.17f + x * 0.03f) + 1f) }
        val frames = List(3) { n -> Direct(frame(if (n == 0) 0.25f else 1f, 5L + n) { x, y -> scene(x + 2 * n, y - 2 * n) }) }
        val light = listOf(1f, 4f, 4f).map { FrameLight(it, m.noiseS, m.noiseO) }
        val c = zoomCrop(w, h, 1.4f)
        for (native in listOf(false, true)) {
            val whole = mergeBurst(frames, m, 1, native, light).image.data
            val cut = mergeBurst(frames.map { it.part(c) }, m, 1, native, light).image
            assertEquals(c.width to c.height, cut.width to cut.height)
            var off = 0.0
            var all = 0.0
            for (y in 0 until c.height) for (x in 0 until c.width) {
                val v = whole[(y + c.y) * w + x + c.x]
                off += abs(v - cut.data[y * c.width + x])
                all += v
            }
            println("cut burst, native $native: ${100 * off / all} % off")
            assertTrue("native $native", off < 0.005 * all)
        }
    }

    /** A room with a pattern on its wall and a window with a view five stops brighter, as shares of what a metered frame can hold. */
    private fun room(window: Float) = { x: Int, y: Int ->
        if (x in 150..221 && y in 40..129) window * (1f + 0.3f * sin(x / 5f) * sin(y / 6f)) else 0.12f + 0.06f * ((x / 10 + y / 10) % 2)
    }

    private fun shown(window: Float, darkest: Float, seed: Long = 1): FloatArray {
        val ratio = 1f / darkest
        val frames = listOf(frame(darkest, seed, room(window))) + List(3) { frame(1f, seed + 1 + it, room(window)) }
        val merged = merge(frames, listOf(1f, ratio, ratio, ratio), true)
        val p = develop(merged, m, DevelopParams(ratio, 0.5f, auto = 0.25f), native = true)
        return FloatArray(w * h) { p.rgb(it % w, it / w)[1] * 255 }
    }

    private fun FloatArray.over(xs: IntRange, ys: IntRange) = ys.flatMap { y -> xs.map { this[y * w + it] } }

    @Test fun theDarkerFrameShowsWhatIsOutsideTheWindow() {
        val usual = shown(5.6f, 1 / 5.66f)
        val saved = shown(5.6f, 1 / 22.6f)
        val room = 10..130 to 10..180
        val before = usual.over(room.first, room.second).average()
        val after = saved.over(room.first, room.second).average()
        val view = saved.over(156..215, 46..123)
        val old = usual.over(156..215, 46..123)
        fun white(a: List<Float>) = a.count { it > 254.5f } / a.size.toFloat()
        println("room $before -> $after, view ${old.average()} -> ${view.average()}, plain white ${white(old)} -> ${white(view)}")
        assertEquals(before, after, 5.0)
        assertTrue("view ${view.average()}", view.average() in 200.0..245.0)
        assertTrue("plain white ${white(old)} -> ${white(view)}", white(view) < 0.1f * white(old))
        // the same scene twice differs by its noise alone
        val again = shown(5.6f, 1 / 22.6f, 50).over(156..215, 46..123)
        assertTrue(fullShare(frame(1 / 22.6f, 5, room(5.6f)), m) < 0.005f)
        val noise = sqrt(view.indices.sumOf { ((view[it] - again[it]) * (view[it] - again[it])).toDouble() } / view.size / 2) / view.average()
        println("noise in the view $noise")
        assertTrue("noise $noise", noise < 0.03)
    }

    /** A pale wall over a dark floor and a window [size] points high, with a white sky above and roofs below. */
    private fun roomBelowASky(size: Int) = { x: Int, y: Int ->
        when {
            x in 150 until 150 + size * 5 / 4 && y in 20 until 20 + size -> if (y < 20 + size * 3 / 4) 60f else if ((x / 3 + y / 3) % 2 == 0) 9f else 4f
            y > 150 -> 0.05f
            x < 50 -> 0.05f
            else -> 0.4f
        }
    }

    /** Which of the two dark frames is used depends on a few points of sky. The room must not. */
    @Test fun theRoomLooksTheSameWhicheverDarkFrameIsUsed() {
        // 2, 4.5 and 10 % of the picture
        for (size in listOf(28, 42, 63)) for (native in listOf(false, true)) {
            fun shown(darkest: Float): PackedImage {
                val ratio = 1f / darkest
                val merged = merge(listOf(frame(darkest, 1, roomBelowASky(size))) + List(3) { frame(1f, 2L + it, roomBelowASky(size)) }, listOf(1f, ratio, ratio, ratio), native)
                return develop(merged, m, DevelopParams(ratio, 0.5f, auto = 0.8f, counted = 5.66f / ratio), native)
            }
            fun PackedImage.at(xs: IntRange, ys: IntRange) = ys.flatMap { y -> xs.map { rgb(it, y)[1] * 255 } }.average()
            val (short, spare) = listOf(1 / 5.66f, 1 / 22.6f).map(::shown)
            val places = mapOf("wall" to (70..130 to 40..130), "corner" to (5..40 to 40..130), "floor" to (20..230 to 160..185))
            val seen = places.mapValues { (_, at) -> short.at(at.first, at.second) to spare.at(at.first, at.second) }
            val roofs = (150 + 3..150 + size) to (20 + size * 3 / 4 + 2..20 + size - 2)
            println("ROOM native $native window $size: $seen, roofs ${short.at(roofs.first, roofs.second)} -> ${spare.at(roofs.first, roofs.second)}")
            for ((name, v) in seen) assertEquals("native $native window $size: $name", v.first, v.second, 5.0)
            assertTrue("native $native window $size: roofs", spare.at(roofs.first, roofs.second) < short.at(roofs.first, roofs.second) - 5)
        }
    }

    @Test fun theDarkerFrameIsOnlyUsedWhereItHelps() {
        fun share(window: Float, light: Float) = fullShare(frame(light, 3, room(window)), m)
        // 72 by 90 pixels of the picture
        assertEquals(0.132f, share(50f, 1 / 5.66f), 0.01f)
        assertTrue(needsDarker(share(5.6f, 1 / 5.66f), share(5.6f, 1 / 22.6f)))
        // the short frame shows it all
        assertEquals(false, needsDarker(share(2f, 1 / 5.66f), share(2f, 1 / 22.6f)))
        // the sun is too bright for either
        assertEquals(false, needsDarker(share(200f, 1 / 5.66f), share(200f, 1 / 22.6f)))
        // up to 0.9 of what the sensor can take is bright, but not too bright
        assertEquals(0f, share(4f, 1 / 5.66f), 0.001f)
    }

    /** Most windows show the sun or a white sky above, which nothing holds, and roofs and walls below, which are worth holding. */
    @Test fun aWindowIsWorthADarkerFrameEvenIfItsSkyStaysWhite() {
        // measured in rooms with such a window
        for ((spare, short) in listOf(0.0159f to 0.0209f, 0.0182f to 0.0218f, 0.0152f to 0.0189f, 0.0122f to 0.0170f)) assertTrue("$spare of $short", needsDarker(short, spare))
        // too little is saved for the noise it costs
        assertEquals(false, needsDarker(0.0218f, 0.0210f))
        assertEquals(false, needsDarker(0.004f, 0f))
        assertEquals(false, needsDarker(0.13f, 0.127f))
    }

    /** What it costs: things as bright as white paper outside are then taken from a frame with a quarter of the light. */
    @Test fun aDarkerFrameLeavesHardlyAnyNoiseInWhatBothCanHold() {
        for (window in listOf(1.5f, 3f)) for (darkest in listOf(1 / 5.66f, 1 / 22.6f)) {
            val (a, b) = listOf(1L, 50L).map { shown(window, darkest, it).over(156..215, 46..123) }
            val noise = sqrt(a.indices.sumOf { ((a[it] - b[it]) * (a[it] - b[it])).toDouble() } / a.size / 2) / a.average()
            println("SPARE window $window, darkest $darkest: noise $noise")
            assertTrue("window $window, darkest $darkest: $noise", noise < 0.03)
        }
    }

    @Test fun aSpareDarkerFrameIsPlannedWhenTheSensorCanTakeIt() {
        val plan = planBracket(10_000_000, 167, 50, 6400, 100_000L, 4, 2.5f, spare = 2f)
        val usual = planBracket(10_000_000, 167, 50, 6400, 100_000L, 4, 2.5f)
        assertEquals(usual, plan.drop(1))
        assertEquals(4.0, usual[0].light / plan[0].light, 0.05)
        // already as short as the sensor goes
        assertEquals(4, planBracket(600_000, 50, 50, 6400, 100_000L, 4, 2.5f, spare = 2f).size)
    }

    @Test fun oneOfTheTwoDarkFramesIsLeftOut() {
        // spare, short, and three long ones
        val lights = listOf(1.0, 4.0, 22.6, 22.6, 22.6)
        assertEquals(1, leftOut(lights) { if (it == 1) 0.1f else 0f })
        assertEquals(0, leftOut(lights) { 0f })
        // the spare got lost on the way, so the short one must stay whatever the long ones look like
        assertEquals(null, leftOut(lights.drop(1)) { if (it == 0) 0.1f else 0.5f })
        assertEquals(null, leftOut(listOf(1.0, 4.0)) { 0f })
    }
}
