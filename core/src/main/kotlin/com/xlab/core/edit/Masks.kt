package com.xlab.core.edit

import com.xlab.core.look.CubeLut
import com.xlab.core.look.LUT_SIZE
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Placing
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

private fun smooth(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

/** What strokes cover, on a grid that is fine enough for a soft edge and small enough to draw while a finger moves. */
class Drawn(val width: Int, val height: Int) {
    val v = FloatArray(width * height)

    fun row(y: Int, of: PackedImage, out: FloatArray, from: Int = 0, until: Int = of.width) {
        val fy = ((y + 0.5f) * height / of.height - 0.5f).coerceIn(0f, height - 1f)
        val y0 = fy.toInt()
        val y1 = minOf(y0 + 1, height - 1)
        val b = fy - y0
        for (x in from until until) {
            val fx = ((x + 0.5f) * width / of.width - 0.5f).coerceIn(0f, width - 1f)
            val x0 = fx.toInt()
            val x1 = minOf(x0 + 1, width - 1)
            val a = fx - x0
            val top = v[y0 * width + x0] + (v[y0 * width + x1] - v[y0 * width + x0]) * a
            val low = v[y1 * width + x0] + (v[y1 * width + x1] - v[y1 * width + x0]) * a
            out[x] = top + (low - top) * b
        }
    }
}

private const val GRID = 1400

/** The [strokes] one after the other, over what is already [there]. [src] gives the shape, and the colors a stroke that stays on one needs. */
fun drawn(strokes: List<Stroke>, src: PackedImage, there: Drawn? = null): Drawn {
    val less = minOf(1f, GRID / maxOf(src.width, src.height).toFloat())
    val out = Drawn(maxOf(1, (src.width * less).toInt()), maxOf(1, (src.height * less).toInt()))
    there?.v?.copyInto(out.v)
    val w = out.width
    val h = out.height
    val long = maxOf(w, h)
    val away = FloatArray(w * h) { Float.MAX_VALUE }
    val near = if (strokes.any { it.auto }) IntArray(w * h) else null
    fun color(x: Int, y: Int, c: FloatArray) {
        val v = src.data[(y * src.height / h) * src.width + x * src.width / w]
        c[0] = (v ushr 20) / 1023f
        c[1] = (v shr 10 and 1023) / 1023f
        c[2] = (v and 1023) / 1023f
    }
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        val r = maxOf(0.7f, s.size * long)
        val px = FloatArray(s.points.size) { s.points[it].x * w }
        val py = FloatArray(s.points.size) { s.points[it].y * h }
        val left = floor(px.min() - r).toInt().coerceIn(0, w)
        val right = ceil(px.max() + r).toInt().coerceIn(0, w)
        val top = floor(py.min() - r).toInt().coerceIn(0, h)
        val bottom = ceil(py.max() + r).toInt().coerceIn(0, h)
        for (y in top until bottom) away.fill(Float.MAX_VALUE, y * w + left, maxOf(y * w + left, y * w + right))
        for (k in 0 until maxOf(1, px.size - 1)) {
            val n = minOf(k + 1, px.size - 1)
            val dx = px[n] - px[k]
            val dy = py[n] - py[k]
            val length = dx * dx + dy * dy
            for (y in floor(minOf(py[k], py[n]) - r).toInt().coerceIn(top, bottom) until ceil(maxOf(py[k], py[n]) + r).toInt().coerceIn(top, bottom)) {
                for (x in floor(minOf(px[k], px[n]) - r).toInt().coerceIn(left, right) until ceil(maxOf(px[k], px[n]) + r).toInt().coerceIn(left, right)) {
                    val ax = x + 0.5f - px[k]
                    val ay = y + 0.5f - py[k]
                    val t = if (length == 0f) 0f else ((ax * dx + ay * dy) / length).coerceIn(0f, 1f)
                    val d = (ax - t * dx).let { it * it } + (ay - t * dy).let { it * it }
                    if (d < away[y * w + x]) {
                        away[y * w + x] = d
                        near?.set(y * w + x, if (t > 0.5f) n else k)
                    }
                }
            }
        }
        // what lies under the middle of the brush, averaged over a few pixels so noise does not decide
        val under = if (!s.auto) null else Array(px.size) { k ->
            val sum = FloatArray(3)
            val c = FloatArray(3)
            for (j in -1..1) for (i in -1..1) {
                color((px[k].toInt() + i).coerceIn(0, w - 1), (py[k].toInt() + j).coerceIn(0, h - 1), c)
                for (q in 0..2) sum[q] += c[q] / 9f
            }
            sum
        }
        val soft = maxOf(1f, s.feather * r)
        val c = FloatArray(3)
        for (y in top until bottom) for (x in left until right) {
            val i = y * w + x
            val d = away[i]
            if (d >= r * r) continue
            var much = smooth((r - sqrt(d)) / soft) * s.flow
            if (under != null) {
                color(x, y, c)
                val u = under[near!![i]]
                val off = sqrt((c[0] - u[0]).let { it * it } + (c[1] - u[1]).let { it * it } + (c[2] - u[2]).let { it * it })
                much *= smooth((0.22f - off) / 0.1f)
            }
            val old = out.v[i]
            out.v[i] = if (s.erase) old * (1f - much) else if (old < s.density) old + (s.density - old) * much else old
        }
    }
    return out
}

