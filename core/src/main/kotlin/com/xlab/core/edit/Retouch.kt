package com.xlab.core.edit

import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.cos
import kotlin.random.Random

/** The pixels a stroke can change. */
private fun areaOf(s: Stroke, w: Int, h: Int): Area? {
    if (s.points.isEmpty()) return null
    val r = maxOf(1f, s.size * maxOf(w, h)) + 1f
    val a = Area(
        floor(s.points.minOf { it.x } * w - r).toInt().coerceIn(0, w), floor(s.points.minOf { it.y } * h - r).toInt().coerceIn(0, h),
        ceil(s.points.maxOf { it.x } * w + r).toInt().coerceIn(0, w), ceil(s.points.maxOf { it.y } * h + r).toInt().coerceIn(0, h),
    )
    return a.takeIf { it.right > it.left && it.bottom > it.top }
}

private fun PackedImage.channel(x: Int, y: Int, c: Int) = (data[y.coerceIn(0, height - 1) * width + x.coerceIn(0, width - 1)] shr (20 - 10 * c) and 1023) / 1023f

/** Between four pixels, or beyond the edge the last one. */
private fun PackedImage.between(x: Float, y: Float, out: FloatArray) {
    val x0 = floor(x).toInt()
    val y0 = floor(y).toInt()
    val a = x - x0
    val b = y - y0
    for (c in 0..2) {
        val top = channel(x0, y0, c) * (1 - a) + channel(x0 + 1, y0, c) * a
        val low = channel(x0, y0 + 1, c) * (1 - a) + channel(x0 + 1, y0 + 1, c) * a
        out[c] = top * (1 - b) + low * b
    }
}

/** A place that looks like what is around the stroke: as (dx, dy), parts of the width and height. Searched in a small [picture]. */
fun sourceFor(stroke: Stroke, picture: PackedImage, kind: PatchKind): Pair<Float, Float> {
    val w = picture.width
    val h = picture.height
    val area = areaOf(stroke, w, h) ?: return 0f to 0f
    val covers = drawn(listOf(stroke.copy(erase = false, auto = false, feather = 0.1f)), picture)
    val row = FloatArray(w)
    val inside = ArrayList<IntArray>()
    val ring = ArrayList<IntArray>()
    val wide = maxOf(3, (stroke.size * maxOf(w, h) * 0.5f).toInt())
    val covered = BooleanArray(w * h)
    for (y in area.top until area.bottom) {
        covers.row(y, picture, row, area.left, area.right)
        for (x in area.left until area.right) covered[y * w + x] = row[x] > 0.05f
    }
    val step = maxOf(1, maxOf(area.right - area.left, area.bottom - area.top) / 24)
    for (y in maxOf(0, area.top - wide) until minOf(h, area.bottom + wide) step step) for (x in maxOf(0, area.left - wide) until minOf(w, area.right + wide) step step) {
        if (covered[y * w + x]) inside += intArrayOf(x, y) else {
            var close = false
            for (k in 0..7) {
                val a = k * Math.PI / 4
                val nx = x + (cos(a) * wide).toInt()
                val ny = y + (sin(a) * wide).toInt()
                if (nx in 0 until w && ny in 0 until h && covered[ny * w + nx]) close = true
            }
            if (close) ring += intArrayOf(x, y)
        }
    }
    if (ring.isEmpty() || inside.isEmpty()) return 0f to 0f
    val bw = area.right - area.left
    val bh = area.bottom - area.top
    var best = Float.MAX_VALUE
    var found = 0 to 0
    for (far in floatArrayOf(1.05f, 1.3f, 1.7f, 2.3f, 3.2f, 4.5f)) for (k in 0 until 24) {
        val a = k * 2 * Math.PI / 24
        // just clear of the stroke in this direction, and then further
        val clear = 1f / maxOf(abs(cos(a)) / bw, abs(sin(a)) / bh).toFloat()
        val dx = (cos(a) * clear * far).toInt()
        val dy = (sin(a) * clear * far).toInt()
        if (area.left + dx < 0 || area.top + dy < 0 || area.right + dx > w || area.bottom + dy > h) continue
        if (inside.any { covered[(it[1] + dy) * w + it[0] + dx] }) continue
        var error = 0f
        for (c in 0..2) {
            var sum = 0f
            var square = 0f
            var n = 0
            for (p in ring) {
                if (p[0] + dx !in 0 until w || p[1] + dy !in 0 until h) continue
                val d = picture.channel(p[0] + dx, p[1] + dy, c) - picture.channel(p[0], p[1], c)
                sum += d
                square += d * d
                n++
            }
            if (n < ring.size / 2) { error = Float.MAX_VALUE; break }
            val mean = sum / n
            // healing takes the light from around the stroke, so only what is drawn there has to fit
            error += square / n - (if (kind == PatchKind.HEAL) 0.8f else 0f) * mean * mean
        }
        if (error == Float.MAX_VALUE) continue
        // nothing that stands out may be carried in
        var spread = 0f
        for (c in 0..2) {
            val values = inside.map { picture.channel(it[0] + dx, it[1] + dy, c) }
            val around = ring.map { picture.channel(it[0], it[1], c) }
            fun List<Float>.variance() = average().let { m -> sumOf { (it - m) * (it - m) } / size }.toFloat()
            spread += maxOf(0f, values.variance() - 1.2f * around.variance())
        }
        val total = error + 0.7f * spread + 0.00015f * far
        if (total < best) { best = total; found = dx to dy }
    }
    if (best == Float.MAX_VALUE) return (if (area.left > w - area.right) -bw else bw).toFloat() / w to 0f
    return found.first / w.toFloat() to found.second / h.toFloat()
}

