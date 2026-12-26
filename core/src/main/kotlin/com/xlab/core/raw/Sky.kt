package com.xlab.core.raw

import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow

/**
 * The night sky in a picture. A camera's reading aims at grey, so it comes out as light as a wall, and as next to no light comes from
 * it, that shows mostly noise. There is nothing in it to lose, so it may be darker and smoother than anything else.
 *
 * It is what is even, reaches the upper edge of the picture and has less light than [LIMIT]. The phone measured 17 to 98 millionths of
 * its own exposure from skies at night and never less than 230 from walls by lamplight. A sky that gets lighter toward the horizon may
 * cross that, so what is done to it fades from [FADES] on. [light], [red] and [blue] are every fourth pixel,
 * [across] in a row, times the gain. [unit] is what one of that light would be, [noise] the variance of a place with so much light and
 * [veil] the haze before it.
 */
internal class Sky(light: FloatArray, red: FloatArray, blue: FloatArray, across: Int, unit: Float, rotation: Int, noise: (Int, Int, Float) -> Float, veil: (Int, Int) -> Float) {
    private val columns = maxOf(1, across / EACH)
    private val rows = maxOf(1, light.size / across / EACH)

    /** The cells with nothing but sky, and how many of all that is. */
    private val found = BooleanArray(columns * rows)

    /** How much is done to each cell, and its light without the haze. */
    private val much: FloatArray
    private val clear: FloatArray
    val share: Float

    /** How many stops of light it has. */
    val level: Float

    /** How much neighbors in it differ, as a variance. Real noise is stronger than what a phone tells about it. */
    val rough: Float

    /** Maps with one more cell around the picture: how much of each cell is sky well inside, and what the sky looks like there. */
    private val wide = across * 4 / CELL + 4
    private val high = light.size / across * 4 / CELL + 4
    private val inside = FloatArray(wide * high)
    private val maps = Array(3) { FloatArray(wide * high) }

    init {
        val cells = arrayOf(light, red, blue).map { a ->
            FloatArray(columns * rows) { c ->
                var sum = 0f
                for (j in 0 until EACH) for (i in 0 until EACH) sum += a[minOf(c / columns * EACH + j, light.size / across - 1) * across + minOf(c % columns * EACH + i, across - 1)]
                sum / (EACH * EACH)
            }
        }
        val even = BooleanArray(columns * rows) { c ->
            var sum = 0f
            var squares = 0f
            var n = 0
            near(c) { k ->
                sum += cells[0][k]
                squares += cells[0][k] * cells[0][k]
                n++
            }
            val middle = sum / n
            middle < LIMIT * unit && squares / n - middle * middle < EVEN * EVEN * middle * middle + 2f * noise(centre(c % columns), centre(c / columns), middle)
        }
        // from the upper edge on, wherever the phone was held
        val open = ArrayDeque<Int>()
        fun reach(x: Int, y: Int) {
            if (x !in 0 until columns || y !in 0 until rows) return
            val c = y * columns + x
            if (!even[c] || found[c]) return
            found[c] = true
            open += c
        }
        when (rotation) {
            90 -> for (y in 0 until rows) reach(0, y)
            180 -> for (x in 0 until columns) reach(x, rows - 1)
            270 -> for (y in 0 until rows) reach(columns - 1, y)
            else -> for (x in 0 until columns) reach(x, 0)
        }
        val upper = open.toIntArray()
        while (open.isNotEmpty()) {
            val c = open.removeLast()
            val x = c % columns
            val y = c / columns
            reach(x - 1, y)
            reach(x + 1, y)
            reach(x, y - 1)
            reach(x, y + 1)
        }
        fun middle(from: List<Int> = found.indices.filter { found[it] }, of: (Int) -> Float) = from.map(of).sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
        // the sky lies behind everything, so what is darker stands before it, however even it is
        // At the upper edge it is darkest
        val usual = minOf(middle { cells[0][it] }, middle(upper.toList()) { cells[0][it] })
        for (c in found.indices) if (cells[0][c] < BEFORE * usual) found[c] = false
        // a tree nearby makes a place look uneven, but what looks like the sky beside it is sky
        val sure = found.copyOf()
        for (c in found.indices) if (!sure[c]) {
            var sum = 0f
            var n = 0
            near(c) { k ->
                if (sure[k]) {
                    sum += cells[0][k]
                    n++
                }
            }
            found[c] = n > 0 && abs(cells[0][c] - sum / n) < EVEN * sum / n
        }
        val many = found.count { it }
        share = many / (columns * rows).toFloat()
        // the middle one of all cells tells, so that no lamp, star or wire counts
        clear = FloatArray(found.size) { if (found[it]) maxOf(0f, cells[0][it] - veil(centre(it % columns), centre(it / columns))) else 0f }
        level = stops(middle { clear[it] })
        much = FloatArray(found.size) { if (found[it]) 1f - smooth(FADES, FADES_OUT, stops(cells[0][it] / unit * 1e3f)) else 0f }
        rough = middle { c ->
            var squares = 0f
            for (j in 0 until EACH) for (i in 0 until EACH) squares += (light[minOf(c / columns * EACH + j, light.size / across - 1) * across + minOf(c % columns * EACH + i, across - 1)] - cells[0][c]).let { it * it }
            squares / (EACH * EACH)
        }
        if (many > 0) for (y in 0 until high) for (x in 0 until wide) {
            val cx = (x - 1).coerceIn(0, columns - 1)
            val cy = (y - 1).coerceIn(0, rows - 1)
            val i = y * wide + x
            inside[i] = if ((-1..1).all { j -> (-1..1).all { k -> found[(cy + j).coerceIn(0, rows - 1) * columns + (cx + k).coerceIn(0, columns - 1)] } }) much[cy * columns + cx] else 0f
            var n = 0
            near(cy * columns + cx) { k ->
                if (found[k]) {
                    for (m in 0..2) maps[m][i] += cells[m][k]
                    n++
                }
            }
            for (m in 0..2) maps[m][i] /= maxOf(n, 1)
        }
    }

