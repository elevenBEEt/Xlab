package com.xlab.core.raw

import com.xlab.core.parallelChunks

/**
 * What is left of color noise after averaging the pixels nearby are blotches, and in the dark they are as strong as real colors.
 * So the picture is also looked at in cells of 8x8 and of 32x32 pixels, which take the color of the cells around them that look the
 * same within the noise. Then, from coarse to fine, colors that differ from the coarser ones by no more than noise would give way.
 */
internal class Blotches(merged: MergedRaw, private val m: RawMeta, private val wb: FloatArray, private val denoise: Float) {
    /** A small picture: brightness, red and blue against green, and the noise these have, as a variance. */
    private class Level(val columns: Int, val rows: Int) {
        val light = FloatArray(columns * rows)
        var red = FloatArray(columns * rows)
        var blue = FloatArray(columns * rows)

        /** How far two cells may lie apart, and how far one may lie from the color of its surroundings, which only the small cells need. */
        val alike = FloatArray(columns * rows)
        val own = FloatArray(columns * rows)
    }

    private val cells: Level

    /** How bright cells of 8x8 pixels are, [columns] in a row. */
    val light get() = cells.light
    val columns get() = cells.columns

    init {
        cells = measure(merged)
        val large = shrink(cells)
        average(large, null)
        average(cells, large)
    }

    private fun measure(merged: MergedRaw): Level {
        val w = merged.image.width
        val h = merged.image.height
        val hw = w / 2
        val hh = h / 2
        val data = merged.image.data
        val out = Level((hw + CELL - 1) / CELL, (hh + CELL - 1) / CELL)
        parallelChunks(out.rows, 4) { from, until ->
            val k = FloatArray(4)
            val most = FloatArray(4)
            val sum = FloatArray(4)
            for (cy in from until until) for (cx in 0 until out.columns) {
                val across = minOf(hw, (cx + 1) * CELL) - cx * CELL
                val down = minOf(hh, (cy + 1) * CELL) - cy * CELL
                val u = (2 * CELL * cx + CELL) / (w - 1f)
                val v = (2 * CELL * cy + CELL) / (h - 1f)
                val full = fullAt(m, wb, u, v)
                for (p in 0..3) {
                    k[p] = wb[p] * (m.shading?.gain(p, u, v) ?: 1f)
                    most[p] = full / k[p]
                    sum[p] = 0f
                }
                var frames = 0f
                for (y in cy * CELL until cy * CELL + down) for (x in cx * CELL until cx * CELL + across) {
                    for (j in 0..1) for (i in 0..1) m.cfa.plane(i, j).let { p -> sum[p] += minOf(most[p], data[(2 * y + j) * w + 2 * x + i]) }
                    frames += merged.weights?.get(y * hw + x) ?: merged.frames
                }
                val n = across * down
                fun noise(p: Int) = (m.noiseS * maxOf(sum[p] / n, 0f) + m.noiseO) * k[p] * k[p] / frames
                val green = (sum[1] * k[1] + sum[2] * k[2]) / (2 * n)
                val noiseGreen = (noise(1) + noise(2)) / 4f
                val i = cy * out.columns + cx
                out.red[i] = sum[0] * k[0] / n - green
                out.blue[i] = sum[3] * k[3] / n - green
                out.light[i] = green + (out.red[i] + out.blue[i]) / 4f
                val colors = noise(0) + 2f * noiseGreen + noise(3)
                out.alike[i] = ALIKE * denoise * ((noise(0) + 4f * noiseGreen + noise(3)) / 16f + LESS * colors)
                out.own[i] = APART * denoise * colors
            }
        }
        return out
    }

