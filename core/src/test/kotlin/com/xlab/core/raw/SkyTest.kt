package com.xlab.core.raw

import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A night outside, the phone held upright, so the sky is at the left of what the sensor sees. */
class SkyTest {
    private val w = 768
    private val h = 512
    private val noise = noiseFor(6400, 0f, 0f)
    private val m = RawMeta(
        Cfa.GRBG, FloatArray(4) { 64f }, 1023f, floatArrayOf(1.4f, 1f, 1f, 2.6f), floatArrayOf(1.46f, -0.56f, 0.1f, -0.36f, 1.12f, 0.24f, -0.04f, -1.45f, 2.49f),
        null, noise.first, noise.second,
    )
    private val night = DevelopParams(7f, 0.35f, 0.6f, auto = 0.5f, dim = 1f, measured = 1792f, rotation = 90)

    /** Sky with a star and a dark mast, then a dark tree and a lit wall with fine stripes. [sky] is how much light the sky has. */
    private fun outside(sky: Float): (Int, Int) -> Float = { x, y ->
        when {
            x < 400 && y in 300..303 && x > 120 -> sky * 0.4f
            x in 200..202 && y in 100..102 -> sky * 12f
            x < 400 -> sky
            x < 520 -> 0.003f + 0.004f * ((x / 9 + y / 7) % 3)
            else -> 0.05f + 0.012f * (y / 3 % 2)
        }
    }

    private fun shot(w: Int = this.w, h: Int = this.h, scene: (Int, Int) -> Float): MergedRaw {
        val random = java.util.Random(5)
        return MergedRaw(BayerImage(w, h, FloatArray(w * h) {
            val v = scene(it % w, it / w) / m.wbGains[m.cfa.plane(it % w, it / w)]
            v + random.nextGaussian().toFloat() * sqrt((noise.first * v + noise.second) / 8f)
        }), 8f)
    }

    private fun PackedImage.green(x: Int, y: Int) = rgb(x, y)[1] * 255f

    private fun PackedImage.level(xs: IntRange, ys: IntRange) = ys.sumOf { y -> xs.sumOf { x -> green(x, y).toDouble() } } / (xs.count() * ys.count())

    private fun PackedImage.grain(xs: IntRange, ys: IntRange): Double {
        val middle = level(xs, ys)
        return sqrt(ys.sumOf { y -> xs.sumOf { x -> (green(x, y) - middle).let { it * it } } } / (xs.count() * ys.count()))
    }

    /** By how many of 1023 levels two pictures differ at most, in columns [from] on. */
    private fun apart(a: PackedImage, b: PackedImage, from: Int = 0) = a.data.indices.filter { it % w >= from }.maxOf { i -> listOf(0, 10, 20).maxOf { abs((a.data[i] shr it and 1023) - (b.data[i] shr it and 1023)) } }

    /** Equal but for rounding: the compiler may add up in another order. */
    private fun same(native: Boolean, a: PackedImage, b: PackedImage, from: Int = 0) = assertTrue("native $native: ${apart(a, b, from)}", apart(a, b, from) <= if (native) 1 else 0)

    private fun both(test: (Boolean) -> Unit) = listOf(false, true).forEach(test)

    private val raw = shot(scene = outside(0.0072f))

    @Test fun aNightSkyComesOutDarkAndCalm() = both { native ->
        val before = develop(raw, m, night.copy(measured = 0f), native)
        val after = develop(raw, m, night, native)
        val sky = 60..180 to 150..270
        val was = before.level(sky.first, sky.second)
        val now = after.level(sky.first, sky.second)
        println("SKY native $native level %.0f to %.0f, grain %.2f to %.2f".format(was, now, before.grain(sky.first, sky.second), after.grain(sky.first, sky.second)))
        assertTrue("native $native: $was", was > 45)
        assertTrue("native $native: $now", now in 22.0..40.0)
        assertTrue("native $native", after.grain(sky.first, sky.second) < 0.35 * before.grain(sky.first, sky.second))
    }

