package com.xlab.core.edit

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** How large the largest blur is, as part of the longer side. */
private const val LARGEST = 0.022f
private const val WAYS = 96

/** How much each place is out of focus, from 0 to 1. */
fun focusOf(b: Blur, src: PackedImage): Drawn {
    val less = minOf(1f, 500f / maxOf(src.width, src.height))
    val out = Drawn(maxOf(1, (src.width * less).toInt()), maxOf(1, (src.height * less).toInt()))
    val w = out.width
    val h = out.height
    val long = maxOf(w, h).toFloat()
    val (p0, p1, p2, p3) = b.ramp
    fun ramp(d: Float): Float {
        fun rise(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
        return if (d < p1) 1f - rise((d - p0) / maxOf(p1 - p0, 1e-4f)) else if (d <= p2) 0f else rise((d - p2) / maxOf(p3 - p2, 1e-4f))
    }
    for (y in 0 until h) for (x in 0 until w) {
        val d = if (b.round) maxOf(0f, roundAway(b.v, x + 0.5f, y + 0.5f, w, h, long) - 1f).let { it / (it + 1f) } else {
            val dx = (b.v[2] - b.v[0]) * w
            val dy = (b.v[3] - b.v[1]) * h
            (((x + 0.5f - b.v[0] * w) * dx + (y + 0.5f - b.v[1] * h) * dy) / maxOf(dx * dx + dy * dy, 1f)).coerceIn(0f, 1f)
        }
        // around a round place there is only farther, never nearer
        out.v[y * w + x] = if (b.round) ramp(maxOf(d, p1)) else ramp(d)
    }
    if (b.more.isNotEmpty()) drawn(b.more, src).let { more -> put(out, more, src) { old, m -> old + (1f - old) * m } }
    if (b.sharp.isNotEmpty()) drawn(b.sharp, src).let { sharp -> put(out, sharp, src) { old, s -> old * (1f - s) } }
    return out
}

private fun put(to: Drawn, from: Drawn, src: PackedImage, mix: (Float, Float) -> Float) {
    val row = FloatArray(src.width)
    for (y in 0 until to.height) {
        from.row(minOf(src.height - 1, y * src.height / to.height), src, row)
        for (x in 0 until to.width) to.v[y * to.width + x] = mix(to.v[y * to.width + x], row[minOf(src.width - 1, x * src.width / to.width)])
    }
}

/** Where the light of one point goes, as x, y and how much, inside of a circle of 1. */
internal fun waysOf(b: Bokeh): FloatArray = FloatArray(3 * WAYS).also { o ->
    for (k in 0 until WAYS) {
        // evenly spread, like the seeds of a sunflower
        val t = sqrt((k + 0.5f) / WAYS)
        val r = if (b == Bokeh.RING) sqrt(0.45f + 0.55f * (k + 0.5f) / WAYS) else t
        val a = k * 2.3999632f
        var far = r
        if (b == Bokeh.BLADES) {
            val each = 2 * PI.toFloat() / 5
            val off = (a + PI.toFloat() / 2) % each - each / 2
            // the straight edge between two corners
            far *= cos(each / 2) / cos(off)
        }
        o[3 * k] = far * cos(a)
        o[3 * k + 1] = far * sin(a)
        o[3 * k + 2] = if (b == Bokeh.BUBBLE) 0.45f + 1.3f * r * r * r * r else 1f
    }
}

/** Blur as a lens makes it: each point spreads into the shape of the opening, and bright ones stay discs. */
fun blurred(src: PackedImage, b: Blur, out: PackedImage = PackedImage(src.width, src.height), native: Boolean = NativeImage.available): PackedImage {
    if (b.amount == 0f) return src
    require(out !== src)
    val near = focusOf(b, src)
    val most = b.amount * LARGEST * maxOf(src.width, src.height)
    val ways = waysOf(b.bokeh)
    if (native) {
        NativeImage.lensBlur(src.data, src.width, src.height, near.v, near.width, near.height, most, b.bokeh.ordinal, b.lights, ways, out.data)
        return out
    }
    class Level(val w: Int, val h: Int) { val v = FloatArray(w * h * 4) }
    val levels = ArrayList<Level>()
    for (l in 0..3) {
        val before = levels.lastOrNull()
        val pw = before?.w ?: src.width
        val ph = before?.h ?: src.height
        val a = Level(maxOf(1, pw / 2), maxOf(1, ph / 2))
        for (y in 0 until a.h) for (x in 0 until a.w) for (k in 0..3) {
            val sx = minOf(2 * x + k % 2, pw - 1)
            val sy = minOf(2 * y + k / 2, ph - 1)
            val o = (y * a.w + x) * 4
            if (before != null) for (c in 0..3) a.v[o + c] += 0.25f * before.v[(sy * pw + sx) * 4 + c] else {
                val v = src.data[sy * pw + sx]
                val t = ((brightest(v) / 1023f - 0.7f) / 0.3f).coerceIn(0f, 1f)
                val f = 1f + 14f * b.lights * t * t * t
                for (c in 0..2) a.v[o + c] += 0.25f * f * ((v shr (20 - 10 * c) and 1023) / 1023f).let { it * it }
                a.v[o + 3] += 0.25f * f
            }
        }
        levels += a
    }
    fun away(x: Float, y: Float): Float {
        val fx = (x * near.width / src.width - 0.5f).coerceIn(0f, near.width - 1f)
        val fy = (y * near.height / src.height - 0.5f).coerceIn(0f, near.height - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = minOf(x0 + 1, near.width - 1)
        val y1 = minOf(y0 + 1, near.height - 1)
        fun v(i: Int, j: Int) = near.v[j * near.width + i]
        val top = v(x0, y0) + (v(x1, y0) - v(x0, y0)) * (fx - x0)
        val low = v(x0, y1) + (v(x1, y1) - v(x0, y1)) * (fx - x0)
        return top + (low - top) * (fy - y0)
    }
    fun read(a: Level, px: Float, py: Float, to: FloatArray, w: Float) {
        val fx = px.coerceIn(0f, a.w - 1f)
        val fy = py.coerceIn(0f, a.h - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = minOf(x0 + 1, a.w - 1)
        val y1 = minOf(y0 + 1, a.h - 1)
        for (c in 0..3) {
            fun v(i: Int, j: Int) = a.v[(j * a.w + i) * 4 + c]
            val top = v(x0, y0) + (v(x1, y0) - v(x0, y0)) * (fx - x0)
            val low = v(x0, y1) + (v(x1, y1) - v(x0, y1)) * (fx - x0)
            to[c] += w * (top + (low - top) * (fy - y0))
        }
    }
    val apart = 1.77f / sqrt(WAYS.toFloat())
    val half = maxOf(src.width, src.height) / 2f
    val base = levels[0]
    val soft = Level(base.w, base.h)
    parallelChunks(base.h, 8) { from, until ->
        val sum = FloatArray(4)
        for (y in from until until) for (x in 0 until base.w) {
            val cx = 2f * x + 1f
            val cy = 2f * y + 1f
            val r = away(cx, cy) * most
            val o = (y * base.w + x) * 4
            var all = 0f
            sum.fill(0f)
            if (r >= 0.6f) {
                val step = r * apart
                val l = if (step < 3f) 0 else if (step < 6f) 1 else if (step < 12f) 2 else 3
                val size = (2 shl l).toFloat()
                val ex = (cx - src.width / 2f) / half
                val ey = (cy - src.height / 2f) / half
                for (k in 0 until WAYS) {
                    val ux = ways[3 * k]
                    val uy = ways[3 * k + 1]
                    var w = ways[3 * k + 2]
                    if (b.bokeh == Bokeh.CAT && (ux + 0.8f * ex).let { it * it } + (uy + 0.8f * ey).let { it * it } > 1f) continue
                    val sx = cx + ux * r
                    val sy = cy + uy * r
                    val reach = away(sx, sy) * most
                    // what is sharp does not bleed into what is not
                    if (reach < r) w *= ((reach - sqrt(ux * ux + uy * uy) * r) / (0.15f * r) + 1f).coerceIn(0f, 1f)
                    if (w <= 0f) continue
                    read(levels[l], sx / size - 0.5f, sy / size - 0.5f, sum, w)
                    all += w
                }
            }
            for (c in 0..3) soft.v[o + c] = if (all > 0f) sum[c] / all else base.v[o + c]
        }
    }
    parallelChunks(src.height, 16) { from, until ->
        val c = FloatArray(4)
        for (y in from until until) for (x in 0 until src.width) {
            val i = y * src.width + x
            val t = ((away(x + 0.5f, y + 0.5f) * most - 0.6f) / 1.4f).coerceIn(0f, 1f)
            val much = t * t * (3f - 2f * t)
            if (much <= 0f) { out.data[i] = src.data[i]; continue }
            c.fill(0f)
            read(soft, (x + 0.5f) / 2f - 0.5f, (y + 0.5f) / 2f - 0.5f, c, 1f)
            fun mix(k: Int): Float {
                val old = (src.data[i] shr (20 - 10 * k) and 1023) / 1023f
                return old + (sqrt(maxOf(0f, c[k] / c[3])) - old) * much
            }
            out.data[i] = PackedImage.pack(mix(0), mix(1), mix(2))
        }
    }
    return out
}
