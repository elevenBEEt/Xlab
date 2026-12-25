package com.xlab.core.raw

import com.xlab.core.NativeImage
import com.xlab.core.face.Area
import com.xlab.core.parallelChunks
import kotlin.math.abs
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
)

/** A place on the picture as the sensor sees it, each from 0 to 1. */
data class Spot(val x: Float, val y: Float)

/** How far around a [Spot] counts, of the picture's width. The camera measures a square of the same size. */
private const val SPOT = 0.05f

/**
 * How much a photo may decide for itself, see [DevelopParams.auto], from what the camera measured. In the dark, dark is how
 * it should look, and lifting it shows more noise than scene.
 */
fun autoFor(exposureNs: Long, iso: Int): Float {
    // from an evening room to a street at night
    val dark = log2(exposureNs * 1e-9 * iso / 16) / log2(106.0 / 16)
    return 1f - 0.5f * dark.toFloat().coerceIn(0f, 1f)
}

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

/** Average brightness around a point, counting only neighbors of similar brightness, in stops. */
private class ToneGrid(private val width: Int, private val height: Int, private val cell: Int) {
    private val columns = width / cell + 3
    private val rows = height / cell + 3
    private var sum = FloatArray(columns * rows * BINS)
    private var count = FloatArray(columns * rows * BINS)

    fun add(x: Int, y: Int, stops: Float) {
        val i = (((y + cell / 2) / cell + 0) * columns + (x + cell / 2) / cell) * BINS + (stops - LOWEST + 0.5f).toInt().coerceIn(0, BINS - 1)
        sum[i] += stops
        count[i] += 1f
    }

    fun smooth() {
        for (stride in intArrayOf(BINS, columns * BINS)) repeat(2) {
            sum = blur(sum, stride)
            count = blur(count, stride)
        }
        sum = blurBins(sum)
        count = blurBins(count)
    }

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

    fun base(x: Int, y: Int, stops: Float): Float {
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
        return if (c > 1e-3f) s / c else stops
    }

    companion object {
        const val LOWEST = -12f
        const val BINS = 17
    }
}

private const val MIDDLE = -2.47f // middle grey, 0.18, in stops

/** How much local tone changes light whose surroundings measure [base] stops: dark comes up by [lift] per stop, bright comes down by [squeeze]. */
private fun pull(base: Float, lift: Float, squeeze: Float): Float {
    // anything more than four stops under middle grey is meant to be dark and gets no extra help
    val away = minOf(MIDDLE - base, 4f)
    return 2f.pow(away * (if (away > 0f) lift else squeeze))
}

private const val BRIGHT = -0.515f // 0.7, in stops: where the brightest large areas should end up

/** The brighter the bright areas of the scene, the more they have to come down to keep their color and detail. */
private fun squeezeFor(bright: Float, localTone: Float) =
    minOf(0.8f, 2f * localTone * (1f - (BRIGHT - MIDDLE) / maxOf(bright - MIDDLE, 1e-3f)).coerceIn(0.15f, 0.55f))

/**
 * Decides how bright the picture becomes from the light in it, [dark] being how many samples lie in each quarter of a stop from -12 on.
 * A camera's reading aims at grey, so it makes a pale hall glare and leaves what stands before a bright sky black. A third of
 * how much a scene differs from an ordinary one stays, or snow and night would both turn grey.
 */
private class Exposure(dark: IntArray, bright: Float, localTone: Float, auto: Float, asked: Float, spot: Float?, face: Float?, fixed: Boolean) {
    var lift: Float
        private set
    var squeeze = squeezeFor(bright, localTone)
        private set
    var boost: Float
        private set

