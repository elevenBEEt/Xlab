package com.xlab.core.raw

import com.xlab.core.NativeImage
import com.xlab.core.NativeImage.toDirect
import com.xlab.core.face.Area
import com.xlab.core.parallelChunks
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.sqrt

data class DevelopParams(
    val exposureGain: Float = 1f,
    val localTone: Float = 0f,
    val denoise: Float = 0.6f,
    val contrast: Float = 0.3f,
    /** How much the picture itself decides about its brightness: 1 for all, 0 when the camera's reading is taken as it is. */
    val auto: Float = 1f,
    /** Stops brighter or darker the person asked for. [exposureGain] or the frames already hold them. */
    val asked: Float = 0f,
    /** What the person tapped, which has to come out well lit. */
    val spot: Spot? = null,
    /** Someone set the exposure by hand, so nothing here may change how bright the picture is. */
    val fixed: Boolean = false,
    /** Where someone's face is, which has to come out neither black nor white. What was tapped counts more. */
    val face: Area? = null,
    /** How dim the place is as far as the camera can tell, see [dimFor]. Without a word about it: by day. */
    val dim: Float = -2f,
    /** The exposure the camera measured, in seconds times ISO, see [measuredFor], times what the photo shall be brighter
     * than that. 0 when it is not known. Tells how much light there really is, see [Sky]. */
    val measured: Float = 0f,
    /** By how many degrees the picture has to be turned clockwise to stand upright. */
    val rotation: Int = 0,
    /** What part of the brightest light the frames can hold counts for how bright the room becomes and how much haze is in it.
     * The darker of the two dark frames in HDR sees more of the sky in a window, and the room must not depend on that. */
    val counted: Float = 1f,
)

/** A place on the picture as the sensor sees it, each from 0 to 1. */
data class Spot(val x: Float, val y: Float)

/** How far around a [Spot] counts, of the picture's width. The camera measures a square of the same size. */
private const val SPOT = 0.05f

/**
 * How much a photo may decide for itself, see [DevelopParams.auto], from what the camera measured. In the dark, dark is how
 * it should look, and lifting it shows more noise than scene.
 */
fun autoFor(exposureNs: Long, iso: Int, slider: Float = 0f): Float {
    // from an evening room to a street at night
    val dark = (log2(exposureNs * 1e-9 * iso / 16) - slider) / log2(106.0 / 16)
    return 1f - 0.5f * dark.toFloat().coerceIn(0f, 1f)
}

/**
 * How dim a place is, from a room with its lamps on, 0, to one with a single lamp, 1. There the picture may be dark: lifting the
 * background shows mostly noise and turns black grey. Whoever is in the picture comes first. Below 0 it is brighter than that room, down
 * to -2 for full daylight. The camera exposes longer when the [slider] asks for it, in stops, which says nothing about the place.
 */
fun dimFor(exposureNs: Long, iso: Int, slider: Float = 0f): Float = ((log2(exposureNs * 1e-9 * iso / 150) - slider) / log2(900.0 / 150)).toFloat().coerceIn(-2f, 1f)

/** The exposure the camera measured, for [DevelopParams.measured]. */
fun measuredFor(exposureNs: Long, iso: Int): Float = (exposureNs * 1e-9 * iso).toFloat()

private const val KNEE = 0.6f

/** How hard highlights are squeezed so that [white] just fits: the bend that continues the straight part smoothly. */
private fun bendFor(white: Float): Float {
    if (white <= 1.001f) return 0f
    var low = 1e-4f
    var high = 1e4f
    repeat(60) {
        val a = sqrt(low * high)
        if ((1f - KNEE) * a < ln(1f + a * (white - KNEE))) low = a else high = a
    }
    return low
}

/** The squeezed part of the curve: logarithmic, so every stop of highlights gets its share. */
private fun roll(v: Float, white: Float, bend: Float) = KNEE + (1f - KNEE) * ln(1f + bend * (v - KNEE)) / ln(1f + bend * (white - KNEE))

/** Linear light to display value. [white] is the brightest light that still shows detail. */
fun displayTone(x: Float, white: Float, contrast: Float, bend: Float = bendFor(white)): Float {
    val v = x.coerceIn(0f, white)
    val rolled = if (bend == 0f || v <= KNEE) minOf(1f, v / minOf(white, 1f)) else roll(v, white, bend)
    val s = if (rolled <= 0.0031308f) 12.92f * rolled else 1.055f * rolled.pow(1f / 2.4f) - 0.055f
    return (s + (s * s * (3f - 2f * s) - s) * contrast).coerceIn(0f, 1f)
}

/** How much of the bright colors keeps its hue. The rest washes out toward white, as very bright light does to the eye. */
private const val KEEP = 0.7f

/** Turns linear light into display values, in place. */
private fun displayColor(c: FloatArray, white: Float, contrast: Float, bend: Float) {
    val top = minOf(white, maxOf(c[0], c[1], c[2]))
    // squeezing each color alone would pull them together and turn a bright blue sky white
    val k = if (bend == 0f || top <= KNEE) 0f else roll(top, white, bend) / top
    for (i in 0..2) {
        val alone = displayTone(c[i], white, contrast, bend)
        c[i] = if (k == 0f) alone else alone + (displayTone(c[i] * k, 1f, contrast, 0f) - alone) * KEEP
    }
}

/** How much to change the light of a point, going by the average brightness of the neighbors that are about as bright. */
private class ToneGrid(private val width: Int, private val height: Int, private val cell: Int) {
    private val columns = width / cell + 3
    private val rows = height / cell + 3
    private var sum = FloatArray(columns * rows * BINS)
    private var count = FloatArray(columns * rows * BINS)
    private var skin = FloatArray(columns * rows * BINS)
    private var sky = FloatArray(columns * rows)
    private var places = FloatArray(columns * rows)

    private var much = FloatArray(columns * rows)
    private var clear = FloatArray(columns * rows)

    /** Whether the place at [x] and [y] is night sky, how [much] is to be done to it and how much light it has. */
    fun mark(x: Int, y: Int, sky: Boolean, much: Float, clear: Float) {
        val i = (y + cell / 2) / cell * columns + (x + cell / 2) / cell
        if (sky) this.sky[i] += 1f
        this.much[i] += much
        // in stops, or a lamp nearby counts for more than the sky
        if (sky) this.clear[i] += stops(clear)
        places[i] += 1f
    }

    /** [skin] is how much this place belongs to a person whose face is to be lit, 0 to 1. */
    fun add(x: Int, y: Int, stops: Float, skin: Float) {
        val i = (((y + cell / 2) / cell + 0) * columns + (x + cell / 2) / cell) * BINS + (stops - LOWEST + 0.5f).toInt().coerceIn(0, BINS - 1)
        sum[i] += stops
        count[i] += 1f
        this.skin[i] += skin
    }

    fun smooth() {
        for (stride in intArrayOf(BINS, columns * BINS)) repeat(2) {
            sum = blur(sum, stride)
            count = blur(count, stride)
            skin = blur(skin, stride)
        }
        sum = blurBins(sum)
        count = blurBins(count)
        skin = blurBins(skin)
        for (stride in intArrayOf(1, columns)) {
            sky = blur(sky, stride)
            much = blur(much, stride)
            clear = blur(clear, stride)
            places = blur(places, stride)
        }
    }

    /** How much of a place counts as sky: all of it up to the very edge of a tree, or a light rim stays around the tree. */
    private fun aboveAt(place: Int) = if (sky[place] <= 0f) 0f else minOf(1f, FULL * sky[place] / maxOf(places[place], 1e-6f)) * much[place] / sky[place]

    /** Works out once per node by how many stops the light there changes, given its average brightness, how much of it is skin, how much of the place is sky and how many stops of light that has. */
    fun decide(haze: Haze?, change: (Float, Float, Float, Float) -> Float) {
        var glare = 0f
        for (i in sum.indices) {
            if (haze != null && i % BINS == 0) glare = haze.glareAt(i / BINS, paleAt(i, haze.usual))
            val some = count[i] > 1e-6f
            val stops = if (some) sum[i] / count[i] else i % BINS + LOWEST
            count[i] += 1e-4f
            val person = if (some) skin[i] / count[i] else 0f
            // whoever is before a window was lit on purpose already
            val less = glare * besideLamp(stops) * maxOf(0f, 1f - person)
            sum[i] = (change(stops, person, aboveAt(i / BINS), clear[i / BINS] / maxOf(sky[i / BINS], 1e-6f)) - less) * count[i]
        }
    }