    @Test fun starsAndMastsStayInTheSky() = both { native ->
        val before = develop(raw, m, night.copy(measured = 0f), native)
        val after = develop(raw, m, night, native)
        // compared with the sky around them, which got darker itself
        fun star(p: PackedImage) = p.green(201, 101) / p.level(150..190, 80..120)
        fun mast(p: PackedImage) = p.level(200..350, 301..302) / p.level(200..350, 325..345)
        println("SKY native $native star ${star(before)} to ${star(after)}, mast ${mast(before)} to ${mast(after)}")
        assertTrue("native $native", star(after) > star(before))
        assertTrue("native $native", mast(after) < mast(before) + 0.05)
    }

    @Test fun whatIsLitStaysAsItWas() = both { native ->
        val before = develop(raw, m, night.copy(measured = 0f), native)
        val after = develop(raw, m, night, native)
        same(native, before, after, 540)
    }

    @Test fun theMeasuredExposureIsInSecondsTimesIso() = assertEquals(1792f, measuredFor(70_000_000, 25600), 0.1f)

    /** As even and at the same place, but a wall by lamplight has ten times as much light as a night sky. */
    @Test fun aWallIsNoSky() = both { native ->
        val wall = shot(scene = outside(0.06f))
        same(native, develop(wall, m, night.copy(measured = 0f), native), develop(wall, m, night, native))
    }

    @Test fun theDarkGroundIsNoSky() = both { native ->
        val upsideDown = night.copy(rotation = 270)
        same(native, develop(raw, m, upsideDown.copy(measured = 0f), native), develop(raw, m, upsideDown, native))
    }

    @Test fun theSkyIsUpHoweverThePhoneIsHeld() = both { native ->
        for ((rotation, turn) in listOf<Pair<Int, (Int, Int) -> Pair<Int, Int>>>(0 to { x, y -> y to x }, 180 to { x, y -> h - 1 - y to x }, 270 to { x, y -> w - 1 - x to y })) {
            val turned = shot { x, y -> turn(x, y).let { (a, b) -> outside(0.0072f)(a, b) } }
            val p = night.copy(rotation = rotation)
            fun sky(image: PackedImage) = when (rotation) { 0 -> image.level(150..270, 60..180); 180 -> image.level(150..270, h - 180..h - 60); else -> image.level(w - 180..w - 60, 150..270) }
            val was = sky(develop(turned, m, p.copy(measured = 0f), native))
            val now = sky(develop(turned, m, p, native))
            assertTrue("native $native, $rotation: $was to $now", now < 0.75 * was)
        }
    }

    /** Sky behind a dark mast's arm, which only opens to the rest of it from below, belongs to the sky. */
    @Test fun skyReachesUpBehindAnArm() = both { native ->
        // held level, so up is y = 0. A dark arm from the left edge, with sky under it that is only reached around its end and then upwards
        val scene = shot { x, y -> if (y > 400) 0.05f + 0.012f * (x / 3 % 2) else if (y in 90..150 && x < 520 || x in 460..520 && y in 90..260) 0.0005f else 0.0072f }
        val p = night.copy(rotation = 0)
        fun under(params: DevelopParams) = develop(scene, m, params, native).level(150..400, 190..230)
        val (was, now) = under(p.copy(measured = 0f)) to under(p)
        println("SKY native $native under an arm $was to $now")
        assertTrue("native $native: $was to $now", now < 0.75 * was)
    }