    init {
        // a few black or blown out places say little about the rest
        fun average(of: (Float) -> Float) = dark.indices.sumOf { (of(((it + 0.5f) / 4f - 12f - asked).coerceIn(-8f, 0f)) * dark[it]).toDouble() }.toFloat() / dark.sum()
        val seen = average { it }
        // the darker the scene is for its bright parts, the more its shadows need
        lift = if (fixed) 0f else minOf(0.6f, localTone * (0.45f + 1.3f * auto * ((-2.4f - seen) / 1.5f).coerceIn(0f, 1f)))
        val aim = seen + auto * (-1.9f + (seen + 2.3f) / 3f - seen) + asked
        val wish = aim - average { it + asked + log2(pull(it + asked, lift, squeeze)) }
        // the bright areas have to end up light enough to look like white paint, but not past white
        val now = 2f.pow(bright - asked) * pull(bright, lift, squeeze)
        // a tap makes the camera read that one place, which may be further from what the whole scene needs
        val scene = maxOf(minOf(2f.pow(wish.coerceIn(-0.75f, if (spot == null) 1.15f else 3f)), maxOf(1f, 1.7f / now)), minOf(0.41f / now, 1.5f))
        // the tapped place has to end up between a dark coat and a light wall. Most already do, as people tap to focus
        val shown = if (spot == null) -2f else spot - asked + log2(pull(spot, lift, squeeze) * scene)
        boost = if (fixed) 1f else scene * 2f.pow((shown.coerceIn(-2.8f, -0.9f) - shown).coerceIn(-0.7f, 1f))
        if (face != null && spot == null && !fixed) light(face, face - asked + log2(pull(face, lift, squeeze) * boost), log2(0.7f / (now * boost)))
    }

    /**
     * Puts a face of [base] stops, now shown at [shown], where it looks well lit. Half of it is done to all shadows or all bright areas
     * and half to the whole picture: only the one would look flat, only the other would lose the window behind or the room around.
     * Where the bright areas have less than that [left] before they turn white, the shadows do more.
     */
    private fun light(base: Float, shown: Float, left: Float) {
        val missing = (shown.coerceIn(FACE_LEAST, FACE_MOST) - shown).coerceIn(-0.9f, 1.6f)
        val away = minOf(MIDDLE - base, 4f)
        var done = 0f
        if (missing > 0f && away > 0.3f) {
            val more = minOf(maxOf(0.8f - lift, 0f), (missing - minOf(missing / 2f, maxOf(left, 0f))) / away)
            lift += more
            done = more * away
        } else if (missing < 0f && away < -0.3f) {
            val more = minOf(maxOf(0.8f - squeeze, 0f), missing / 2f / away)
            squeeze += more
            done = more * away
        }
        boost *= 2f.pow((missing - done).coerceIn(-0.9f, maxOf(left, 0f) + 0.5f))
    }
}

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