/** Keeps what strokes cover, as they stay the same while a slider moves. A new one is only added to those before it. For one photo. */
class Covers {
    private var kept = emptyList<Pair<List<Stroke>, Drawn>>()
    private val used = ArrayList<Pair<List<Stroke>, Drawn>>()
    /** How many strokes were drawn so far. */
    internal var strokesDrawn = 0
        private set

    fun of(strokes: List<Stroke>, src: PackedImage): Drawn {
        (kept + used).firstOrNull { it.first == strokes }?.let { if (it !in used) used += it; return it.second }
        // those before the last one are kept apart, as the last one grows with every move of a finger
        val before = strokes.dropLast(1)
        val base = if (before.isEmpty()) null else kept.firstOrNull { it.first == before } ?: kept.filter { (s, _) -> s.size < before.size && before.subList(0, s.size) == s }.maxByOrNull { it.first.size }.let { fewer ->
            before to add(before.drop(fewer?.first?.size ?: 0), src, fewer?.second)
        }
        if (base != null) used += base
        return add(strokes.takeLast(1), src, base?.second).also { used += strokes to it }
    }

    private fun add(strokes: List<Stroke>, src: PackedImage, there: Drawn?): Drawn {
        strokesDrawn += strokes.size
        return drawn(strokes, src, there)
    }

    /** Lets go of what was not asked for since the last time. */
    fun tidy() { kept = used.toList(); used.clear() }
}

/** Puts the parts of a [mask] together for [n] places. [piece] writes what one of them covers into [tmp]. */
private inline fun joined(mask: Mask, n: Int, out: FloatArray, tmp: FloatArray, piece: (Int, Piece) -> Unit) {
    out.fill(0f, 0, n)
    mask.pieces.forEachIndexed { k, p ->
        piece(k, p)
        if (p.inverted) for (x in 0 until n) tmp[x] = 1f - tmp[x]
        // there is nothing yet that the first one could take away from
        when (if (k == 0) Join.ADD else p.join) {
            Join.ADD -> for (x in 0 until n) out[x] += (1f - out[x]) * tmp[x]
            Join.SUBTRACT -> for (x in 0 until n) out[x] *= 1f - tmp[x]
            Join.INTERSECT -> for (x in 0 until n) out[x] *= tmp[x]
        }
    }
    if (mask.inverted) for (x in 0 until n) out[x] = 1f - out[x]
}

/** A circle or a gradient in a photo of this size. Needs nothing else of the photo. */
private class Shape(p: Piece, width: Int, height: Int) {
    private val round = p.kind == PieceKind.RADIAL
    private val x0 = p.v[0] * width
    private val y0 = p.v[1] * height
    // how far a place is along two directions: across and down in a circle, the edge being 1, or only along a gradient
    private val ax: Float
    private val ay: Float
    private val bx: Float
    private val by: Float
    private val full: Float
    private val fade: Float

    init {
        val v = p.v
        if (round) {
            val turn = Math.toRadians(v[4].toDouble())
            val long = maxOf(width, height)
            val across = maxOf(v[2], 0.002f) * long
            val down = maxOf(v[3], 0.002f) * long
            ax = cos(turn).toFloat() / across
            ay = sin(turn).toFloat() / across
            bx = -sin(turn).toFloat() / down
            by = cos(turn).toFloat() / down
            full = 1f - v[5]
            fade = maxOf(v[5], 0.02f)
        } else {
            val dx = (v[2] - v[0]) * width
            val dy = (v[3] - v[1]) * height
            val length = maxOf(dx * dx + dy * dy, 1f)
            ax = dx / length
            ay = dy / length
            bx = 0f
            by = 0f
            full = 0f
            fade = 1f
        }
    }

