package com.xlab.core.raw

import kotlin.math.abs

/** Noise above a quarter of the light leaves nothing worth keeping: 4 x 4, as variance is squared. */
internal const val MOSTLY_NOISE = 16f

/** How different the surroundings may be to count as alike, in the noise expected there. Twice as much where [MOSTLY_NOISE] is reached. */
internal const val GENTLE = 1.5f

/** Averages nearby pixels whose surroundings look the same within the expected noise. */
internal fun cleanLuma(
    luma: FloatArray,
    w: Int,
    h: Int,
    from: Int,
    until: Int,
    top: Int,
    denoise: Float,
    variance: (Float, Int, Int) -> Float,
): FloatArray {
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
        val limit = 1f / (GENTLE * (1f + lost * lost * lost * lost) * denoise * expected + 1e-12f)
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
        val mix = 0.3f + 0.35f * denoise
        out[at] = luma[at] + (sum / weights - luma[at]) * (mix + (1f - mix) * lost)
    }
    return out
}

/** Color noise is uglier than brightness noise and color detail matters less, so this reaches further. */
internal fun cleanColor(
    luma: FloatArray,
    red: FloatArray,
    blue: FloatArray,
    blotches: Blotches,
    w: Int,
    h: Int,
    from: Int,
    until: Int,
    top: Int,
    denoise: Float,
    exposureGain: Float,
    variance: (Float, Int, Int) -> Float,
    fullGreen: (Int, Int) -> Float,
) {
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
        val limit = 1f / (12f * denoise * noise + 1e-12f)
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
    borrow(l, r, b, hw, hh, r2, b2, exposureGain, fullGreen)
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
private fun borrow(
    l: FloatArray,
    r: FloatArray,
    b: FloatArray,
    hw: Int,
    hh: Int,
    red: FloatArray,
    blue: FloatArray,
    exposureGain: Float,
    fullGreen: (Int, Int) -> Float,
) {
    for (y in 0 until hh) for (x in 0 until hw) {
        var high = 0f
        var dark = Float.MAX_VALUE
        for (j in maxOf(0, y - 1)..minOf(hh - 1, y + 1)) for (i in maxOf(0, x - 1)..minOf(hw - 1, x + 1)) {
            high = maxOf(high, l[j * hw + i])
            dark = minOf(dark, l[j * hw + i])
        }
        val edge = smooth(0.3f, 0.6f, (high - dark) / (high + dark + 1e-6f)) * smooth(0.5f, 1.2f, high * exposureGain)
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
        val full = fullGreen(x, y)
        val at = y * hw + x
        val share = (1f - smooth(0.4f, 0.8f, high / full)) * l[at] / (all + 1e-6f)
        // this may take color away but never adds any
        red[at] += ((allRed * share).coerceIn(-abs(red[at]), abs(red[at])) - red[at]) * edge
        blue[at] += ((allBlue * share).coerceIn(-abs(blue[at]), abs(blue[at])) - blue[at]) * edge
    }
}

/** Takes the noise out of the night sky. A star is far brighter than noise and stays. */
internal fun calmSky(sky: Sky, clean: FloatArray, red: FloatArray, blue: FloatArray, w: Int, from: Int, until: Int, top: Int, exposureGain: Float) {
    for (y in from - top until until - top) for (x in 0 until w) {
        val here = sky.at(x, y + top)
        if (here == 0f) continue
        val i = y * w + x
        val apart = sky.look(0, x, y + top) / exposureGain - clean[i]
        val star = if (apart < 0f) smooth(9f, 16f, apart * apart * exposureGain * exposureGain / (sky.rough + 1e-12f)) else 0f
        val k = Sky.CALM * here * (1f - star)
        clean[i] += apart * k
        red[i] += (sky.look(1, x, y + top) / exposureGain - red[i]) * k
        blue[i] += (sky.look(2, x, y + top) / exposureGain - blue[i]) * k
    }
}
