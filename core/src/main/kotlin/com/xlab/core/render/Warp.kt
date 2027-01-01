package com.xlab.core.render

import com.xlab.core.edit.Spot
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/**
 * Where each place of a straightened picture comes from. Places are counted from the middle, in halves of the longer side.
 * [width] and [height] are those of the original, before its quarter turns.
 */
class Warp(cut: Edit, width: Int, height: Int) {
    private val w = if (cut.quarter % 2 == 0) width else height
    private val h = if (cut.quarter % 2 == 0) height else width
    val half = maxOf(w, h) / 2f
    val bend = 0.3f * cut.distortion
    /** From the straightened picture to the original, row by row. */
    val m: FloatArray

    private fun matrix(cut: Edit, moved: Float): FloatArray {
        val c = cos(Math.toRadians(cut.angle.toDouble())).toFloat()
        val s = sin(Math.toRadians(cut.angle.toDouble())).toFloat()
        val kx = 2f.pow(-0.35f * cut.aspect) / cut.scale
        val ky = 2f.pow(0.35f * cut.aspect) / cut.scale
        val px = 0.45f * cut.horizontal
        val py = 0.45f * cut.vertical
        val ox = -0.5f * cut.shiftX * moved * kx
        val oy = -0.5f * cut.shiftY * moved * ky
        // moved and scaled, then seen from another height or side, then turned
        return floatArrayOf(c * kx, s * ky, c * ox + s * oy, -s * kx, c * ky, c * oy - s * ox, px * kx, py * ky, 1f + px * ox + py * oy)
    }

    fun back(u: Float, v: Float, to: FloatArray) = back(m, u, v, to)

    private fun back(m: FloatArray, u: Float, v: Float, to: FloatArray) {
        val q = 1f / maxOf(m[6] * u + m[7] * v + m[8], 0.05f)
        val a = (m[0] * u + m[1] * v + m[2]) * q
        val b = (m[3] * u + m[4] * v + m[5]) * q
        val d = 1f + bend * (a * a + b * b)
        to[0] = a * d
        to[1] = b * d
    }

    /** The other way: where a place of the original ends up. */
    fun forth(x: Float, y: Float, to: FloatArray) {
        var a = x
        var b = y
        repeat(12) {
            val d = 1f + bend * (a * a + b * b)
            a = x / d
            b = y / d
        }
        // the inverse of the matrix, by its cofactors
        val u = (m[4] * m[8] - m[5] * m[7]) * a + (m[2] * m[7] - m[1] * m[8]) * b + (m[1] * m[5] - m[2] * m[4])
        val v = (m[5] * m[6] - m[3] * m[8]) * a + (m[0] * m[8] - m[2] * m[6]) * b + (m[2] * m[3] - m[0] * m[5])
        val q = (m[3] * m[7] - m[4] * m[6]) * a + (m[1] * m[6] - m[0] * m[7]) * b + (m[0] * m[4] - m[1] * m[3])
        to[0] = u / q
        to[1] = v / q
    }

    /** How large the picture is. With [Edit.fill] it is the largest of the same shape that has no empty corner. */
    val size: Pair<Int, Int>

    init {
        val whole = matrix(cut, 1f)
        if (!cut.fill) {
            m = whole
            size = (w and 1.inv()) to (h and 1.inv())
        } else {
            // it can be moved until half of it is left, and not down to a stamp
            val least = if (cut.shiftX == 0f && cut.shiftY == 0f) 0f else 0.5f * largest(matrix(cut, 0f))
            var low = 0f
            var high = 1f
            if (largest(whole) >= least) low = 1f else repeat(12) { val t = (low + high) / 2f; if (largest(matrix(cut, t)) >= least) low = t else high = t }
            m = matrix(cut, low)
            val t = largest(m)
            size = maxOf(2, (w * t).toInt() and 1.inv()) to maxOf(2, (h * t).toInt() and 1.inv())
        }
    }

    /** How large the picture can be without an empty corner, as a part of the original's size. */
    private fun largest(m: FloatArray): Float {
        val at = FloatArray(2)
        fun fits(t: Float): Boolean {
            for (k in 0..32) for (side in 0..3) {
                val along = (k / 16f - 1f) * t
                val u = (if (side < 2) along else if (side == 2) -t else t) * w / 2f / half
                val v = (if (side < 2) (if (side == 0) -t else t) else along) * h / 2f / half
                back(m, u, v, at)
                if (abs(at[0]) * half > w / 2f + 0.01f || abs(at[1]) * half > h / 2f + 0.01f) return false
            }
            return true
        }
        var low = 0.05f
        var high = 1f
        if (fits(1f)) return 1f
        repeat(16) { val t = (low + high) / 2f; if (fits(t)) low = t else high = t }
        return low
    }
}