    /** A lamp at the edge spreads light over the sky. The sky must end up dark, not black, and what is black before it must not swallow it. */
    @Test fun aSkyBesideALampDoesNotTurnBlack() = both { native ->
        val lamp = shot { x, y ->
            val away = kotlin.math.hypot(x - 420f, y - 500f)
            if (away < 25) 0.9f else 0.02f * kotlin.math.exp(-away / 60f) + when { x < 400 -> 0.0072f; y < 200 -> 0.0004f; else -> 0.03f }
        }
        val was = develop(lamp, m, night.copy(measured = 0f), native).level(60..180, 100..220)
        val now = develop(lamp, m, night, native).level(60..180, 100..220)
        println("SKY native $native beside a lamp $was to $now")
        assertTrue("native $native: $was to $now", was > 45 && now in 24.0..45.0)
    }

    /** The sky fades softly into a dark tree, which reaches down to someone's hair. Both are even, but darker than the sky, so they stand before it. */
    @Test fun aDarkTreeBeforeTheSkyIsNoSky() = both { native ->
        val tree = shot { x, y -> if (x < 240) 0.0072f else if (y < 200) 0.0072f - 0.005f * minOf(1f, (x - 240) / 320f) else 0.03f }
        val before = develop(tree, m, night.copy(measured = 0f), native)
        val after = develop(tree, m, night, native)
        val sky = after.level(60..180, 100..180) / before.level(60..180, 100..180)
        println("SKY native $native sky times $sky, tree ${before.level(620..760, 20..180)} to ${after.level(620..760, 20..180)}")
        assertTrue("native $native: $sky", sky < 0.7)
        assertEquals("native $native", before.level(620..760, 20..180), after.level(620..760, 20..180), 0.5)
    }

    /** The sky right beside a tree gets as dark as the rest of it, or a light rim stays around the tree. */
    @Test fun noRimStaysAroundATree() = both { native ->
        val after = develop(shot { x, y -> if (x < 300) 0.0072f else 0.05f * (0.5f + (x / 5 + y / 6) % 3) }, m, night, native)
        val open = after.level(60..180, 100..400)
        val beside = after.level(268..288, 100..400)
        println("SKY native $native open $open beside $beside")
        assertTrue("native $native: $open, beside the tree $beside", beside < open * 1.25)
    }

    /** As above, but as wide as a real photo, where brightness is decided for places of 64 pixels and more. */
    @Test fun noHaloBesideADarkTreeInALargePhoto() = both { native ->
        val large = shot(3072, 256) { x, _ -> if (x < 1400) 0.0072f else if (x < 2200) 0.0025f else 0.05f }
        val before = develop(large, m, night.copy(measured = 0f), native)
        val after = develop(large, m, night, native)
        val ys = 40..215
        val open = after.level(600..900, ys)
        val rims = listOf(8..20, 20..40, 40..70, 70..110, 110..160).map { after.level(1400 - it.last..1400 - it.first, ys) }
        val inside = listOf(100..160, 200..260).map { before.level(1400 + it.first..1400 + it.last, ys) - after.level(1400 + it.first..1400 + it.last, ys) }
        println("SKY native $native halo: open $open, beside the tree $rims, tree darker by $inside")
        assertTrue("native $native: $open, beside the tree $rims", rims.all { abs(it - open) < 2 })
        assertTrue("native $native: the tree gets darker by $inside", inside[0] < 6 && inside[1] < 1)
    }

    /** Light of [millionths] of the measured exposure, as the sensor sees it when the photo is developed with [gain]. */
    private fun light(millionths: Double, gain: Float, measured: Float) = (millionths * 1e-6 * measured / gain).toFloat()