    /** How light the place whose first bin is [from] is on average, without lamps and without what is far darker than [usual]. */
    private fun paleAt(from: Int, usual: Float): Float {
        var light = 0f
        var spread = 0f
        var all = 1e-6f
        for (i in from until from + BINS) {
            if (count[i] <= 1e-6f) continue
            val stops = sum[i] / count[i]
            val counts = count[i] * besideLamp(stops) * smooth(usual - 2f, usual - 1f, stops)
            light += counts * (stops - usual)
            spread += counts * (stops - usual).pow(2)
            all += counts
        }
        // the darker ones of them, as all of them come down alike
        return usual + light / all - sqrt(maxOf(0f, spread / all - (light / all).pow(2)))
    }

    /** The lamp itself and what is seen through a window are lighter than what they shine on. */
    private fun besideLamp(stops: Float) = 1f - smooth(-0.5f, 1f, stops)

    private fun blur(a: FloatArray, stride: Int): FloatArray {
        val out = FloatArray(a.size)
        for (i in a.indices) {
            val before = if (i >= stride) a[i - stride] else 0f
            val after = if (i + stride < a.size) a[i + stride] else 0f
            out[i] = a[i] * 0.5f + (before + after) * 0.25f
        }
        return out
    }

    private fun blurBins(a: FloatArray): FloatArray = FloatArray(a.size) {
        val z = it % BINS
        a[it] * 0.5f + ((if (z > 0) a[it - 1] else 0f) + (if (z < BINS - 1) a[it + 1] else 0f)) * 0.25f
    }

    /** By how many stops to change light of this many [stops]. */
    fun change(x: Int, y: Int, stops: Float): Float {
        val fx = x / cell.toFloat()
        val fy = y / cell.toFloat()
        val fz = (stops - LOWEST).coerceIn(0f, BINS - 1.001f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val z0 = fz.toInt()
        val ax = fx - x0
        val ay = fy - y0
        val az = fz - z0
        var s = 0f
        var c = 0f
        for (j in 0..1) for (i in 0..1) {
            val w = (if (i == 0) 1 - ax else ax) * (if (j == 0) 1 - ay else ay)
            val at = ((y0 + j) * columns + x0 + i) * BINS + z0
            s += w * (sum[at] * (1 - az) + sum[at + 1] * az)
            c += w * (count[at] * (1 - az) + count[at + 1] * az)
        }
        return s / c
    }

    companion object {
        const val LOWEST = -12f
        const val BINS = 17
        private const val FULL = 4f
    }
}

/**
 * The light a lens spreads over the whole picture: a little of everything everywhere, and more around a lamp. It lies over dark places like
 * a haze. How much it is depends on the lens, on fingerprints and on the scene, so it is measured: no place can be darker than the haze
 * before it, so the darkest places tell how much there can be at most.
 */
private class Haze(private val width: Int, private val height: Int, private val cell: Int) {
    private val columns = width / cell + 3
    private val rows = height / cell + 3
    private var nodes = FloatArray(columns * rows)

    /** How much more red and blue than green there is in the haze, as a share of its light. */
    var red = 0f
        private set
    var blue = 0f
        private set

    /** How close every node is to the lamps, 1 at most. */
    private var close = FloatArray(columns * rows)

    /** By how many stops what is right beside the lamps comes down at most. */
    private var glare = 0f

    /** How light the pale places a bit further out from the lamps are, in stops. */
    var usual = 0f
        private set

    /** How much every node belongs to the surroundings of a lamp, where pale light turns white early. 0 around a known face, it would turn grey. */
    private val nearLamp = FloatArray(columns * rows)

    /** 1 where the haze comes from a small lamp, 0 where it comes from a window. */
    var lamp = 0f
        private set

    /**
     * By how many stops this [node] has to come down, because a lamp or a window glows on it and makes it [light] stops light. The lens
     * spreads more light around them than can be proven, as it spreads more to some sides than to others. Taking that out as well would
     * leave holes where it did not, but making the place darker as a whole harms nothing, as long as it stays as light as what lies further out.
     */
    fun glareAt(node: Int, light: Float) = minOf(glare * close[node], maxOf(0f, light - usual))

    /** Finds the haze in the [light] of every fourth pixel and takes it out there. [reds] and [blues] are how much more of these it has than green. */
    fun find(light: FloatArray, reds: FloatArray, blues: FloatArray, across: Int, face: Area?) {
        val all = light.average().toFloat()
        // a lamp is far brighter than the sensor can tell, so how much light it spreads cannot be worked out from the lamp itself
        val lamp = maxOf(1.5f, 6f * all)
        close = averages(light, across) { maxOf(it - lamp, 0f) }.also { soften(it, CLOSE) }
        val near = close.copyOf().also { soften(it, NEAR) }
        val far = near.copyOf().also { soften(it, FAR) }
        // glints and small reflections are no lamps
        val size = minOf(1f, light.sumOf { maxOf(it - lamp, 0f).toDouble() }.toFloat() / light.size / (0.01f * all)) * all
        val closest = close.max()
        if (closest > 0f) for (i in close.indices) close[i] /= closest
        val nearest = near.max()
        val farthest = far.max()
        for (i in near.indices) near[i] = if (nearest <= 0f) 0f else size * (0.5f * close[i] + 0.3f * near[i] / nearest + 0.2f * far[i] / farthest)

        // the light around lamps is as strong as explains the dark places best
        val steps = if (size > 0f) STRONGEST + 1 else 1
        val tries = Array(steps) { strength -> FloatArray(near.size) { all + (1 shl strength shr 1) * 2f * near[it] } }
        val explained = FloatArray(steps)
        for ((strength, tried) in tries.withIndex()) {
            // eighths of a stop, from -12 on
            val shares = IntArray(128)
            var count = 0
            for (y in 0 until light.size / across step 3) for (x in 0 until across step 3) {
                shares[((log2(maxOf(light[y * across + x], 1e-6f) / at(tried, 4 * x, 4 * y)) + 12f) * 8f).toInt().coerceIn(0, 127)]++
                count++
            }
            var left = count / 100
            var bin = 0
            while (bin < 127 && left >= shares[bin]) left -= shares[bin++]
            val share = 2f.pow((bin + left / maxOf(1f, shares[bin].toFloat())) / 8f - 12f)
            // where nothing is dark there is nothing to tell haze from grey
            val k = SURE * maxOf(0f, minOf(share, MOST - share))
            for (i in tried.indices) tried[i] *= k
            for (y in 0 until light.size / across step 3) for (x in 0 until across step 3) {
                explained[strength] += minOf(1f, at(tried, 4 * x, 4 * y) / maxOf(light[y * across + x], 1e-6f))
            }
        }
        // Dark things far from a lamp say nothing about how much it glows. So what is beside it never gets darker than what lies further out,
        // unless it is so light that taking the haze out hardly changes it
        val before = beyond(light, across, tries[0])
        val allowed = FloatArray(steps) {
            val after = if (it == 0) before else beyond(light, across, tries[it])
            if (it == 0) 1f else smooth(0.1f, 0.5f, after + maxOf(0f, HARMLESS - 2f * (before - after)))
        }
        val held = (0 until steps).maxOf { if (allowed[it] > 0f) explained[it] else 0f }
        val hoped = explained.max()
        val glowNear = ArrayList<Float>()
        val nearMost = maxOf(near.max(), 1e-6f)
        for (y in 0 until light.size / across step 3) for (x in 0 until across step 3) {
            val node = (y * 4 + cell / 2) / cell * columns + (x * 4 + cell / 2) / cell
            if (near[node] > 0.05f * nearMost) glowNear += light[y * across + x]
        }
        fun pct(a: List<Float>, p: Float) = if (a.isEmpty()) 0f else a.sorted()[((a.size - 1) * p).toInt()]
        // Dark things in the glow tell how much a lamp spreads. A pale ceiling with dark only far away does not.
        val proven = glowNear.size > 8 && pct(glowNear, 0.02f) < 0.35f * pct(glowNear, 0.5f)
        if (proven && hoped > held * 1.2f) for (i in allowed.indices) if (explained[i] >= hoped * 0.95f) allowed[i] = maxOf(allowed[i], 1f)
        val best = (0 until steps).maxOf { if (allowed[it] > 0f) explained[it] else 0f }
        // what explains nearly as much counts as well, or the strength would jump between two photos of the same place
        val counts = FloatArray(steps) { allowed[it] * maxOf(0f, 1f - (best - explained[it]) / maxOf(NEARLY * best, 1e-6f)).pow(2) }
        val sum = counts.sum()
        nodes = if (sum <= 0f) tries[0] else FloatArray(near.size) { i -> (0 until steps).sumOf { (counts[it] * tries[it][i]).toDouble() }.toFloat() / sum }
        if (size > 0f) {
            val plain = if (sum > 0f) counts[0] / sum else 1f
            trust(light, across, plain, face)
            color(light, reds, blues, across, size / all)
            glare(light, across)
            // a haze on the whole picture alike tells nothing about where a lamp is
            val most = maxOf(nodes.max(), 1e-6f)
            for (i in nodes.indices) nearLamp[i] = (1f - plain) * size / all * (12f * nodes[i] / most - 0.6f).coerceIn(0f, 1f) * awayFrom(face, i)
        }
        for (i in light.indices) light[i] -= at(i % across * 4, i / across * 4)
    }