    /** A whole row of pixels. */
    fun row(y: Int, out: FloatArray, n: Int) = each(n, out, { it + 0.5f }, { y + 0.5f })

    /** [n] places anywhere, from the one at [from]. */
    fun places(xs: FloatArray, ys: FloatArray, from: Int, out: FloatArray, n: Int) = each(n, out, { xs[from + it] }, { ys[from + it] })

    private inline fun each(n: Int, out: FloatArray, px: (Int) -> Float, py: (Int) -> Float) {
        // kept at hand, as this runs for every pixel: reading them from the object each time takes twice as long
        val x0 = x0
        val y0 = y0
        val ax = ax
        val ay = ay
        if (!round) {
            for (i in 0 until n) out[i] = 1f - smooth((px(i) - x0) * ax + (py(i) - y0) * ay)
            return
        }
        val bx = bx
        val by = by
        val full = full
        val fade = fade
        val inside = full * full
        val outside = (full + fade) * (full + fade)
        for (i in 0 until n) {
            val dx = px(i) - x0
            val dy = py(i) - y0
            val a = dx * ax + dy * ay
            val b = dx * bx + dy * by
            val d = a * a + b * b
            // a root is only needed where it fades
            out[i] = if (d >= outside) 0f else if (d <= inside) 1f else 1f - smooth((sqrt(d) - full) / fade)
        }
    }
}

/** Made of circles and gradients only. */
val Mask.isPlain get() = pieces.isNotEmpty() && pieces.all { it.kind == PieceKind.RADIAL || it.kind == PieceKind.LINEAR }

/**
 * Where [across] by [down] places of the finished photo lie in an original of this size. They stay the same while a mask moves. Each is
 * looked up by itself, so few are as true as many, however the photo is cut.
 */
class Looks(placing: Placing, internal val width: Int, internal val height: Int, val across: Int, val down: Int) {
    internal val x = FloatArray(across * down)
    internal val y = FloatArray(across * down)
    /** There is only border, or nothing. */
    internal val empty = BooleanArray(across * down)

    init {
        for (i in x.indices) {
            val u = (i % across + 0.5f) / across
            val v = (i / across + 0.5f) / down
            val at = placing.toOriginal(u, v)
            x[i] = at.x * width
            y[i] = at.y * height
            empty[i] = placing.onBorder(u, v) || placing.leavesEmpty && (at.x < 0f || at.y < 0f || at.x > 1f || at.y > 1f)
        }
    }
}