    /** Toward the horizon or a lamp a sky gets lighter. No line may run across it, and what was not black before may not turn black. */
    @Test fun aSkyThatGetsLighterStaysOneSoftFade() = both { native ->
        for ((darkest, stops) in listOf(45.0 to 2.4, 70.0 to 1.5, 20.0 to 3.5)) {
            val fade = shot(3072, 256) { x, _ -> light(if (x < 2400) darkest * Math.pow(2.0, stops * x / 2400) else 800.0, 7f, 1792f) }
            fun levels(p: DevelopParams) = develop(fade, m, p, native).let { out -> (40..2300 step 40).map { out.level(it - 15..it + 15, 20..235) } }
            val before = levels(night.copy(measured = 0f))
            val after = levels(night)
            println("SKY native $native fade from $darkest: ${before.filterIndexed { i, _ -> i % 5 == 0 }.map { it.toInt() }} to ${after.filterIndexed { i, _ -> i % 5 == 0 }.map { it.toInt() }}")
            val steps = after.zipWithNext { a, b -> b - a }
            assertTrue("native $native, from $darkest: a step of ${steps.max()}", steps.max() < 5)
            assertTrue("native $native, from $darkest: darker toward the light by ${steps.min()}", steps.min() > -1.5)
            assertTrue("native $native, from $darkest: ${before[0]} to ${after[0]}", after[0] > minOf(before[0] - 2, 20.0))
            assertTrue("native $native, from $darkest: nothing happened", before.zip(after).any { (a, b) -> b < a - 12 })
        }
    }

    /** A tiny even patch at the upper edge may be anything. One of 2 % of the picture stays as it was, one of 11 % is a sky. */
    @Test fun aTinyPatchIsNotDarkenedLikeASky() = both { native ->
        for ((wide, change) in listOf(190 to -3.0..3.0, 420 to -40.0..-20.0)) {
            val patch = shot(1536, 1024) { x, y ->
                if (x < wide && y in 512 - wide / 2 until 512 + wide / 2) 0.0072f else if ((x / 96 + y / 96) % 2 == 0) 0.004f else 0.03f
            }
            fun level(p: DevelopParams) = develop(patch, m, p, native).level(wide / 4..wide / 2, 492..532)
            val was = level(night.copy(measured = 0f))
            val now = level(night)
            assertTrue("native $native, $wide wide: $was to $now", now - was in change)
        }
    }

    /** The camera's reading holds the exposure slider already: one stop up, it measures twice as much. */
    @Test fun theExposureSliderMakesNoWallASkyAndNoSkyAWall() = both { native ->
        for ((millionths, asked) in listOf(230.0 to 1f, 300.0 to 2f, 230.0 to 0f)) {
            val more = Math.pow(2.0, asked.toDouble()).toFloat()
            val p = night.copy(exposureGain = 7f * more, asked = asked, measured = 1792f * more)
            val wall = shot { _, _ -> light(millionths, 7f, 1792f) }
            same(native, develop(wall, m, p.copy(measured = 0f), native), develop(wall, m, p, native))
        }
        val p = night.copy(exposureGain = 3.5f, asked = -1f, measured = 896f)
        val sky = shot { x, _ -> light(if (x < 700) 60.0 else 300.0, 7f, 1792f) }
        val was = develop(sky, m, p.copy(measured = 0f), native).level(60..300, 100..400)
        val now = develop(sky, m, p, native).level(60..300, 100..400)
        println("SKY native $native one stop down: $was to $now")
        assertTrue("native $native: $was to $now", now < was - 8 && now > 15)
    }

    @Test fun aTapOnTheSkyKeepsItLight() = both { native ->
        val tapped = night.copy(spot = Spot(0.2f, 0.4f))
        val was = develop(raw, m, tapped.copy(measured = 0f), native).level(60..180, 150..270)
        assertEquals("native $native", was, develop(raw, m, tapped, native).level(60..180, 150..270), 2.0)
    }

    @Test fun bothWaysAgreeOnTheSky() {
        for (p in listOf(night, night.copy(rotation = 0), night.copy(asked = 0.5f, exposureGain = 9.9f, measured = 2534f), night.copy(denoise = 0f), night.copy(face = com.xlab.core.face.Area(0.7f, 0.3f, 0.85f, 0.5f)), night.copy(spot = Spot(0.8f, 0.5f)))) {
            val most = apart(develop(raw, m, p, false), develop(raw, m, p, true))
            assertTrue("$p: $most of 1023", most <= 4)
        }
    }
}