    private fun shrink(a: Level) = Level((a.columns + CELL - 1) / CELL, (a.rows + CELL - 1) / CELL).also { out ->
        for (y in 0 until out.rows) for (x in 0 until out.columns) {
            val rows = y * CELL until minOf(a.rows, (y + 1) * CELL)
            val columns = x * CELL until minOf(a.columns, (x + 1) * CELL)
            val i = y * out.columns + x
            val n = rows.count() * columns.count()
            fun mean(of: FloatArray): Float {
                var sum = 0f
                for (j in rows) for (k in columns) sum += of[j * a.columns + k]
                return sum / n
            }
            out.light[i] = mean(a.light)
            out.red[i] = mean(a.red)
            out.blue[i] = mean(a.blue)
            out.alike[i] = mean(a.alike) / n
        }
    }

    /** Gives each cell the color of those around it that look the same, and then that of the [coarser] ones where it hardly differs. */
    private fun average(a: Level, coarser: Level?) {
        val red = FloatArray(a.red.size)
        val blue = FloatArray(a.red.size)
        parallelChunks(a.rows, 4) { from, until ->
            for (y in from until until) for (x in 0 until a.columns) {
                val at = y * a.columns + x
                val limit = 1f / (a.alike[at] + 1e-14f)
                var sr = 0f
                var sb = 0f
                var weights = 0f
                for (j in maxOf(0, y - REACH)..minOf(a.rows - 1, y + REACH)) for (i in maxOf(0, x - REACH)..minOf(a.columns - 1, x + REACH)) {
                    val k = j * a.columns + i
                    val dl = a.light[k] - a.light[at]
                    val dr = a.red[k] - a.red[at]
                    val db = a.blue[k] - a.blue[at]
                    val t = 1f - (dl * dl + LESS * (dr * dr + db * db)) * limit
                    if (t > 0f) {
                        sr += dr * t
                        sb += db * t
                        weights += t
                    }
                }
                red[at] = a.red[at] + sr / weights
                blue[at] = a.blue[at] + sb / weights
                if (coarser != null) settle(coarser, x, y, a.own[at], red, blue, at)
            }
        }
        a.red = red
        a.blue = blue
    }

    /** Moves a color to that of the [coarser] picture, the less the more it differs. [noise] is the variance of a color before it was averaged. */
    private fun settle(coarser: Level, x: Int, y: Int, noise: Float, red: FloatArray, blue: FloatArray, i: Int) {
        val fx = ((x - (CELL - 1) / 2f) / CELL).coerceIn(0f, coarser.columns - 1f)
        val fy = ((y - (CELL - 1) / 2f) / CELL).coerceIn(0f, coarser.rows - 1f)
        val x0 = fx.toInt()
        val x1 = minOf(x0 + 1, coarser.columns - 1)
        val up = fy.toInt() * coarser.columns
        val down = minOf(fy.toInt() + 1, coarser.rows - 1) * coarser.columns
        fun at(a: FloatArray): Float {
            val p = a[up + x0] + (a[down + x0] - a[up + x0]) * (fy - fy.toInt())
            val q = a[up + x1] + (a[down + x1] - a[up + x1]) * (fy - fy.toInt())
            return p + (q - p) * (fx - x0)
        }
        val r = at(coarser.red)
        val b = at(coarser.blue)
        val dr = red[i] - r
        val db = blue[i] - b
        val apart = dr * dr + db * db
        val stays = apart / (apart + noise + 1e-14f)
        red[i] = r + dr * stays
        blue[i] = b + db * stays
    }

    /** Settles the color of the block of 2x2 pixels at [x] and [y], stored at [i]. [variance] is that of the brightness of one pixel. */
    fun settle(x: Int, y: Int, variance: Float, red: FloatArray, blue: FloatArray, i: Int) = settle(cells, x, y, FINE * denoise * variance, red, blue, i)

    private companion object {
        /** Blocks of 2x2 pixels along each side of a cell, and cells along each side of a larger one. */
        const val CELL = 4
        const val REACH = 4
        const val LESS = 0.35f

        /** How far cells may differ and still be the same thing, as a multiple of the noise of one. Two of them differ by twice that noise. */
        const val ALIKE = 16f

        /** What averaging about 50 cells leaves of their noise, four times over. */
        const val APART = 0.3f

        /** The same for blocks, from the variance of brightness, which white balance makes smaller than that of colors. */
        const val FINE = 1.4f
    }
}