/** What a plain [mask] covers at these places, from 0 to 255. Made for a finger that moves: it needs no pixels of the photo. */
fun maskSeen(mask: Mask, at: Looks): ByteArray {
    val shapes = mask.pieces.map { Shape(it, at.width, at.height) }
    val n = at.across
    val out = ByteArray(n * at.down)
    val sum = FloatArray(n)
    val tmp = FloatArray(n)
    for (from in out.indices step n) {
        joined(mask, n, sum, tmp) { k, _ -> shapes[k].places(at.x, at.y, from, tmp, n) }
        for (i in 0 until n) if (!at.empty[from + i]) out[from + i] = (sum[i] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
    }
    return out
}

/** How much each pixel of [src] belongs to a mask, a row at a time. */
class MaskWeights internal constructor(private val mask: Mask, private val src: PackedImage, covers: Covers) {
    constructor(mask: Mask, src: PackedImage) : this(mask, src, Covers())

    private val brushes = mask.pieces.map { if (it.kind == PieceKind.BRUSH) covers.of(it.strokes, src) else null }
    private val shapes = mask.pieces.map { if (it.kind == PieceKind.RADIAL || it.kind == PieceKind.LINEAR) Shape(it, src.width, src.height) else null }

    fun row(y: Int, out: FloatArray, tmp: FloatArray) = joined(mask, src.width, out, tmp) { k, p -> piece(k, p, y, tmp) }

    private fun piece(k: Int, p: Piece, y: Int, out: FloatArray) {
        val w = src.width
        val v = p.v
        when (p.kind) {
            PieceKind.BRUSH -> brushes[k]!!.row(y, src, out)
            PieceKind.LINEAR, PieceKind.RADIAL -> shapes[k]!!.row(y, out, w)
            PieceKind.LIGHT -> for (x in 0 until w) {
                val c = src.data[y * w + x]
                val l = (0.2126f * (c ushr 20) + 0.7152f * (c shr 10 and 1023) + 0.0722f * (c and 1023)) / 1023f
                val rise = if (l >= v[1]) 1f else smooth((l - v[0]) / maxOf(v[1] - v[0], 1e-4f))
                val fall = if (l <= v[2]) 1f else 1f - smooth((l - v[2]) / maxOf(v[3] - v[2], 1e-4f))
                out[x] = minOf(rise, fall)
            }
            PieceKind.COLOR -> {
                val reach = 0.06f + 0.6f * v[0]
                val colors = (v.size - 1) / 3
                // as strong as it is for its light, so the same color in the shade is still the same color
                fun light(r: Float, g: Float, b: Float) = 0.25f * r + 0.5f * g + 0.25f * b
                val picked = FloatArray(3 * colors) { i ->
                    val k = 1 + i / 3 * 3
                    val l = light(v[k], v[k + 1], v[k + 2])
                    when (i % 3) { 0 -> (v[k] - l) / (l + 0.02f); 1 -> (v[k + 2] - l) / (l + 0.02f); else -> l }
                }
                for (x in 0 until w) {
                    val c = src.data[y * w + x]
                    val r = (c ushr 20) / 1023f
                    val g = (c shr 10 and 1023) / 1023f
                    val b = (c and 1023) / 1023f
                    val l = light(r, g, b)
                    val u = (r - l) / (l + 0.02f)
                    val other = (b - l) / (l + 0.02f)
                    var best = Float.MAX_VALUE
                    for (k in 0 until colors) {
                        val du = u - picked[3 * k]
                        val dv = other - picked[3 * k + 1]
                        val dl = l - picked[3 * k + 2]
                        best = minOf(best, du * du + dv * dv + 0.1f * dl * dl)
                    }
                    out[x] = 1f - smooth(2f * sqrt(best) / reach - 1f)
                }
            }
        }
    }
}

/** The weights of a whole picture, from 0 to 255, to show what a mask covers. */
fun maskPicture(mask: Mask, src: PackedImage, covers: Covers = Covers()): ByteArray {
    val out = ByteArray(src.width * src.height)
    val weights = MaskWeights(mask, src, covers)
    covers.tidy()
    parallelChunks(src.height, 16) { from, until ->
        val w = FloatArray(src.width)
        val tmp = FloatArray(src.width)
        for (y in from until until) {
            weights.row(y, w, tmp)
            for (x in 0 until src.width) out[y * src.width + x] = (w[x] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
    }
    return out
}

/**
 * Changes [picture] where the masks say so, one after the other.
 *
 * @param from the photo before anything changed its light, where the masks look for brightness and color
 * @param size steps of the color table of each mask
 * @param covers what the strokes cover, from the last time
 * @param spare as large as [picture], for the work between
 */
internal fun applyMasks(picture: PackedImage, from: PackedImage, masks: List<Mask>, size: Int = LUT_SIZE, covers: Covers = Covers(), spare: () -> PackedImage) {
    for (m in masks) {
        if (!m.works) continue
        val p = m.adjust.detail
        val changed = if (p.nothing) locallyLit(picture, m.adjust, into = spare()) else detailed(picture, p, out = spare()).let { locallyLit(it, m.adjust, into = it) }
        val table: CubeLut = bakeEdit(PhotoEdit(adjust = m.adjust), Films(null, null), size)
        val weights = MaskWeights(m, from, covers)
        parallelChunks(picture.height, 16) { top, end ->
            val w = FloatArray(picture.width)
            val tmp = FloatArray(picture.width)
            val c = FloatArray(3)
            for (y in top until end) {
                weights.row(y, w, tmp)
                for (x in 0 until picture.width) {
                    val much = w[x] * m.amount
                    if (much < 0.002f) continue
                    val at = y * picture.width + x
                    val a = picture.data[at]
                    val b = changed.data[at]
                    table.sample((b ushr 20) / 1023f, (b shr 10 and 1023) / 1023f, (b and 1023) / 1023f, c)
                    val r = (a ushr 20) / 1023f
                    val g = (a shr 10 and 1023) / 1023f
                    val l = (a and 1023) / 1023f
                    picture.data[at] = PackedImage.pack(r + (c[0] - r) * much, g + (c[1] - g) * much, l + (c[2] - l) * much)
                }
            }
        }
    }
}