private fun smooth(from: Float, to: Float, x: Float): Float {
    val t = ((x - from) / (to - from)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private val planesOf = arrayOf(intArrayOf(0), intArrayOf(1, 2), intArrayOf(3))

/** The color that reaches the sensor's limit first, usually green. */
private fun firstFull(wb: FloatArray) = if (minOf(wb[1], wb[2]) <= minOf(wb[0], wb[3])) 1 else if (wb[0] <= wb[3]) 0 else 2

/** The brightest value the other two colors can still show here. Past it nothing is left to rebuild light from. */
private fun fullAt(m: RawMeta, wb: FloatArray, u: Float, v: Float): Float {
    val first = planesOf[firstFull(wb)]
    return (0..3).filter { it !in first }.minOf { wb[it] * (m.shading?.gain(it, u, v) ?: 1f) }
}

/** Limits that hold for the whole picture. */
private class Range(val white: Float, val black: Float, val lift: Float, val squeeze: Float, val boost: Float) {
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
    val out = PackedImage(w, h)
    if (native) {
        NativeImage.develop(
            src.data, w, h, merged.frames, merged.weights, IntArray(4) { meta.cfa.channel(it % 2, it / 2) }, IntArray(4) { meta.cfa.plane(it % 2, it / 2) }, wb,
            meta.colorMatrix, meta.noiseS, meta.noiseO, meta.shading?.columns ?: 0, meta.shading?.rows ?: 0, meta.shading?.gains,
            floatArrayOf(p.exposureGain, p.localTone, p.denoise, p.contrast, p.auto, p.asked, p.spot?.x ?: -1f, p.spot?.y ?: -1f, if (p.fixed) 1f else 0f, p.face?.left ?: 0f, p.face?.top ?: 0f, p.face?.right ?: 0f, p.face?.bottom ?: 0f), out.data,
        )
        return out
    }
    val map = meta.shading
    val peak = p.exposureGain * if (map == null) fullAt(meta, wb, 0f, 0f) else (0 until map.columns * map.rows).maxOf { i -> (0..3).filter { it !in planesOf[firstFull(wb)] }.minOf { wb[it] * map.gains[i * 4 + it] } }
    val dark = IntArray(68)
    var spotSum = 0.0
    var spotCount = 0
    var faceSum = 0.0
    var faceCount = 0

    val grid = if (p.localTone <= 0f) null else ToneGrid(w, h, maxOf(16, maxOf(w, h) / 48)).apply {
        for (y in 0 until h - 1 step 4) for (x in 0 until w - 1 step 4) {
            var v = 0f
            val full = fullAt(meta, wb, x / (w - 1f), y / (h - 1f))
            for (j in 0..1) for (i in 0..1) {
                val plane = meta.cfa.plane(x + i, y + j)
                val shade = meta.shading?.gain(plane, x / (w - 1f), y / (h - 1f)) ?: 1f
                v += minOf(full, src.data[(y + j) * w + x + i] * wb[plane] * shade) * 0.25f
            }
            val s = stops(v * p.exposureGain)
            add(x, y, s)
            dark[((s + 12f) * 4f).toInt().coerceIn(0, 67)]++
            if (p.spot != null && abs(x - p.spot.x * w) <= SPOT * w && abs(y - p.spot.y * h) <= SPOT * w) {
                spotSum += s
                spotCount++
            }
            if (p.face != null && x >= p.face.left * w && x < p.face.right * w && y >= p.face.top * h && y < p.face.bottom * h) {
                faceSum += s
                faceCount++
            }
        }
        smooth()
    }

    // the darkest half percent of the scene becomes black, if it is dark enough to be meant as black
    var black = 0f
    var white = peak
    var lift = 0f
    var squeeze = 0f
    var boost = 1f
    if (grid != null) {
        fun level(share: Float): Float {
            var left = (dark.sum() * share).toInt()
            var bin = 0
            while (bin < 67 && left >= dark[bin]) left -= dark[bin++]
            return bin / 4f - 12f
        }
        val e = Exposure(dark, level(0.95f), p.localTone, p.auto, p.asked, if (spotCount > 0) (spotSum / spotCount).toFloat() else null, if (faceCount > 0) (faceSum / faceCount).toFloat() else null, p.fixed)
        lift = e.lift
        squeeze = e.squeeze
        boost = e.boost
        val s = level(0.005f)
        black = minOf(0.025f, 2f.pow(s) * pull(s, lift, squeeze) * boost)
        // room for the brightest light that is really there, plus a stop. The sensor's own limit lies far above it in the corners,
        // where the lens correction multiplies, and making room for that squeezes every highlight flat
        val top = minOf(peak, 2f.pow(level(0.998f) + 1f))
        white = top * pull(stops(top), lift, squeeze) * boost
    }
    val range = Range(maxOf(1f, white), black, lift, squeeze, boost)
    parallelChunks(h, STRIP) { from, until -> Strip(merged, meta, p, wb, from, until).run(out, grid, range) }
    return out
}

private fun stops(v: Float) = log2(maxOf(v, 2.5e-4f))

/** Noise above a quarter of the light leaves nothing worth keeping: 4 x 4, as variance is squared. */
private const val MOSTLY_NOISE = 16f

private const val STRIP = 64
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

    fun run(out: PackedImage, grid: ToneGrid?, range: Range) {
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
            val others = (px[0] + px[1] + px[2] - px[first]) / 2f
            px[first] += maxOf(0f, others - px[first]) * smooth(0.9f, 1f, px[first] / limit)
            val i = y * w + x
            luma[i] = (px[0] + 2f * px[1] + px[2]) / 4f
            red[i] = px[0] - px[1]
            blue[i] = px[2] - px[1]
        }
        val clean = if (p.denoise > 0f) cleanLuma(luma) else luma
        if (p.denoise > 0f) cleanColor(luma, red, blue)

        val around = if (grid != null && range.crisp > 0f) surroundings(luma, p.exposureGain) else null

        val c = m.colorMatrix
        for (row in from until until) for (x in 0 until w) {
            val i = (row - top) * w + x
            val full = fullAt(m, wb, x / (w - 1f), row / (merged.image.height - 1f))
            // colors reach the sensor's limit one after another, so color has to fade out before the first one does
            val top = clean[i] - (red[i] + blue[i]) / 4f + maxOf(red[i], blue[i], 0f)
            val color = 1f - smooth(0.85f, 1f, top / full)
            val g = clean[i] - (red[i] + blue[i]) * color / 4f
            val r = red[i] * color + g
            val b = blue[i] * color + g
            var lr = c[0] * r + c[1] * g + c[2] * b
            var lg = c[3] * r + c[4] * g + c[5] * b
            var lb = c[6] * r + c[7] * g + c[8] * b
            var gain = p.exposureGain
            if (grid != null) {
                val own = stops(clean[i] * gain)
                val base = grid.base(x, row, own)
                val change = pull(base, range.lift, range.squeeze) * range.boost
                val crisp = range.crisp * smooth(-1f, range.whiteStops, base + log2(change))
                gain *= change * 2f.pow(crisp * (if (around == null) 0f else texture(around, x, i / w, own)).coerceIn(-1.5f, 1f))
            }
            // where the sensor was full the picture is white, however bright the rest of it is
            gain *= 1f + maxOf(0f, range.white / (gain * full) - 1f) * smooth(0.9f, 1f, clean[i] / full)
            // pull out-of-range colors toward grey instead of clipping them to a wrong hue
            val y = maxOf(0f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb)
            val low = minOf(lr, lg, lb)
            if (low < 0f) {
                val k = y / (y - low)
                lr = y + (lr - y) * k
                lg = y + (lg - y) * k
                lb = y + (lb - y) * k
            }
            gain *= maxOf(0f, 1f - range.black / maxOf(y * gain, 1e-6f))
            px[0] = lr * gain
            px[1] = lg * gain
            px[2] = lb * gain
            displayColor(px, range.white, p.contrast, range.bend)
            out.data[row * w + x] = PackedImage.pack(px[0], px[1], px[2])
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
            val limit = 1f / (3f * p.denoise * expected + 1e-12f)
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
            // some of the untouched pixel stays for texture, except where it is dark enough to be mostly noise
            val mix = minOf(1f, 0.3f + 0.7f * p.denoise)
            out[at] = luma[at] + (sum / weights - luma[at]) * (mix + (1f - mix) * minOf(1f, MOSTLY_NOISE * expected / (here * here + 1e-12f)))
        }
        return out
    }

    /** Color noise is uglier than brightness noise and color detail matters less, so this reaches further. */
    private fun cleanColor(luma: FloatArray, red: FloatArray, blue: FloatArray) {
        val hw = w / 2
        val hh = h / 2
        val l = FloatArray(hw * hh)
        val r = FloatArray(hw * hh)
        val b = FloatArray(hw * hh)
        for (y in 0 until hh) for (x in 0 until hw) {
            val i = 2 * y * w + 2 * x
            val o = y * hw + x
            l[o] = (luma[i] + luma[i + 1] + luma[i + w] + luma[i + w + 1]) / 4f
            r[o] = (red[i] + red[i + 1] + red[i + w] + red[i + w + 1]) / 4f
            b[o] = (blue[i] + blue[i + 1] + blue[i + w] + blue[i + w + 1]) / 4f
        }
        val r2 = FloatArray(hw * hh)
        val b2 = FloatArray(hw * hh)
        val radius = 4
        for (y in 0 until hh) for (x in 0 until hw) {
            val at = y * hw + x
            val limit = 1f / (12f * p.denoise * variance(l[at], 2 * x, 2 * y) + 1e-12f)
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
        }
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
}