/** For each pixel of a gap in a small picture, where to copy from. Worked out once and used for every size of the photo. */
class Filling(val area: Area, val width: Int, val height: Int, val dx: IntArray, val dy: IntArray)

private const val PATCH = 3

/** Finds for each small piece of the gap the piece elsewhere that fits best, first roughly and then finer. */
fun fillingFor(stroke: Stroke, picture: PackedImage): Filling? {
    val w = picture.width
    val h = picture.height
    val hole = areaOf(stroke, w, h) ?: return null
    val more = maxOf(24, (1.2f * maxOf(hole.right - hole.left, hole.bottom - hole.top)).toInt())
    val left = maxOf(0, hole.left - more)
    val top = maxOf(0, hole.top - more)
    val cw = minOf(w, hole.right + more) - left
    val ch = minOf(h, hole.bottom + more) - top
    val covers = drawn(listOf(stroke.copy(erase = false, auto = false)), picture)
    val line = FloatArray(w)
    var gap = BooleanArray(cw * ch)
    for (y in hole.top until hole.bottom) {
        covers.row(y, picture, line, hole.left, hole.right)
        for (x in hole.left until hole.right) if (line[x] > 0.01f) gap[(y - top) * cw + x - left] = true
    }
    if (gap.none { it } || gap.all { it }) return null
    class Level(val w: Int, val h: Int, val rgb: FloatArray, val gap: BooleanArray)
    val levels = arrayListOf(Level(cw, ch, FloatArray(cw * ch * 3) { picture.channel(left + it / 3 % cw, top + it / 3 / cw, it % 3) }, gap))
    while (minOf(levels.last().w, levels.last().h) > 40 && maxOf(hole.right - hole.left, hole.bottom - hole.top) shr levels.size - 1 > 10) {
        val a = levels.last()
        val nw = a.w / 2
        val nh = a.h / 2
        gap = BooleanArray(nw * nh)
        val rgb = FloatArray(nw * nh * 3)
        for (y in 0 until nh) for (x in 0 until nw) {
            var n = 0
            for (k in 0..3) {
                val i = (2 * y + k / 2) * a.w + 2 * x + k % 2
                if (a.gap[i]) gap[y * nw + x] = true else { n++; for (c in 0..2) rgb[(y * nw + x) * 3 + c] += a.rgb[i * 3 + c] }
            }
            if (n > 0) for (c in 0..2) rgb[(y * nw + x) * 3 + c] /= n.toFloat()
        }
        levels += Level(nw, nh, rgb, gap)
    }
    val random = Random(7)
    var toX = IntArray(0)
    var toY = IntArray(0)
    for (depth in levels.indices.reversed()) {
        val l = levels[depth]
        val n = l.w * l.h
        // a place to copy from has to lie wholly outside of the gap
        val good = BooleanArray(n) { i ->
            val x = i % l.w
            val y = i / l.w
            x >= PATCH && y >= PATCH && x < l.w - PATCH && y < l.h - PATCH && (-PATCH..PATCH).all { dy -> (-PATCH..PATCH).none { dx -> l.gap[i + dy * l.w + dx] } }
        }
        val sources = (0 until n).filter { good[it] }
        if (sources.isEmpty()) { toX = IntArray(0); continue }
        val inside = (0 until n).filter { l.gap[it] }.toIntArray()
        val field = IntArray(n) { it }
        val coarser = levels.getOrNull(depth + 1)
        for (i in inside) {
            val x = i % l.w
            val y = i / l.w
            var at = -1
            if (coarser != null && toX.isNotEmpty()) {
                val k = minOf(y / 2, coarser.h - 1) * coarser.w + minOf(x / 2, coarser.w - 1)
                val sx = x + 2 * toX[k]
                val sy = y + 2 * toY[k]
                if (sx in 0 until l.w && sy in 0 until l.h && good[sy * l.w + sx]) at = sy * l.w + sx
            }
            field[i] = if (at >= 0) at else sources[random.nextInt(sources.size)]
        }
        fun vote() {
            val next = FloatArray(inside.size * 3)
            parallelChunks(inside.size, 512) { from, until ->
                for (k in from until until) {
                    val i = inside[k]
                    val x = i % l.w
                    val y = i / l.w
                    var sum = 0f
                    for (dy in -PATCH..PATCH) for (dx in -PATCH..PATCH) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx !in 0 until l.w || ny !in 0 until l.h) continue
                        val j = ny * l.w + nx
                        if (!l.gap[j]) continue
                        val s = field[j] - dy * l.w - dx
                        val f = 1f / (1f + dx * dx + dy * dy)
                        for (c in 0..2) next[k * 3 + c] += f * l.rgb[s * 3 + c]
                        sum += f
                    }
                    for (c in 0..2) next[k * 3 + c] /= sum
                }
            }
            for (k in inside.indices) for (c in 0..2) l.rgb[inside[k] * 3 + c] = next[k * 3 + c]
        }
        if (coarser == null || toX.isEmpty()) blend(l.w, l.h, l.rgb, l.gap) else vote()
        fun off(i: Int, s: Int, most: Float): Float {
            val x = i % l.w
            val y = i / l.w
            var sum = 0f
            var n = 0
            for (dy in -PATCH..PATCH) {
                val ny = y + dy
                if (ny !in 0 until l.h) continue
                for (dx in -PATCH..PATCH) {
                    if (x + dx !in 0 until l.w) continue
                    val a = (ny * l.w + x + dx) * 3
                    val b = (s + dy * l.w + dx) * 3
                    val f = if (l.gap[a / 3]) 1f else 2.5f
                    for (c in 0..2) sum += f * (l.rgb[a + c] - l.rgb[b + c]).let { it * it }
                    n++
                }
                if (sum > most * 49f) return Float.MAX_VALUE
            }
            return sum / n
        }
        repeat(if (depth == 0) 3 else 6) {
            val cost = FloatArray(n)
            for (i in inside) cost[i] = off(i, field[i], Float.MAX_VALUE / 100f)
            repeat(3) { pass ->
                val back = pass % 2 == 1
                val way = if (back) 1 else -1
                for (k in if (back) inside.indices.reversed() else inside.indices) {
                    val i = inside[k]
                    fun attempt(s: Int) {
                        if (s < 0 || s >= n || !good[s] || s == field[i]) return
                        val c = off(i, s, cost[i])
                        if (c < cost[i]) { cost[i] = c; field[i] = s }
                    }
                    val x = i % l.w
                    if (x + way in 0 until l.w && l.gap[i + way]) attempt(field[i + way] - way)
                    val up = i + way * l.w
                    if (up in 0 until n && l.gap[up]) attempt(field[up] - way * l.w)
                    var reach = maxOf(l.w, l.h) / 2
                    while (reach >= 1) {
                        val sx = field[i] % l.w + random.nextInt(-reach, reach + 1)
                        val sy = field[i] / l.w + random.nextInt(-reach, reach + 1)
                        if (sx in 0 until l.w && sy in 0 until l.h) attempt(sy * l.w + sx)
                        reach /= 2
                    }
                }
            }
            vote()
        }
        toX = IntArray(n) { field[it] % l.w - it % l.w }
        toY = IntArray(n) { field[it] / l.w - it / l.w }
    }
    if (toX.isEmpty()) return null
    val full = levels[0]
    // just outside of the gap the nearest answer inside goes on, for the soft edge and for larger copies
    repeat(2) {
        val known = BooleanArray(full.w * full.h) { full.gap[it] || toX[it] != 0 || toY[it] != 0 }
        for (i in known.indices) if (!known[i]) for (d in intArrayOf(-1, 1, -full.w, full.w)) {
            val j = i + d
            if (j in known.indices && known[j] && abs(j % full.w - i % full.w) <= 1) { toX[i] = toX[j]; toY[i] = toY[j]; break }
        }
    }
    return Filling(Area(left, top, left + cw, top + ch), w, h, toX, toY)
}