/** Between places of a finished picture and those of its original, both from 0 to 1. */
class Placing(private val cut: Edit, private val width: Int, private val height: Int, border: String = "none") {
    private val whole = turnedSize(width, height, cut)
    private val frame = cut.frame(whole.first, whole.second)
    private val edge = borderFor(border, frame).width
    // without a bend it is the same formula with nothing but the angle in it
    private val warp = Warp(cut, width, height)
    private val at = FloatArray(2)
    private val w0 = if (cut.quarter % 2 == 0) width else height
    private val h0 = if (cut.quarter % 2 == 0) height else width

    /** How large the finished picture is. */
    val size = frame.width + 2 * edge to frame.height + 2 * edge
    /** Corners that nothing of the original lies in are left as they are. */
    val leavesEmpty get() = cut.warped && !cut.fill
    /** Whether only border is at this place of the finished picture. */
    fun onBorder(x: Float, y: Float) = abs(x - 0.5f) * size.first > frame.width / 2f || abs(y - 0.5f) * size.second > frame.height / 2f

    /** How many times as large a length of the original is in the finished picture, both as parts of their longer side. */
    val scale = maxOf(width, height) / maxOf(frame.width + 2f * edge, frame.height + 2f * edge) * (if (cut.warped) cut.scale else 1f)

    fun toOriginal(x: Float, y: Float): Spot {
        val px = x * (frame.width + 2 * edge) - edge + frame.x - whole.first / 2f
        val py = y * (frame.height + 2 * edge) - edge + frame.y - whole.second / 2f
        warp.back(px / warp.half, py / warp.half, at)
        val u = at[0] * warp.half / w0 + 0.5f
        val v = at[1] * warp.half / h0 + 0.5f
        return when (cut.quarter and 3) { 1 -> Spot(v, 1f - u); 2 -> Spot(1f - u, 1f - v); 3 -> Spot(1f - v, u); else -> Spot(u, v) }
    }

    fun fromOriginal(p: Spot): Spot {
        val (u, v) = when (cut.quarter and 3) { 1 -> 1f - p.y to p.x; 2 -> 1f - p.x to 1f - p.y; 3 -> p.y to 1f - p.x; else -> p.x to p.y }
        warp.forth((u - 0.5f) * w0 / warp.half, (v - 0.5f) * h0 / warp.half, at)
        val px = at[0] * warp.half + whole.first / 2f - frame.x + edge
        val py = at[1] * warp.half + whole.second / 2f - frame.y + edge
        return Spot(px / (frame.width + 2 * edge), py / (frame.height + 2 * edge))
    }
}

/** A line in the original that should be upright or level. */
data class Guide(val from: Spot, val to: Spot, val upright: Boolean, val weight: Float = 1f)

enum class Upright(val label: String) { AUTO("Auto"), LEVEL("Level"), VERTICAL("Vertical"), FULL("Full") }

/** Turns and tilts the picture until the [guides] stand as they should. */
fun straightened(cut: Edit, guides: List<Guide>, how: Upright, width: Int, height: Int): Edit {
    if (guides.isEmpty()) return cut
    val vertical = how != Upright.LEVEL
    val horizontal = how == Upright.FULL || how == Upright.AUTO
    val used = if (how == Upright.VERTICAL && guides.any { it.upright }) guides.filter { it.upright } else guides
    // a strong tilt costs much of the picture, so on its own it has to be worth it
    val price = if (how == Upright.AUTO) 0.004f else 0.0004f
    val base = cut.straight()
    val a = FloatArray(2)
    val b = FloatArray(2)
    // which way a line should run is said for the original, and a quarter turn swaps it
    fun upright(g: Guide) = g.upright == (cut.quarter % 2 == 0)
    val w0 = if (cut.quarter % 2 == 0) width else height
    val h0 = if (cut.quarter % 2 == 0) height else width
    val sum = used.sumOf { it.weight.toDouble() }
    fun with(p: FloatArray) = base.copy(angle = p[0], vertical = p[1], horizontal = p[2])
    fun off(p: FloatArray): Double {
        val warp = Warp(with(p).copy(fill = false), width, height)
        fun place(s: Spot, to: FloatArray) {
            val (u, v) = when (cut.quarter and 3) { 1 -> 1f - s.y to s.x; 2 -> 1f - s.x to 1f - s.y; 3 -> s.y to 1f - s.x; else -> s.x to s.y }
            warp.forth((u - 0.5f) * w0 / warp.half, (v - 0.5f) * h0 / warp.half, to)
        }
        var error = 0.0
        for (g in used) {
            place(g.from, a)
            place(g.to, b)
            val dx = abs(b[0] - a[0])
            val dy = abs(b[1] - a[1])
            val upright = upright(g)
            val t = atan2(if (upright) dx else dy, if (upright) dy else dx)
            // a few lines that belong to something else must not pull all the others along
            error += g.weight * minOf(t * t, 0.02f)
        }
        return error / sum + price * (p[1] * p[1] + p[2] * p[2]) + 1e-7 * p[0] * p[0]
    }
    val p = floatArrayOf(0f, 0f, 0f)
    var best = off(p)
    val step = floatArrayOf(4f, 0.3f, 0.3f)
    // a photo taken from above or along a wall is meant that way, and setting it upright would cost most of it. Nobody asked for that by "Auto"
    val far = if (how == Upright.AUTO) 0.4f else 1f
    val most = floatArrayOf(15f, far, far)
    val free = booleanArrayOf(true, vertical, horizontal && (how == Upright.FULL || used.any(::upright)))
    repeat(60) {
        var better = false
        for (k in 0..2) if (free[k]) for (way in floatArrayOf(-1f, 1f)) {
            val old = p[k]
            p[k] = (old + way * step[k]).coerceIn(-most[k], most[k])
            val now = off(p)
            if (now < best) { best = now; better = true } else p[k] = old
        }
        if (!better) for (k in 0..2) step[k] *= 0.6f
    }
    // no finer than the sliders show it, so what is level reads as zero
    fun step(v: Float, per: Float) = Math.round(v * per) / per + 0f
    return with(floatArrayOf(step(p[0], 20f), step(p[1], 200f), step(p[2], 200f)))
}