    private fun centre(cell: Int) = cell * CELL + CELL / 2

    private inline fun near(c: Int, use: (Int) -> Unit) {
        for (y in maxOf(0, c / columns - REACH)..minOf(rows - 1, c / columns + REACH)) for (x in maxOf(0, c % columns - REACH)..minOf(columns - 1, c % columns + REACH)) use(y * columns + x)
    }

    /** Tells for every cell where its middle is, whether it is sky, how much is to be done to it and its light without the haze. */
    fun each(use: (Int, Int, Boolean, Float, Float) -> Unit) = found.forEachIndexed { c, sky -> use(centre(c % columns), centre(c / columns), sky, much[c], clear[c]) }

    private var smooth = inside
    private var narrow = wide
    private var step = CELL

    /**
     * Leaves out what stands before the sky, like a mast or a wire, given how bright blocks of 8x8 pixels are, [across] in a row, before
     * the [gain]. In a block it stands out clearly, while a single pixel of it looks like noise.
     */
    fun leaveOut(blocks: FloatArray, across: Int, gain: Float) {
        val down = blocks.size / across
        val here = FloatArray(blocks.size) { between(inside, wide, CELL, it % across * BLOCK + BLOCK / 2, it / across * BLOCK + BLOCK / 2) }
        val apart = FloatArray(blocks.size) { if (here[it] == 0f) 0f else (blocks[it] * gain - look(0, it % across * BLOCK + BLOCK / 2, it / across * BLOCK + BLOCK / 2)).let { d -> d * d } }
        val noise = here.indices.filter { here[it] > 0.99f }.map { apart[it] }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] / MEDIAN } + 1e-12f
        val stands = FloatArray(blocks.size) { smooth(STANDS * STANDS, 2.5f * STANDS * STANDS, apart[it] / noise) }
        narrow = across + 3
        step = BLOCK
        smooth = FloatArray(narrow * (down + 3)) { i ->
            val x = (i % narrow - 1).coerceIn(0, across - 1)
            val y = (i / narrow - 1).coerceIn(0, down - 1)
            var most = 0f
            for (j in maxOf(0, y - 1)..minOf(down - 1, y + 1)) for (k in maxOf(0, x - 1)..minOf(across - 1, x + 1)) most = maxOf(most, stands[j * across + k])
            here[y * across + x] * (1f - most)
        }
    }

    /** How much of this place is sky with nothing before it, 0 to 1. */
    fun at(x: Int, y: Int) = between(smooth, narrow, step, x, y)

    /** What the sky looks like here: brightness ([map] 0), red (1) and blue (2) against green. */
    fun look(map: Int, x: Int, y: Int) = between(maps[map], wide, CELL, x, y)

    private fun between(a: FloatArray, wide: Int, cell: Int, x: Int, y: Int): Float {
        val gx = (x + cell / 2) / cell
        val gy = (y + cell / 2) / cell
        val ax = (x + cell / 2) / cell.toFloat() - gx
        val ay = (y + cell / 2) / cell.toFloat() - gy
        fun row(j: Int) = a[j * wide + gx].let { it + (a[j * wide + gx + 1] - it) * ax }
        return row(gy).let { it + (row(gy + 1) - it) * ay }
    }

    /** By how many stops a piece of sky gets darker that would have [shown] stops, of which [black] is taken away at the end. What is dark already stays,
     * and what is dark enough moves by the [asked] stops. */
    fun darker(shown: Float, black: Float, asked: Float) = (shown - log2(DARK * 2f.pow(asked) + black)).coerceIn(0f, MOST) * smooth(0.03f, 0.1f, share)

    /** How much of that goes for light of this many [stops] where the sky has [level]. A dark tree gets darker as well, or it would melt into the sky. */
    fun concerns(stops: Float, level: Float) = 1f - smooth(level + 0.7f, level + 2.7f, stops)

    companion object {
        const val CELL = 16
        private const val EACH = CELL / 4
        private const val BLOCK = 8

        /** The middle one of many squares of noise is this share of their average. */
        private const val MEDIAN = 0.455f

        /** How many times the noise a block differs that is more than sky. */
        private const val STANDS = 3f
        private const val REACH = 3
        private const val LIMIT = 150e-6f

        /** In stops of a thousandth of the exposure: 60 and 150 millionths. */
        private const val FADES = -4.06f
        private const val FADES_OUT = -2.74f

        /** How much it may differ within seven cells, as a share of its light. */
        private const val EVEN = 0.12f

        /** What has less than this share of the sky's light stands before it. */
        private const val BEFORE = 0.6f

        /** The light that is shown as 30 of 255. */
        private const val DARK = 0.0146f
        private const val MOST = 1.3f

        /** How much of the noise in the sky goes. The rest hides the steps between so few levels. */
        const val CALM = 0.85f
    }
}