/** Fills the gap smoothly from its edge: something to begin with. */
private fun blend(w: Int, h: Int, v: FloatArray, gap: BooleanArray) {
    val known = BooleanArray(w * h) { !gap[it] }
    var left = gap.count { it }
    while (left > 0) {
        val now = known.copyOf()
        var done = 0
        for (i in now.indices) if (!known[i]) {
            var n = 0
            val sum = FloatArray(3)
            for (dy in -1..1) for (dx in -1..1) {
                val x = i % w + dx
                val y = i / w + dy
                if (x in 0 until w && y in 0 until h && known[y * w + x]) { n++; for (c in 0..2) sum[c] += v[(y * w + x) * 3 + c] }
            }
            if (n > 0) { for (c in 0..2) v[i * 3 + c] = sum[c] / n; now[i] = true; done++ }
        }
        if (done == 0) return
        now.copyInto(known)
        left -= done
    }
}

/** Finds and keeps the [Filling] of each stroke, in a small copy of the photo as it was before the strokes. */
class Fillings(private val small: PackedImage) {
    private val known = HashMap<Stroke, Filling?>()

    @Synchronized fun of(stroke: Stroke): Filling? {
        if (known.size > 60) known.clear()
        return known.getOrPut(stroke) { fillingFor(stroke, small) }
    }
}