/** Long straight edges that are nearly upright or level, the clearest first. */
fun guidesIn(src: PackedImage): List<Guide> {
    var small = src
    while (maxOf(small.width, small.height) > 1100) small = small.half()
    val w = small.width
    val h = small.height
    val light = FloatArray(w * h) { val v = small.data[it]; ((v ushr 20) + 2 * (v shr 10 and 1023) + (v and 1023)) / 4092f }
    val found = ArrayList<Guide>()
    for (upright in listOf(true, false)) {
        // each strong edge votes for the lines through it, but only those close to its own direction
        val steps = 81
        val lean = FloatArray(steps) { Math.toRadians((it - 40) * 0.5).toFloat() }
        val across = if (upright) w else h
        val along = if (upright) h else w
        val bins = across + along
        val votes = Array(steps) { FloatArray(bins) }
        for (y in 2 until h - 2) for (x in 2 until w - 2) {
            fun at(dx: Int, dy: Int) = light[(y + dy) * w + x + dx]
            val gx = at(1, -1) + 2 * at(1, 0) + at(1, 1) - at(-1, -1) - 2 * at(-1, 0) - at(-1, 1)
            val gy = at(-1, 1) + 2 * at(0, 1) + at(1, 1) - at(-1, -1) - 2 * at(0, -1) - at(1, -1)
            val main = if (upright) gx else gy
            val side = if (upright) gy else gx
            val strong = abs(main)
            if (strong < 0.12f || abs(side) > 0.45f * strong) continue
            // a line that leans by t has its gradient lean the other way
            val own = -side / main
            val k0 = Math.round(Math.toDegrees(atan2(own, 1f).toDouble()) * 2).toInt() + 40
            for (k in maxOf(0, k0 - 3)..minOf(steps - 1, k0 + 3)) {
                val c = (if (upright) x else y) - (if (upright) y - h / 2 else x - w / 2) * lean[k] + along / 2f
                val i = c.toInt()
                if (i in 0 until bins) votes[k][i] += minOf(1f, 3f * strong)
            }
        }
        repeat(6) {
            var top = 0.22f * along
            var at = -1 to -1
            for (k in 0 until steps) for (i in 1 until bins - 1) (votes[k][i] + 0.5f * (votes[k][i - 1] + votes[k][i + 1])).let { if (it > top) { top = it; at = k to i } }
            if (at.first < 0) return@repeat
            val (k, i) = at
            val middle = i + 0.5f - along / 2f
            val reach = 0.5f * along * lean[k]
            found += if (upright) Guide(Spot((middle - reach) / w, 0f), Spot((middle + reach) / w, 1f), true, top / along) else Guide(Spot(0f, (middle - reach) / h), Spot(1f, (middle + reach) / h), false, top / along)
            // what is close to it is the same edge again
            for (n in 0 until steps) for (j in maxOf(0, i - 12)..minOf(bins - 1, i + 12)) votes[n][j] = 0f
        }
    }
    return found.sortedByDescending { it.weight }
}