    /**
     * The light of a lamp on the wall around it looks just like haze. Around a window much of the picture is hazy and tells how strong it is.
     * Where that is only a small thing beside a lamp, all of its light could be taken for haze and it would turn into a black hole. So
     * less is taken out then, but only right beside the lamp: further away black hair would turn grey. Hair right beside it looks the same
     * as such a thing, so around a known [face] nothing changes. That does not concern the part that is [plain] either, which lies on the
     * whole picture alike.
     */
    private fun trust(light: FloatArray, across: Int, plain: Float, face: Area?) {
        var hazy = 0f
        var count = 0
        for (y in 0 until light.size / across step 3) for (x in 0 until across step 3) {
            hazy += smooth(0.3f, 0.7f, at(4 * x, 4 * y) / maxOf(light[y * across + x], 1e-6f))
            count++
        }
        lamp = (1f - plain) * (1f - smooth(FEW, MANY, hazy / count))
        val doubt = DOUBTED * lamp
        for (i in nodes.indices) {
            nodes[i] *= 1f - doubt * smooth(BESIDE, RIGHT_BESIDE, close[i]) * awayFrom(face, i)
        }
    }

    /** 0 where a [node] lies within half the size of a known [face] around it, 1 from one and a half on. */
    private fun awayFrom(face: Area?, node: Int): Float {
        if (face == null) return 1f
        val x = node % columns * cell / width.toFloat()
        val y = node / columns * cell / height.toFloat()
        return smooth(0.5f, 1.5f, maxOf(maxOf(face.left - x, x - face.right) / (face.right - face.left), maxOf(face.top - y, y - face.bottom) / (face.bottom - face.top)))
    }

    /**
     * The haze has the color of what shines so brightly, often daylight in a room with lamps. It shows where there is little else.
     * Without a lamp, [lit] 0, there is only noise to be seen there. A black place far from the lamp shows mostly noise too, and its
     * color can be anything. So whole squares are looked at, the more haze lies on one the more it counts, and little haze says little.
     */
    private fun color(light: FloatArray, reds: FloatArray, blues: FloatArray, across: Int, lit: Float) {
        val side = maxOf(1, cell / 8)
        val down = light.size / across / side
        var haze = 0f
        var r = 0f
        var b = 0f
        for (y in 0 until down) for (x in 0 until across / side) {
            var whole = 1e-6f
            var red = 0f
            var blue = 0f
            for (j in 0 until side) for (i in 0 until side) {
                val at = (y * side + j) * across + x * side + i
                whole += light[at]
                red += reds[at]
                blue += blues[at]
            }
            val v = at((2 * (x * side) + side - 1) * 2, (2 * (y * side) + side - 1) * 2) * side * side
            val sure = smooth(CLEAR, CLEARER, v / whole)
            haze += sure * v
            r += sure * red
            b += sure * blue
        }
        if (haze <= 0f) return
        val known = lit * minOf(1f, haze / (ENOUGH * nodes.max() * down * side * (across / side) * side))
        red = known * (r / haze).coerceIn(-TINT, TINT)
        blue = known * (b / haze).coerceIn(-TINT, TINT)
    }

    /** The larger the part of the light around the lamps that is haze for sure, the more of what is left there is likely haze too. */
    private fun glare(light: FloatArray, across: Int) {
        var haze = 0f
        var left = 0f
        for (y in 0 until light.size / across step 3) for (x in 0 until across step 3) {
            val v = at(4 * x, 4 * y)
            val whole = light[y * across + x]
            val counts = at(close, 4 * x, 4 * y) * (1f - smooth(0.7f, 2f, whole))
            haze += counts * v
            left += counts * maxOf(0f, whole - v)
        }
        glare = if (left <= 0f) 0f else minOf(GLARE_MOST, GLARE * haze / left)
        beyond(light, across, nodes)
    }

    /** By how many stops the pale places close to the lamps are lighter than those further out, once [haze] is taken out. */
    private fun beyond(light: FloatArray, across: Int, haze: FloatArray): Float {
        val beside = FloatArray(128)
        val further = FloatArray(128)
        for (y in 0 until light.size / across step 3) for (x in 0 until across step 3) {
            val whole = light[y * across + x]
            val near = at(close, 4 * x, 4 * y)
            val counts = 1f - smooth(0.7f, 2f, whole)
            val bin = ((stops(whole - at(haze, 4 * x, 4 * y)) + 12f) * 8f).toInt().coerceIn(0, 127)
            beside[bin] += counts * smooth(0.2f, 0.5f, near)
            further[bin] += counts * smooth(0.002f, 0.01f, near) * (1f - smooth(0.05f, 0.15f, near))
        }
        fun pale(of: FloatArray, share: Float): Float {
            var left = of.sum() * share
            if (left <= 0f) return 0f
            var bin = 0
            while (bin < 127 && left >= of[bin]) left -= of[bin++]
            return (bin + left / maxOf(of[bin], 1e-6f)) / 8f - 12f
        }
        usual = pale(further, PALE)
        return pale(beside, PALE_BESIDE) - usual
    }

    /** The average of [of] around every node. */
    private fun averages(light: FloatArray, across: Int, of: (Float) -> Float): FloatArray {
        val sum = FloatArray(columns * rows)
        val count = FloatArray(columns * rows)
        for (i in light.indices) {
            val node = (i / across * 4 + cell / 2) / cell * columns + (i % across * 4 + cell / 2) / cell
            sum[node] += of(light[i])
            count[node] += 1f
        }
        // the last nodes lie outside of the picture and hold nothing
        for (y in 0 until rows) for (x in 0 until columns) {
            val i = y * columns + x
            sum[i] = if (count[i] > 0f) sum[i] / count[i] else if (count[y * columns] > 0f) sum[i - 1] else sum[i - columns]
        }
        return sum
    }

    private fun soften(a: FloatArray, times: Int) = repeat(times) {
        for (vertical in listOf(false, true)) {
            val old = a.copyOf()
            val stride = if (vertical) columns else 1
            for (i in a.indices) {
                val at = if (vertical) i / columns else i % columns
                val before = if (at > 0) old[i - stride] else old[i]
                val after = if (at < (if (vertical) rows else columns) - 1) old[i + stride] else old[i]
                a[i] = old[i] * 0.5f + (before + after) * 0.25f
            }
        }
    }

    fun at(x: Int, y: Int) = at(nodes, x, y)

    fun nearLampAt(x: Int, y: Int) = at(nearLamp, x, y)