/** Covers each patch in [picture], one after the other. */
fun applyPatches(picture: PackedImage, patches: List<Patch>, fillings: Fillings) {
    for (p in patches) {
        val w = picture.width
        val h = picture.height
        val area = areaOf(p.stroke, w, h) ?: continue
        val aw = area.right - area.left
        val ah = area.bottom - area.top
        val covers = drawn(listOf(p.stroke.copy(erase = false, auto = false, density = 1f, flow = 1f)), picture)
        val filling = if (p.kind == PatchKind.REMOVE) fillings.of(p.stroke) ?: continue else null
        val dx = p.dx * w
        val dy = p.dy * h
        // what is copied is read before any of it is written
        val new = FloatArray(aw * ah * 3)
        parallelChunks(ah, 8) { from, until ->
            val c = FloatArray(3)
            for (y in from until until) for (x in 0 until aw) {
                val at = (y * aw + x) * 3
                if (filling == null) picture.between(area.left + x + dx, area.top + y + dy, c) else filled(picture, filling, area.left + x, area.top + y, c)
                c.copyInto(new, at)
            }
        }
        val light = if (p.kind == PatchKind.HEAL) lightAcross(picture, new, area, covers) else null
        parallelChunks(ah, 8) { from, until ->
            val row = FloatArray(w)
            for (y in from until until) {
                covers.row(area.top + y, picture, row, area.left, area.right)
                for (x in 0 until aw) {
                    val much = row[area.left + x] * p.opacity
                    if (much < 0.002f) continue
                    val at = (area.top + y) * w + area.left + x
                    val old = picture.data[at]
                    fun mix(c: Int): Float {
                        val a = (old shr (20 - 10 * c) and 1023) / 1023f
                        val b = new[(y * aw + x) * 3 + c] + (light?.at(x, y, c, aw, ah) ?: 0f)
                        return a + (b - a) * much
                    }
                    picture.data[at] = PackedImage.pack(mix(0), mix(1), mix(2))
                }
            }
        }
    }
}

