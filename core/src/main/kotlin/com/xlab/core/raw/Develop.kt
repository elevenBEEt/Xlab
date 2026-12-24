package com.xlab.core.raw

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import kotlin.math.log2
import kotlin.math.pow

data class DevelopParams(
    val exposureGain: Float = 1f,
    val localTone: Float = 0f,
    val denoise: Float = 0.6f,
    val contrast: Float = 0.3f,
)

private const val KNEE = 0.6f

/** Linear light to display value. [white] is the brightest light that still shows detail. */
fun displayTone(x: Float, white: Float, contrast: Float): Float {
    val v = x.coerceIn(0f, white)
    val rolled = if (white <= 1f || v <= KNEE) v / minOf(white, 1f) else {
        // starts with slope 1 at the knee and reaches 1 at white
        1f - (1f - KNEE) * (1f - (v - KNEE) / (white - KNEE)).pow((white - KNEE) / (1f - KNEE))
    }
    val s = if (rolled <= 0.0031308f) 12.92f * rolled else 1.055f * rolled.pow(1f / 2.4f) - 0.055f
    return (s + (s * s * (3f - 2f * s) - s) * contrast).coerceIn(0f, 1f)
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
            floatArrayOf(p.exposureGain, p.localTone, p.denoise, p.contrast), out.data,
        )
        return out
    }
    val white = maxOf(1f, p.exposureGain)

    val grid = if (p.localTone <= 0f) null else ToneGrid(w, h, maxOf(16, maxOf(w, h) / 48)).apply {
        for (y in 0 until h - 1 step 4) for (x in 0 until w - 1 step 4) {
            var v = 0f
            for (j in 0..1) for (i in 0..1) {
                val plane = meta.cfa.plane(x + i, y + j)
                val shade = meta.shading?.gain(plane, x / (w - 1f), y / (h - 1f)) ?: 1f
                v += minOf(1f, src.data[(y + j) * w + x + i] * wb[plane] * shade) * 0.25f
            }
            add(x, y, stops(v * p.exposureGain))
        }
        smooth()
    }

    parallelChunks(h, STRIP) { from, until -> Strip(merged, meta, p, wb, from, until).run(out, grid, white) }
    return out
}

private fun stops(v: Float) = log2(maxOf(v, 2.5e-4f))

private const val STRIP = 64
private const val MARGIN = 12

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

    fun run(out: PackedImage, grid: ToneGrid?, white: Float) {
        val bayer = balanced()
        val luma = FloatArray(w * h)
        val red = FloatArray(w * h)
        val blue = FloatArray(w * h)
        val px = FloatArray(3)
        for (y in 0 until h) for (x in 0 until w) {
            demosaicPixel(bayer, m.cfa, x, y, px)
            val i = y * w + x
            luma[i] = (px[0] + 2f * px[1] + px[2]) / 4f
            red[i] = px[0] - px[1]
            blue[i] = px[2] - px[1]
        }
        val clean = if (p.denoise > 0f) cleanLuma(luma) else luma
        if (p.denoise > 0f) cleanColor(luma, red, blue)

        val c = m.colorMatrix
        for (row in from until until) for (x in 0 until w) {
            val i = (row - top) * w + x
            val g = clean[i] - (red[i] + blue[i]) / 4f
            val r = red[i] + g
            val b = blue[i] + g
            var lr = c[0] * r + c[1] * g + c[2] * b
            var lg = c[3] * r + c[4] * g + c[5] * b
            var lb = c[6] * r + c[7] * g + c[8] * b
            var gain = p.exposureGain
            if (grid != null) {
                val base = grid.base(x, row, stops(clean[i] * gain))
                // dark areas come up by up to 60 % of their distance to middle grey, bright ones down by half that
                val pull = if (base < MIDDLE) 0.45f else 0.3f
                gain *= 2f.pow((MIDDLE - base) * pull * p.localTone)
            }
            // pull out-of-range colors toward grey instead of clipping them to a wrong hue
            val y = maxOf(0f, 0.2126f * lr + 0.7152f * lg + 0.0722f * lb)
            val low = minOf(lr, lg, lb)
            if (low < 0f) {
                val k = y / (y - low)
                lr = y + (lr - y) * k
                lg = y + (lg - y) * k
                lb = y + (lb - y) * k
            }
            out.data[row * w + x] = PackedImage.pack(
                displayTone(lr * gain, white, p.contrast),
                displayTone(lg * gain, white, p.contrast),
                displayTone(lb * gain, white, p.contrast),
            )
        }
    }

    private fun balanced(): BayerImage {
        val out = FloatArray(w * h)
        val total = merged.image.height
        for (y in 0 until h) for (x in 0 until w) {
            val plane = m.cfa.plane(x, y + top)
            val shade = m.shading?.gain(plane, x / (w - 1f), (y + top) / (total - 1f)) ?: 1f
            // everything clips together, so blown highlights stay white
            out[y * w + x] = minOf(1f, merged.image.data[(y + top) * w + x] * wb[plane] * shade)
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
            val limit = 1f / (3f * p.denoise * variance(here, x, y) + 1e-12f)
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
            out[at] = luma[at] + (sum / weights - luma[at]) * minOf(1f, 0.3f + 0.7f * p.denoise)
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