    private fun at(a: FloatArray, x: Int, y: Int): Float {
        val gx = x / cell
        val gy = y / cell
        val ax = x / cell.toFloat() - gx
        val ay = y / cell.toFloat() - gy
        fun row(j: Int) = a[j * columns + gx].let { it + (a[j * columns + gx + 1] - it) * ax }
        return row(gy).let { it + (row(gy + 1) - it) * ay }
    }

    companion object {
        /** How often light is softened, each time by 0.7 cells or 1.5 % of the picture's long side. */
        const val CLOSE = 5
        const val NEAR = 13
        const val FAR = 50

        /** How often the light around lamps may double. Around a window by day this phone's lens needs five of them. */
        const val STRONGEST = 6

        /** If the darkest places have this share of the light around them, they are grey, not hazy. */
        const val MOST = 0.16f

        /** Of two strengths, one that explains this share less does not count at all. */
        const val NEARLY = 0.05f

        /** Twice as many stops as the places beside a lamp may lose in any case. Less and less of it counts the more they lose. */
        const val HARMLESS = 1f

        /** This share of the places somewhere is darker than what counts as pale there. */
        const val PALE = 0.6f
        const val PALE_BESIDE = 0.2f

        /** How many stops darker a place gets if half of its light is haze, and how many at most. Set by photos of a window by day. */
        const val GLARE = 4f
        const val GLARE_MOST = 2.4f

        /** When this share of the picture or less is mostly haze, [DOUBTED] of the haze right beside a lamp stays. From the second on none does. */
        const val FEW = 0.06f
        const val MANY = 0.13f
        const val DOUBTED = 0.5f

        /** From where on a place counts as beside a lamp there, and from where on as right beside it, in [close]. */
        const val BESIDE = 0.02f
        const val RIGHT_BESIDE = 0.1f

        /** The color of the haze shows from where this share of the light is haze, and best from the second on. */
        const val CLEAR = 0.4f
        const val CLEARER = 0.8f

        /** The color is known when as much haze shows it as on this share of the picture where the haze is strongest. */
        const val ENOUGH = 0.001f

        /** More color than this is not from the light. */
        const val TINT = 0.6f

        /** A bit less than there can be, as the darkest places are rarely quite black. */
        const val SURE = 0.85f
    }
}

private const val MIDDLE = -2.47f // middle grey, 0.18, in stops

/**
 * How much local tone changes light whose surroundings measure [base] stops: dark comes up by [lift] per stop, bright comes down by [squeeze].
 * HDR lifts the shade by [extra] on top, but not what is black.
 */
private fun pull(base: Float, lift: Float, extra: Float, squeeze: Float, shade: Float): Float {
    val away = MIDDLE - base
    return 2f.pow(if (away > 0f) helped(away, shade) * lift + helpedMore(away, shade) * extra else away * squeeze)
}

/**
 * How many stops of the way to middle grey count for light [away] stops below it. Shade is lifted as a whole, but what is darker than the
 * [shade] of the scene, like black hair and black cloth, is meant to be dark: the further down, the less it gets. Or every shadow turns grey.
 */
private fun helped(away: Float, shade: Float) = maxOf(0f, minOf(away, shade + DEEP * (shade - away)))

private const val DEEP = 0.45f

/** As [helped], for what HDR lifts more than a normal photo: gone [BLACK] stops below the [shade]. */
private fun helpedMore(away: Float, shade: Float) = maxOf(0f, minOf(away, shade * (1f - (away - shade) / BLACK)))

private const val BLACK = 1f

/** The local tone of a normal photo. What is stronger is there for the shade alone. */
const val PHOTO_TONE = 0.35f

/** How far below middle grey the shade of a scene ends whose light is [seen] stops on average. */
private fun shadeFor(seen: Float) = (MIDDLE - seen + 1.5f).coerceIn(2.4f, 4.5f)

private const val BRIGHT = -0.515f // 0.7, in stops: where the brightest large areas should end up

/** The brighter the bright areas of the scene, the more they have to come down to keep their color and detail. */
private fun squeezeFor(bright: Float, localTone: Float) =
    minOf(0.8f, 2f * localTone * (1f - (BRIGHT - MIDDLE) / maxOf(bright - MIDDLE, 1e-3f)).coerceIn(0.15f, 0.55f))

/**
 * By how many stops a room by day is darker than a place outdoors or one with its lamps on. Its walls and all that is pale in it would
 * glare, while a sky or an evening room is right. Between a cloudy day outdoors and a room by a window this comes in slowly.
 */
private const val INDOORS = 0.5f

private fun indoors(dim: Float) = INDOORS * smooth(-2f, -1.3f, dim) * (1f - smooth(-1.1f, -0.3f, dim))

/** By how many stops the picture gets brighter at most because something dark was tapped. A whole stop made a room glare for a bit of black wood. */
private const val LITTLE = 0.35f

/** From this quarter of a stop on, counted from -12, light is far brighter than white: 1.7 times. */
private const val LAMP = 51

/**
 * Decides how bright the picture becomes from the light in it, [dark] being how many samples lie in each quarter of a stop from -12 on.
 * A camera's reading aims at grey, so it makes a pale hall glare and leaves what stands before a bright sky black. A third of
 * how much a scene differs from an ordinary one stays, or snow and night would both turn grey.
 */
private class Exposure(dark: IntArray, bright: Float, localTone: Float, auto: Float, private val asked: Float, private val spot: Float?, private val person: Person?, fixed: Boolean, dim: Float, private val sky: Sky?) {
    private val dim: Float
    private val lift: Float
    private val extra: Float
    private val squeeze = squeezeFor(bright, localTone)
    private val boost: Float
    private val shade: Float
    private val more: Float

    /** How much is taken away at the end, see [dusk]. */
    private var black = 0f

    /** Whoever taps the sky wants to see it. */
    private val wanted = if (sky == null || spot == null) 1f else smooth(sky.level + 0.5f, sky.level + 1.5f, spot)

    init {
        // a few black or blown out places say little about the rest
        fun average(of: (Float) -> Float) = dark.indices.sumOf { (of(((it + 0.5f) / 4f - 12f - asked).coerceIn(-8f, 0f)) * dark[it]).toDouble() }.toFloat() / dark.sum()
        val seen = average { it }
        shade = shadeFor(seen)
        // A lamp in the picture makes the camera measure a bright place. How dark the rest is tells how dim it really is there.
        // But whoever is in the picture comes first, and would get darker with it.
        // It counts by how often it doubles in size, from 0.02 to 0.6 % of the picture, so nothing jumps when it enters the picture
        val lamps = if (spot == null && person == null) (log2((LAMP until dark.size).sumOf { dark[it] } / dark.sum().toFloat() + 1e-6f) / 4.9f + 2.5f).coerceIn(0f, 1f) else 0f
        val indoors = auto * indoors(dim)
        // An exposure set by hand is as dark as it was meant to be
        val dim = if (fixed) 0f else (dim + lamps * (-3.2f - seen).coerceIn(0f, 1.3f)).coerceIn(0f, 1f)
        this.dim = dim
        // someone in the light of a window has more light than the room behind: that is the picture, and its shade may stay shade
        val lit = if (person == null) 0f else smooth(0.5f, 2f, person.light - asked - seen)
        // the darker the scene is for its bright parts, the more its shadows need. But in a dim room that shows their noise
        fun liftBy(tone: Float) = if (fixed) 0f else (1f - 0.7f * dim) * minOf(0.6f, tone * (0.45f + 1.3f * auto * ((-2.4f - seen) / 1.5f).coerceIn(0f, 1f))) * (1f - LEAVE * lit)
        lift = liftBy(minOf(localTone, PHOTO_TONE))
        extra = liftBy(localTone) - lift
        val aim = seen + auto * (-1.9f + (seen + 2.3f) / 3f - seen) + asked - 1.6f * dim
        val wish = aim - average { it + asked + log2(pull(it + asked, lift, extra, squeeze, shade)) }
        // the bright areas have to end up light enough to look like white paint, but not past white
        val now = 2f.pow(bright - asked) * pull(bright, lift, extra, squeeze, shade)
        // a tap makes the camera read that one place, which may be further from what the whole scene needs
        fun aimedBy(wish: Float): Float {
            if (fixed) return 1f
            val scene = maxOf(minOf(2f.pow(wish.coerceIn(-0.75f - dim, if (spot == null) 1.15f else 3f)), maxOf(1f, 1.7f / now)), minOf((0.41f - 0.05f * dim) / now, 1.5f))
            // the tapped place has to end up between a dark coat and a light wall. Most already do, as people tap to focus
            val shown = if (spot == null) -2f else spot - asked + log2(pull(spot, lift, extra, squeeze, shade) * scene)
            return scene * 2f.pow((shown.coerceIn(-2.8f, -0.9f) - shown).coerceIn(-0.7f, LITTLE))
        }
        val aimed = aimedBy(wish - indoors)
        // whoever is in a room by day stays as light as without that
        val kept = log2(aimedBy(wish) / aimed)
        // Only skin is brightened for the sake of a face: black hair beside a bright wall and a black shirt are often just as light.
        // The more of its light was haze, the less can be made of what is left.
        // A dim room makes the picture darker, but not whoever is in it
        val wanted = if (person == null) 0f else (person.light - asked + kept + log2(pull(person.light, lift, extra, squeeze, shade) * aimed)).let { (it.coerceIn(FACE_LEAST + 0.1f * dim, FACE_MOST - 0.4f * dim) - it).coerceIn(-0.9f - lit, 1.2f - 0.6f * person.hazy + 1.4f * dim) } + kept
        // a face that is too light because the dim room around it was brightened means that the whole picture is
        val all = minOf(0f, wanted) * lit
        boost = aimed * 2f.pow(all)
        more = wanted - all
    }