/** The pixel that belongs here says the [Filling], asked at the four nearest of its small places. */
private fun filled(p: PackedImage, f: Filling, x: Int, y: Int, out: FloatArray) {
    val sx = p.width / f.width.toFloat()
    val sy = p.height / f.height.toFloat()
    val fx = (x + 0.5f) / sx - 0.5f - f.area.left
    val fy = (y + 0.5f) / sy - 0.5f - f.area.top
    val w = f.area.right - f.area.left
    val h = f.area.bottom - f.area.top
    val x0 = floor(fx).toInt()
    val y0 = floor(fy).toInt()
    val c = FloatArray(3)
    out.fill(0f)
    for (k in 0..3) {
        val share = (if (k % 2 == 0) 1f - (fx - x0) else fx - x0) * (if (k < 2) 1f - (fy - y0) else fy - y0)
        if (share == 0f) continue
        val i = (y0 + k / 2).coerceIn(0, h - 1) * w + (x0 + k % 2).coerceIn(0, w - 1)
        p.between(x + f.dx[i] * sx, y + f.dy[i] * sy, c)
        for (q in 0..2) out[q] += share * c[q]
    }
}

private const val CELLS = 48

private class Across(val w: Int, val h: Int, val v: FloatArray) {
    fun at(x: Int, y: Int, c: Int, aw: Int, ah: Int): Float {
        val fx = ((x + 0.5f) * w / aw - 0.5f).coerceIn(0f, w - 1f)
        val fy = ((y + 0.5f) * h / ah - 0.5f).coerceIn(0f, h - 1f)
        val x0 = fx.toInt()
        val y0 = fy.toInt()
        val x1 = minOf(x0 + 1, w - 1)
        val y1 = minOf(y0 + 1, h - 1)
        fun v(i: Int, j: Int) = v[(j * w + i) * 3 + c]
        val top = v(x0, y0) + (v(x1, y0) - v(x0, y0)) * (fx - x0)
        val low = v(x0, y1) + (v(x1, y1) - v(x0, y1)) * (fx - x0)
        return top + (low - top) * (fy - y0)
    }
}

/** How the light around the stroke differs from that of the copy, carried smoothly across it. */
private fun lightAcross(p: PackedImage, new: FloatArray, area: Area, covers: Drawn): Across {
    val aw = area.right - area.left
    val ah = area.bottom - area.top
    val w = minOf(CELLS, aw)
    val h = minOf(CELLS, ah)
    val v = FloatArray(w * h * 3)
    val much = FloatArray(w * h)
    val row = FloatArray(p.width)
    for (y in 0 until ah) {
        covers.row(area.top + y, p, row, area.left, area.right)
        for (x in 0 until aw) {
            if (row[area.left + x] > 0.02f) continue
            val i = y * h / ah * w + x * w / aw
            much[i]++
            for (c in 0..2) v[i * 3 + c] += p.channel(area.left + x, area.top + y, c) - new[(y * aw + x) * 3 + c]
        }
    }
    for (i in much.indices) if (much[i] > 0f) for (c in 0..2) v[i * 3 + c] /= much[i]
    val inside = BooleanArray(w * h) { much[it] == 0f }
    // a stroke that fills the whole of a small photo has no edge to go by
    if (inside.all { it }) return Across(w, h, v)
    blend(w, h, v, inside)
    repeat(300) {
        for (i in inside.indices) if (inside[i]) for (c in 0..2) {
            val x = i % w
            var sum = 0f
            var n = 0
            if (x > 0) { sum += v[(i - 1) * 3 + c]; n++ }
            if (x < w - 1) { sum += v[(i + 1) * 3 + c]; n++ }
            if (i >= w) { sum += v[(i - w) * 3 + c]; n++ }
            if (i < w * (h - 1)) { sum += v[(i + w) * 3 + c]; n++ }
            // a little further than the average gets there sooner
            v[i * 3 + c] += 1.7f * (sum / n - v[i * 3 + c])
        }
    }
    return Across(w, h, v)
}
