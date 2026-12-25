package com.xlab.core.night

import com.xlab.core.parallelChunks
import kotlin.math.abs

class GrayImage(val width: Int, val height: Int, val data: FloatArray)

/** For each tile, alt(x + dx, y + dy) shows what ref(x, y) shows. */
class MotionField(val columns: Int, val rows: Int, val tile: Int) {
    val x = IntArray(columns * rows)
    val y = IntArray(columns * rows)
    fun dx(tx: Int, ty: Int) = x[ty * columns + tx]
    fun dy(tx: Int, ty: Int) = y[ty * columns + tx]
}

private fun half(g: GrayImage): GrayImage {
    val w = g.width / 2
    val h = g.height / 2
    val out = FloatArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        val i = 2 * y * g.width + 2 * x
        out[y * w + x] = (g.data[i] + g.data[i + 1] + g.data[i + g.width] + g.data[i + g.width + 1]) / 4f
    }
    return GrayImage(w, h, out)
}

fun pyramid(g: GrayImage, levels: Int = 4): List<GrayImage> {
    val out = mutableListOf(g)
    while (out.size < levels && minOf(out.last().width, out.last().height) >= 48) out += half(out.last())
    return out
}

/** Mean difference over a rectangle, giving up once it exceeds [limit]. */
internal fun difference(
    ref: GrayImage, alt: GrayImage, x0: Int, y0: Int, x1: Int, y1: Int, dx: Int, dy: Int, step: Int, limit: Float,
): Float {
    // only the part both images contain is compared
    val left = maxOf(x0, -dx)
    val right = minOf(x1, alt.width - dx)
    val top = maxOf(y0, -dy)
    val bottom = minOf(y1, alt.height - dy)
    val whole = (x1 - x0) * (y1 - y0)
    if (right <= left || bottom <= top || (right - left) * (bottom - top) * 2 < whole) return Float.MAX_VALUE
    val count = ((right - left + step - 1) / step) * ((bottom - top + step - 1) / step)
    val stop = limit * count
    var sum = 0f
    var y = top
    while (y < bottom) {
        val a = y * ref.width
        val b = (y + dy) * alt.width + dx
        var x = left
        while (x < right) {
            sum += abs(ref.data[a + x] - alt.data[b + x])
            x += step
        }
        if (sum > stop) return Float.MAX_VALUE
        y += step
    }
    return sum / count
}

fun align(ref: GrayImage, alt: GrayImage, tile: Int = 16, search: Int = 3) = align(pyramid(ref), pyramid(alt), tile, search)

fun align(ref: List<GrayImage>, alt: List<GrayImage>, tile: Int = 16, search: Int = 3): MotionField {
    // Whole-picture shake first: it is by far the largest movement
    var gx = 0
    var gy = 0
    for (level in ref.indices.reversed()) {
        val r = ref[level]
        val reach = if (level == ref.lastIndex) minOf(16, minOf(r.width, r.height) / 4) else 2
        gx *= 2
        gy *= 2
        val step = if (level == 0) 4 else if (level == 1) 2 else 1
        val mx = r.width / 8
        val my = r.height / 8
        var best = Float.MAX_VALUE
        var bx = gx
        var by = gy
        for (dy in gy - reach..gy + reach) for (dx in gx - reach..gx + reach) {
            val d = difference(r, alt[level], mx, my, r.width - mx, r.height - my, dx, dy, step, best)
            if (d < best) {
                best = d
                bx = dx
                by = dy
            }
        }
        gx = bx
        gy = by
    }

    // Then each tile on its own, coarse to fine
    var coarse: MotionField? = null
    val startLevel = minOf(2, ref.lastIndex)
    for (level in startLevel downTo 0) {
        val r = ref[level]
        val a = alt[level]
        val field = MotionField((r.width + tile - 1) / tile, (r.height + tile - 1) / tile, tile)
        val wholeX = gx shr level
        val wholeY = gy shr level
        val parent = coarse
        parallelChunks(field.rows, 4) { from, until ->
            for (ty in from until until) for (tx in 0 until field.columns) {
                val x0 = minOf(tx * tile, maxOf(0, r.width - tile))
                val y0 = minOf(ty * tile, maxOf(0, r.height - tile))
                val x1 = minOf(x0 + tile, r.width)
                val y1 = minOf(y0 + tile, r.height)
                var bx = wholeX
                var by = wholeY
                var best = difference(r, a, x0, y0, x1, y1, bx, by, 1, Float.MAX_VALUE)
                fun consider(dx: Int, dy: Int) {
                    // must be clearly better, or noise would pull still areas around
                    val d = difference(r, a, x0, y0, x1, y1, dx, dy, 1, best * 0.97f)
                    if (d < best * 0.97f) {
                        best = d
                        bx = dx
                        by = dy
                    }
                }
                if (parent != null) {
                    val px = minOf(tx / 2, parent.columns - 1)
                    val py = minOf(ty / 2, parent.rows - 1)
                    consider(parent.dx(px, py) * 2, parent.dy(px, py) * 2)
                }
                val cx = bx
                val cy = by
                val reach = if (level == startLevel) search + 1 else 2
                for (dy in cy - reach..cy + reach) for (dx in cx - reach..cx + reach) if (dx != cx || dy != cy) consider(dx, dy)
                field.x[ty * field.columns + tx] = bx
                field.y[ty * field.columns + tx] = by
            }
        }
        coarse = field
    }
    return coarse!!
}