    /** From now on the night sky gets darker, given how much is taken away for [black]. */
    fun dusk(black: Float) {
        this.black = black
    }

    /** By how many stops to change what is [stops] light and belongs to a lit person by [skin], at a place that is night sky by [above], which has [level] stops there. */
    fun change(stops: Float, skin: Float, above: Float, level: Float): Float =
        change(stops, skin) - if (sky == null || above == 0f) 0f else sky.darker(level + usual(level), black, asked) * wanted * above * sky.concerns(stops, level) * maxOf(0f, 1f - skin)

    // black cloth and hair reflect a little light, which in a dim room is hardly more than noise
    private fun usual(stops: Float) = log2(pull(stops, lift, extra, squeeze, shade) * boost) - 0.2f * dim * maxOf(0f, MIDDLE - 1f - stops)

    fun change(stops: Float, skin: Float = 0f): Float {
        val all = usual(stops)
        if (person == null || skin == 0f) return all
        // the side of a face that is right already, by a window, changes half as much
        val beyond = if (more > 0f) stops - person.light else person.light - stops
        return all + more * skin * (1f - 0.25f * beyond.coerceIn(0f, 2f))
    }
}

/**
 * Tells whose light [face] shows: how light it is, how much of that was haze and the color of its skin, so that neck and arms are known too.
 * [samples] holds the light of every fourth pixel without its haze, [red] and [blue] how much more of these it has than green.
 */
private class Person(face: Area, private val samples: FloatArray, private val red: FloatArray, private val blue: FloatArray, private val across: Int, w: Int, h: Int, haze: Haze) {
    /** In stops, on average. */
    val light: Float
    val hazy: Float
    private val middleX = (face.left + face.right) / 2f * w
    private val middleY = (face.top + face.bottom) / 2f * h
    private val wide = maxOf(1f, (face.right - face.left) * w)
    private val high = maxOf(1f, (face.bottom - face.top) * h)
    private val redness: Float
    private val blueness: Float

    /** How sure the color is. In light of a single color skin looks like everything else. */
    private val sure: Float

    init {
        var stops = 0.0
        var all = 0.0
        var r = 0.0
        var b = 0.0
        var veil = 0.0
        var n = 0
        for (i in samples.indices) {
            val x = i % across * 4
            val y = i / across * 4
            if (x < face.left * w || x >= face.right * w || y < face.top * h || y >= face.bottom * h) continue
            stops += stops(samples[i])
            all += samples[i]
            r += red[i]
            b += blue[i]
            veil += haze.at(x, y)
            n++
        }
        this.light = (stops / maxOf(n, 1)).toFloat()
        hazy = (veil / maxOf(veil + n * 2.0.pow(this.light.toDouble()), 1e-9)).toFloat()
        redness = (r / maxOf(all, 1e-9)).toFloat()
        blueness = (b / maxOf(all, 1e-9)).toFloat()
        sure = ((sqrt(redness * redness + blueness * blueness) - 0.1f) * 10f).coerceIn(0f, 1f)
    }

    /** How much sample [i] looks like skin of this person, 0 to 1. */
    fun has(i: Int): Float {
        val stops = stops(samples[i])
        val away = hypot((i % across * 4 - middleX) / wide, (i / across * 4 - middleY) / high)
        val place = (1f - smooth(0.6f, 0.9f, away)) * (1f - smooth(1.5f, 2.5f, abs(stops - this.light)))
        val size = maxOf((redness * redness + blueness * blueness) * maxOf(samples[i], 2.5e-4f), 1e-9f)
        val along = (red[i] * redness + blue[i] * blueness) / size
        val beside = abs(red[i] * blueness - blue[i] * redness) / size
        val color = sure * smooth(0.4f, 0.8f, along) * (1f - smooth(2f, 3f, along)) * (1f - smooth(0.5f, 1f, beside))
        // what is far darker is mostly noise
        return maxOf(place, color) * smooth(this.light - 3.5f, this.light - 2f, stops)
    }
}

/** How much of the help for shadows is left out when the face has far more light than the rest. */
private const val LEAVE = 0.65f

/** Between these many stops a face looks well lit, be it dark or light. */
private const val FACE_LEAST = -2.4f
private const val FACE_MOST = -1.7f

/** How much of the texture that squeezed highlights lose is given back. */
private const val TEXTURE = 0.6f

/** How flat the curve is near [white] compared with a straight one, turned into how much fine differences must grow there. */
private fun crispFor(white: Float, bend: Float): Float {
    if (bend == 0f) return 0f
    val a = 1f + bend * (white - KNEE)
    val slope = white * (1f - KNEE) * bend / (a * ln(a))
    return (TEXTURE * (1f / slope - 1f)).coerceIn(0f, 1.5f)
}

internal fun smooth(from: Float, to: Float, x: Float): Float {
    val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private val planesOf = arrayOf(intArrayOf(0), intArrayOf(1, 2), intArrayOf(3))

/** The color that reaches the sensor's limit first, usually green. */
private fun firstFull(wb: FloatArray) = if (minOf(wb[1], wb[2]) <= minOf(wb[0], wb[3])) 1 else if (wb[0] <= wb[3]) 0 else 2

/** The brightest value the other two colors can still show here. Past it nothing is left to rebuild light from. */
internal fun fullAt(m: RawMeta, wb: FloatArray, u: Float, v: Float): Float {
    val first = planesOf[firstFull(wb)]
    return (0..3).filter { it !in first }.minOf { wb[it] * (m.shading?.gain(it, u, v) ?: 1f) }
}

/** Limits that hold for the whole picture. */
private class Range(val white: Float, val black: Float) {
    val bend = bendFor(white)
    val crisp = crispFor(white, bend)
    val whiteStops = log2(white)
}

private fun gains(m: RawMeta): FloatArray {
    val low = minOf(m.wbGains[0], m.wbGains[1], minOf(m.wbGains[2], m.wbGains[3])).coerceAtLeast(1e-3f)
    return FloatArray(4) { m.wbGains[it] / low }
}

/** White balance, color filling, noise reduction, color and tone: sensor values to a finished picture. */
fun develop(merged: MergedRaw, meta: RawMeta, p: DevelopParams, native: Boolean = NativeImage.available): PackedImage {
    val src = merged.image
    val w = src.width
    val h = src.height
    val wb = gains(meta)
    if (native) {
        val image = src.direct ?: src.data.toDirect()
        val weights = merged.weightDirect ?: merged.weights?.toDirect()
        val out = NativeImage.directBytes(w * h * 4)
        NativeImage.develop(
            image, w, h, merged.frames, weights, IntArray(4) { meta.cfa.channel(it % 2, it / 2) }, IntArray(4) { meta.cfa.plane(it % 2, it / 2) }, wb,
            meta.colorMatrix, meta.noiseS, meta.noiseO, meta.shading?.columns ?: 0, meta.shading?.rows ?: 0, meta.shading?.gains,
            floatArrayOf(p.exposureGain, p.localTone, p.denoise, p.contrast, p.auto, p.asked, p.spot?.x ?: -1f, p.spot?.y ?: -1f, if (p.fixed) 1f else 0f, p.face?.left ?: 0f, p.face?.top ?: 0f, p.face?.right ?: 0f, p.face?.bottom ?: 0f, p.dim, p.measured, p.rotation.toFloat(), p.counted), out,
        )
        return PackedImage(w, h, null, out)
    }
    val out = PackedImage(w, h)
    val map = meta.shading
    val peak = p.exposureGain * if (map == null) fullAt(meta, wb, 0f, 0f) else (0 until map.columns * map.rows).maxOf { i -> (0..3).filter { it !in planesOf[firstFull(wb)] }.minOf { wb[it] * map.gains[i * 4 + it] } }
    val tops = IntArray(68)
    val dark = if (p.counted < 1f) IntArray(68) else tops
    var spotSum = 0.0
    var spotCount = 0
    var person: Person? = null
    var sky: Sky? = null

    val cell = maxOf(16, maxOf(w, h) / 48)
    val haze = if (p.localTone <= 0f || p.fixed) null else Haze(w, h, cell)
    val grid = if (p.localTone <= 0f) null else ToneGrid(w, h, cell).apply {
        val columns = (w + 2) / 4
        val light = FloatArray((h + 2) / 4 * columns)
        val red = FloatArray(light.size)
        val blue = FloatArray(light.size)
        // the room is judged by this, the view through a window is made from [light]
        val judged = if (p.counted < 1f) FloatArray(light.size) else light
        for (y in 0 until h - 1 step 4) for (x in 0 until w - 1 step 4) {
            val v = FloatArray(4)
            val full = fullAt(meta, wb, x / (w - 1f), y / (h - 1f))
            for (j in 0..1) for (i in 0..1) {
                val plane = meta.cfa.plane(x + i, y + j)
                val shade = meta.shading?.gain(plane, x / (w - 1f), y / (h - 1f)) ?: 1f
                v[plane] = minOf(full, src.data[(y + j) * w + x + i] * wb[plane] * shade) * p.exposureGain
            }
            val i = y / 4 * columns + x / 4
            light[i] = v.sum() / 4f
            if (judged !== light) judged[i] = minOf(light[i], full * p.exposureGain * p.counted)
            red[i] = v[0] - (v[1] + v[2]) / 2f
            blue[i] = v[3] - (v[1] + v[2]) / 2f
        }
        val whole = if (haze != null && p.measured > NIGHT) light.copyOf() else null
        haze?.find(judged, red, blue, columns, p.face)
        if (haze != null && judged !== light) for (i in light.indices) light[i] -= haze.at(i % columns * 4, i / columns * 4)
        if (haze != null && whole != null) sky = Sky(whole, red, blue, columns, p.measured, p.rotation, { x, y, v ->
            val k = (wb[0] + wb[1] + wb[2] + wb[3]) / 4f * p.exposureGain * (meta.shading?.gain(1, minOf(x, w - 1) / (w - 1f), minOf(y, h - 1) / (h - 1f)) ?: 1f)
            (meta.noiseS * v * k + meta.noiseO * k * k) / merged.frames / (Sky.CELL * Sky.CELL / 4)
        }, haze::at).takeIf { it.share > 0f }
        sky?.each(::mark)
        if (haze != null && p.face != null && p.spot == null) person = Person(p.face, light, red, blue, columns, w, h, haze)
        for (y in 0 until h - 1 step 4) for (x in 0 until w - 1 step 4) {
            val s = stops(light[y / 4 * columns + x / 4])
            add(x, y, s, person?.has(y / 4 * columns + x / 4) ?: 0f)
            tops[((s + 12f) * 4f).toInt().coerceIn(0, 67)]++
            if (judged !== light) dark[((stops(judged[y / 4 * columns + x / 4]) + 12f) * 4f).toInt().coerceIn(0, 67)]++
            if (p.spot != null && abs(x - p.spot.x * w) <= SPOT * w && abs(y - p.spot.y * h) <= SPOT * w) {
                spotSum += s
                spotCount++
            }
        }
        smooth()
    }

    // the darkest half percent of the scene becomes black, if it is dark enough to be meant as black
    var black = 0f
    var white = peak
    if (grid != null) {
        fun level(share: Float, of: IntArray = dark): Float {
            var left = (of.sum() * share).toInt()
            var bin = 0
            while (bin < 67 && left >= of[bin]) left -= of[bin++]
            return bin / 4f - 12f
        }
        val e = Exposure(dark, level(0.95f), p.localTone, p.auto, p.asked, if (spotCount > 0) (spotSum / spotCount).toFloat() else null, person, p.fixed, p.dim, sky)
        val s = level(0.005f)
        black = minOf(0.025f, 2f.pow(s + e.change(s)))
        e.dusk(black)
        grid.decide(haze, e::change)
        // room for the brightest light that is really there, plus a stop. The sensor's own limit lies far above it in the corners,
        // where the lens correction multiplies, and making room for that squeezes every highlight flat
        val top = minOf(peak, 2f.pow(level(0.998f, tops) + 1f))
        white = top * 2f.pow(e.change(stops(top)))
    }
    val range = Range(maxOf(1f, white), black)
    val blotches = if (p.denoise > 0f) Blotches(merged, meta, wb, p.denoise) else null
    if (blotches != null) sky?.leaveOut(blotches.light, blotches.columns, p.exposureGain)
    parallelChunks(h, STRIP) { from, until -> Strip(merged, meta, p, wb, from, until).run(out, grid, haze, range, blotches, sky) }
    return out
}

internal fun stops(v: Float) = log2(maxOf(v, 2.5e-4f))

/** Noise above a quarter of the light leaves nothing worth keeping: 4 x 4, as variance is squared. */
private const val MOSTLY_NOISE = 16f

/** How different the surroundings may be to count as alike, in the noise expected there. Twice as much where [MOSTLY_NOISE] is reached. */
private const val GENTLE = 1.5f

private const val STRIP = 64

/** Where the camera measured less than this, in seconds times ISO, it is too bright for a night sky. */
private const val NIGHT = 150f

/** Color goes over into white in the last 1 / [FADES] below the sensor's limit, the palest warm light in the last 1 / ([FADES] - [FADES_EARLIER]). */
private const val FADES = 1 / 0.15f
private const val FADES_EARLIER = FADES - 2f

/** Warm light only fades earlier where it is shown brighter than this. 1 is white in a picture without anything brighter. */
private const val ALMOST_WHITE = 0.45f

/** How much of its color pale warm light beside a lamp loses for every time white it is shown brighter than white. */
private const val WHITENS = 0.35f

/**
 * How much more red than blue a place has, as a share of its light. A cream wall stays below [WALL_WARMTH]. Golden, olive, tan and
 * deeper skin have more, so they keep their color when no face was found.
 */
private const val WALL_WARMTH = 0.40f
private const val SKIN_WARMTH = 0.48f

/**
 * How far green sits toward blue rather than red, as a share of the light: (red + blue - 2 green) / light. A cream wall is below
 * [WALL_CAST]. Pale and very pale skin are above [SKIN_CAST]. Golden and olive skin can sit below that, and are kept by [SKIN_WARMTH].
 */
private const val WALL_CAST = 0.00f
private const val SKIN_CAST = 0.06f

/** How much faster color comes back than light where haze was taken out. */
private const val VIVID = 1.5f
private const val MARGIN = 12

/** Twice this must fit in [MARGIN]. */
private const val AROUND = 6

/** A band of the picture with enough rows around it for every filter. */
private class Strip(
    private val merged: MergedRaw,
    private val m: RawMeta,
    private val p: DevelopParams,
    private val wb: FloatArray,
    private val from: Int,
    private val until: Int,
) {
    private val w = merged.image.width
    private val top = maxOf(0, from - MARGIN)
    private val bottom = minOf(merged.image.height, until + MARGIN + ((until + MARGIN) and 1))
    private val h = bottom - top
    private val green = (wb[1] + wb[2]) / 2f
    private val noiseGain = (wb[0] + 2f * green + wb[3]) / 4f

    private val first = firstFull(wb)

    fun run(out: PackedImage, grid: ToneGrid?, haze: Haze?, range: Range, blotches: Blotches?, sky: Sky?) {
        val bayer = balanced()
        val luma = FloatArray(w * h)
        val red = FloatArray(w * h)
        val blue = FloatArray(w * h)
        val px = FloatArray(3)
        for (y in 0 until h) for (x in 0 until w) {
            demosaicPixel(bayer, m.cfa, x, y, px)
            // the color that is full first is rebuilt from the two that still see a difference
            val u = x / (w - 1f)
            val v = (y + top) / (merged.image.height - 1f)
            val limit = planesOf[first].minOf { wb[it] * (m.shading?.gain(it, u, v) ?: 1f) }
            val others = (px[0] + px[1] + px[2] - px[first]) * 0.5f
            px[first] += maxOf(0f, others - px[first]) * smooth(0.9f, 1f, px[first] / limit)
            val i = y * w + x
            luma[i] = (px[0] + 2f * px[1] + px[2]) * 0.25f
            red[i] = px[0] - px[1]
            blue[i] = px[2] - px[1]
        }
        val clean = if (p.denoise > 0f) cleanLuma(luma) else luma
        if (blotches != null) cleanColor(luma, red, blue, blotches)

        if (sky != null && p.denoise > 0f) calm(sky, clean, red, blue)

        val around = if (grid != null && range.crisp > 0f) surroundings(luma, p.exposureGain) else null

        val c = m.colorMatrix
        for (row in from until until) for (x in 0 until w) {
            val i = (row - top) * w + x
            val full = fullAt(m, wb, x / (w - 1f), row / (merged.image.height - 1f))
            val spread = haze?.at(x, row) ?: 0f
            val redder = red[i] - spread / p.exposureGain * (haze?.red ?: 0f)
            val bluer = blue[i] - spread / p.exposureGain * (haze?.blue ?: 0f)
            var gain = p.exposureGain
            if (grid != null) {
                val own = stops(clean[i] * gain)
                val level = stops(clean[i] * gain - spread)
                val change = grid.change(x, row, level)
                val crisp = range.crisp * smooth(-1f, range.whiteStops, level + change)
                gain *= 2f.pow(change + crisp * (if (around == null) 0f else texture(around, x, i / w, own)).coerceIn(-1.5f, 1f))
            }
            // colors reach the sensor's limit one after another, so color has to fade out before the first one does
            val top = clean[i] - (redder + bluer) * 0.25f + maxOf(redder, bluer, 0f)
            // pale warm light, as on a wall beside a lamp, does so early, or a white shape with a hard edge lies on the wall. Blue sky and strong colors stay
            val share = top / full
            val warmth = (redder - bluer) / full
            // away from a lamp, or shown at a middle brightness as a face is, it would turn grey and not white
            val shown = 4f * (clean[i] * gain - ALMOST_WHITE)
            val beside = haze?.nearLampAt(x, row) ?: 0f
            val lamp = haze?.lamp ?: 0f
            // a cream wall is low on both counts. Pale skin is kept by the cast, golden and olive skin by red minus blue
            var pale = minOf(minOf(shown, beside), minOf(10f * warmth, 4f * share - 5f * warmth)).coerceIn(0f, 1f)
            val color = if (lamp > 0f) {
                val light = clean[i] * gain
                val own = maxOf(clean[i], 1e-6f)
                val skin = maxOf(smooth(WALL_WARMTH, SKIN_WARMTH, (redder - bluer) / own), smooth(WALL_CAST, SKIN_CAST, (redder + bluer) / own))
                pale *= 1f - skin
                // with darker frames the limit is far above white, and what a lamp makes that bright has to be white as well. Outside a window, a yellow wall in the sun stays yellow
                smooth(0f, 1f, minOf((1f - share) * (FADES - FADES_EARLIER * pale), 1f - WHITENS * lamp * pale * (light - 1f)))
            } else smooth(0f, 1f, (1f - share) * (FADES - FADES_EARLIER * pale))
            val g = clean[i] - (redder + bluer) * color * 0.25f
            val r = redder * color + g
            val b = bluer * color + g
            var lr = c[0] * r + c[1] * g + c[2] * b
            var lg = c[3] * r + c[4] * g + c[5] * b
            var lb = c[6] * r + c[7] * g + c[8] * b
            // where the sensor was full the picture is white, however bright the rest of it is
            val blown = smooth(0.9f, 1f, clean[i] / full)
            gain *= 1f + maxOf(0f, range.white / (gain * full) - 1f) * blown
            // pull out-of-range colors toward grey instead of clipping them to a wrong hue
            val y = maxOf(0f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb)
            val low = minOf(lr, lg, lb)
            if (low < 0f) {
                val k = y / (y - low)
                lr = y + (lr - y) * k
                lg = y + (lg - y) * k
                lb = y + (lb - y) * k
            }
            val left = maxOf(0f, 1f - (range.black / gain + spread / p.exposureGain) * (1f - blown) / maxOf(y, 1e-6f))
            // the color of the haze is gone already, so what is left has more than it seemed. Next to black it is mostly noise and fades
            val hue = minOf(1f, VIVID * left)
            px[0] = maxOf(0f, y * left + (lr - y) * hue) * gain
            px[1] = maxOf(0f, y * left + (lg - y) * hue) * gain
            px[2] = maxOf(0f, y * left + (lb - y) * hue) * gain
            displayColor(px, range.white, p.contrast, range.bend)
            out.data[row * w + x] = PackedImage.pack(px[0], px[1], px[2])
        }
    }

    /** Takes the noise out of the night sky. A star is far brighter than noise and stays. */
    private fun calm(sky: Sky, clean: FloatArray, red: FloatArray, blue: FloatArray) {
        for (y in from - top until until - top) for (x in 0 until w) {
            val here = sky.at(x, y + top)
            if (here == 0f) continue
            val i = y * w + x
            val apart = sky.look(0, x, y + top) / p.exposureGain - clean[i]
            val star = if (apart < 0f) smooth(9f, 16f, apart * apart * p.exposureGain * p.exposureGain / (sky.rough + 1e-12f)) else 0f
            val k = Sky.CALM * here * (1f - star)
            clean[i] += apart * k
            red[i] += (sky.look(1, x, y + top) / p.exposureGain - red[i]) * k
            blue[i] += (sky.look(2, x, y + top) / p.exposureGain - blue[i]) * k
        }
    }

    /** Average brightness in stops of the 13x13 pixels around each one, for the rows this strip looks at. */
    private fun surroundings(luma: FloatArray, gain: Float): FloatArray {
        val out = FloatArray(w * h)
        for (y in maxOf(0, from - top - AROUND)..minOf(h - 1, until - top - 1 + AROUND)) for (x in 0 until w) {
            val rows = maxOf(0, y - AROUND)..minOf(h - 1, y + AROUND)
            val columns = maxOf(0, x - AROUND)..minOf(w - 1, x + AROUND)
            var sum = 0f
            for (j in rows) for (i in columns) sum += luma[j * w + i]
            out[y * w + x] = stops(sum / ((rows.last - rows.first + 1) * (columns.last - columns.first + 1)) * gain)
        }
        return out
    }

    /**
     * How far a pixel stands out from all four areas that touch it with a corner. In gravel that is most of its difference.
     * Beside an edge one of the four lies on the pixel's own side, so nothing stands out and no halo can grow.
     */
    private fun texture(around: FloatArray, x: Int, y: Int, own: Float): Float {
        val left = maxOf(0, x - AROUND)
        val right = minOf(w - 1, x + AROUND)
        val up = maxOf(0, y - AROUND) * w
        val down = minOf(h - 1, y + AROUND) * w
        val low = minOf(minOf(around[up + left], around[up + right]), minOf(around[down + left], around[down + right]))
        val high = maxOf(maxOf(around[up + left], around[up + right]), maxOf(around[down + left], around[down + right]))
        return maxOf(0f, own - high) + minOf(0f, own - low)
    }

    private fun balanced(): BayerImage {
        val out = FloatArray(w * h)
        val total = merged.image.height
        for (y in 0 until h) for (x in 0 until w) {
            val full = fullAt(m, wb, x / (w - 1f), (y + top) / (total - 1f))
            val plane = m.cfa.plane(x, y + top)
            val shade = m.shading?.gain(plane, x / (w - 1f), (y + top) / (total - 1f)) ?: 1f
            // the last two colors clip together, so blown highlights stay white
            out[y * w + x] = minOf(full, merged.image.data[(y + top) * w + x] * wb[plane] * shade)
        }
        return BayerImage(w, h, out)
    }

    private fun variance(signal: Float, x: Int, y: Int): Float {
        val frames = merged.weights?.get(((y + top) / 2) * (w / 2) + minOf(x / 2, w / 2 - 1)) ?: merged.frames
        val shade = m.shading?.gain(1, x / (w - 1f), (y + top) / (merged.image.height - 1f)) ?: 1f
        val k = noiseGain * shade
        return (m.noiseS * maxOf(signal, 0f) * k + m.noiseO * k * k) / frames
    }

    /** Averages nearby pixels whose surroundings look the same within the expected noise. */
    private fun cleanLuma(luma: FloatArray): FloatArray {
        val smooth = FloatArray(luma.size)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (j in maxOf(0, y - 1)..minOf(h - 1, y + 1)) for (i in maxOf(0, x - 1)..minOf(w - 1, x + 1)) s += luma[j * w + i]
            smooth[y * w + x] = s / ((minOf(h - 1, y + 1) - maxOf(0, y - 1) + 1) * (minOf(w - 1, x + 1) - maxOf(0, x - 1) + 1))
        }
        val out = luma.copyOf()
        val radius = 3
        for (y in from - top until until - top) for (x in 0 until w) {
            val at = y * w + x
            val here = smooth[at]
            val expected = variance(here, x, y)
            // dark enough to be mostly noise: there is nothing to keep
            val lost = minOf(1f, MOSTLY_NOISE * expected / (here * here + 1e-12f))
            val limit = 1f / (GENTLE * (1f + lost * lost * lost * lost) * p.denoise * expected + 1e-12f)
            var sum = luma[at]
            var weights = 1f
            for (j in maxOf(0, y - radius)..minOf(h - 1, y + radius)) for (i in maxOf(0, x - radius)..minOf(w - 1, x + radius)) {
                val k = j * w + i
                val d = smooth[k] - here
                val t = 1f - d * d * limit
                if (t > 0f && k != at) {
                    sum += luma[k] * t
                    weights += t
                }
            }
            // half of the untouched pixel stays: fine grain looks better than skin and wood without texture
            val mix = 0.3f + 0.35f * p.denoise
            out[at] = luma[at] + (sum / weights - luma[at]) * (mix + (1f - mix) * lost)
        }
        return out
    }

    /** Color noise is uglier than brightness noise and color detail matters less, so this reaches further. */
    private fun cleanColor(luma: FloatArray, red: FloatArray, blue: FloatArray, blotches: Blotches) {
        val hw = w / 2
        val hh = h / 2
        val l = FloatArray(hw * hh)
        val r = FloatArray(hw * hh)
        val b = FloatArray(hw * hh)
        for (y in 0 until hh) for (x in 0 until hw) {
            val i = 2 * y * w + 2 * x
            val o = y * hw + x
            l[o] = (luma[i] + luma[i + 1] + luma[i + w] + luma[i + w + 1]) * 0.25f
            r[o] = (red[i] + red[i + 1] + red[i + w] + red[i + w + 1]) * 0.25f
            b[o] = (blue[i] + blue[i + 1] + blue[i + w] + blue[i + w + 1]) * 0.25f
        }
        val r2 = FloatArray(hw * hh)
        val b2 = FloatArray(hw * hh)
        val radius = 4
        for (y in 0 until hh) for (x in 0 until hw) {
            val at = y * hw + x
            val noise = variance(l[at], 2 * x, 2 * y)
            val limit = 1f / (12f * p.denoise * noise + 1e-12f)
            var sr = 0f
            var sb = 0f
            var weights = 0f
            for (j in maxOf(0, y - radius)..minOf(hh - 1, y + radius)) for (i in maxOf(0, x - radius)..minOf(hw - 1, x + radius)) {
                val k = j * hw + i
                val dl = l[k] - l[at]
                val dr = r[k] - r[at]
                val db = b[k] - b[at]
                val t = 1f - (dl * dl + 0.35f * (dr * dr + db * db)) * limit
                if (t > 0f) {
                    sr += r[k] * t
                    sb += b[k] * t
                    weights += t
                }
            }
            r2[at] = sr / weights
            b2[at] = sb / weights
            blotches.settle(x, y + top / 2, noise, r2, b2, at)
        }
        borrow(l, r, b, hw, hh, r2, b2)
        for (y in from - top until until - top) for (x in 0 until w) {
            val fx = ((x - 0.5f) / 2f).coerceIn(0f, hw - 1f)
            val fy = ((y - 0.5f) / 2f).coerceIn(0f, hh - 1f)
            val x0 = fx.toInt()
            val y0 = fy.toInt()
            val x1 = minOf(x0 + 1, hw - 1)
            val y1 = minOf(y0 + 1, hh - 1)
            val ax = fx - x0
            val ay = fy - y0
            fun mix(a: FloatArray): Float {
                val t = a[y0 * hw + x0] + (a[y0 * hw + x1] - a[y0 * hw + x0]) * ax
                val u = a[y1 * hw + x0] + (a[y1 * hw + x1] - a[y1 * hw + x0]) * ax
                return t + (u - t) * ay
            }
            red[y * w + x] = mix(r2)
            blue[y * w + x] = mix(b2)
        }
    }

    /**
     * A thin hair or a net before a bright window is a mix of both, and as each color comes from another place it turns green or purple.
     * Such an edge has no color to tell: it gets that of all the light around, so white beside a window and blue beside the sky.
     * [l], [r] and [b] are blocks of four pixels before their noise was taken out, [red] and [blue] after it.
     */
    private fun borrow(l: FloatArray, r: FloatArray, b: FloatArray, hw: Int, hh: Int, red: FloatArray, blue: FloatArray) {
        for (y in 0 until hh) for (x in 0 until hw) {
            var high = 0f
            var dark = Float.MAX_VALUE
            for (j in maxOf(0, y - 1)..minOf(hh - 1, y + 1)) for (i in maxOf(0, x - 1)..minOf(hw - 1, x + 1)) {
                high = maxOf(high, l[j * hw + i])
                dark = minOf(dark, l[j * hw + i])
            }
            val edge = smooth(0.3f, 0.6f, (high - dark) / (high + dark + 1e-6f)) * smooth(0.5f, 1.2f, high * p.exposureGain)
            if (edge == 0f) continue
            var all = 0f
            var allRed = 0f
            var allBlue = 0f
            for (j in -2..2) for (i in -2..2) {
                val k = (y + j).coerceIn(0, hh - 1) * hw + (x + i).coerceIn(0, hw - 1)
                all += l[k]
                allRed += r[k]
                allBlue += b[k]
            }
            // what comes close to the sensor's limit has lost its color, green first
            val full = wb[1] * (m.shading?.gain(1, 2 * x / (w - 1f), (2 * y + top) / (merged.image.height - 1f)) ?: 1f)
            val at = y * hw + x
            val share = (1f - smooth(0.4f, 0.8f, high / full)) * l[at] / (all + 1e-6f)
            // this may take color away but never adds any
            red[at] += ((allRed * share).coerceIn(-abs(red[at]), abs(red[at])) - red[at]) * edge
            blue[at] += ((allBlue * share).coerceIn(-abs(blue[at]), abs(blue[at])) - blue[at]) * edge
        }
    }
}
