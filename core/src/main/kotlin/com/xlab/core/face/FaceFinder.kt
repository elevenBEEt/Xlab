package com.xlab.core.face

import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import java.io.DataInputStream
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/** A part of the picture as the sensor sees it, each side from 0 to 1. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float)

/** A square with a face in it, in pixels. [votes] of the squares that were tried agreed on it. */
data class Face(val x: Int, val y: Int, val size: Int, val votes: Int)

/**
 * Finds upright faces seen from the front, only where they are and nothing about whose they are, so that the photo can be made
 * bright enough for them. This is the method of Viola and Jones with the table of OpenCV: many tiny questions about whether one
 * rectangle is brighter than another, most places being ruled out after the first few.
 */
object FaceFinder {
    private const val WINDOW = 20
    private const val GROW = 1.2f

    /** So many overlapping squares must agree. A real face is found many times over, a chance likeness once or twice. */
    private const val AGREE = 7

    /** Fewer than [AGREE] but at least this many are worth a second look, if the face would be a [CLOSE]th of the short side or larger. */
    private const val MAYBE = 3
    private const val CLOSE = 4

    /** So many squares have to agree in the second look, in the picture as it is and in the mirror. Chance likenesses reached 11. */
    private const val AGREE_AGAIN = 12

    /** Ends of every stage in [nodes] and what it takes to pass it. */
    private class Table(val ends: IntArray, val limits: FloatArray, val nodes: IntArray, val levels: FloatArray, val leaves: FloatArray)

    /**
     * Every tree asks at most two questions of up to three rectangles each. In [Table.nodes] a question takes 17 numbers: where to go for
     * darker and for brighter (1 is the second question, 0 and below the leaves), then left, top, width, height and weight of its rectangles.
     */
    private const val NODE = 17

    private val table: Table by lazy {
        val ends = ArrayList<Int>()
        val limits = ArrayList<Float>()
        val nodes = ArrayList<Int>()
        val levels = ArrayList<Float>()
        val leaves = ArrayList<Float>()
        DataInputStream(checkNotNull(FaceFinder::class.java.getResourceAsStream("frontal.table")) { "The table of faces is missing" }.buffered()).use { s ->
            check(s.readInt() == 0x58463100) { "Not a table of faces" }
            repeat(s.readUnsignedShort()) {
                val trees = s.readUnsignedShort()
                limits += s.readFloat()
                repeat(trees) {
                    repeat(2) {
                        repeat(2) { nodes += s.readByte().toInt() }
                        levels += s.readFloat()
                        val n = s.readUnsignedByte()
                        repeat(n) {
                            repeat(4) { nodes += s.readUnsignedByte() }
                            nodes += s.readByte().toInt()
                        }
                        repeat(5 * (3 - n)) { nodes += 0 }
                    }
                    repeat(3) { leaves += s.readFloat() }
                }
                ends += leaves.size / 3
            }
        }
        Table(ends.toIntArray(), limits.toFloatArray(), nodes.toIntArray(), levels.toFloatArray(), leaves.toFloatArray())
    }

    /** All faces of at least [least] pixels in a picture of brightness 0 to 1023, the largest first. */
    fun find(light: IntArray, width: Int, height: Int, least: Int): List<Face> {
        require(light.size == width * height) { "The size does not fit" }
        val table = table
        val found = ArrayList<Face>()
        var scale = maxOf(1f, least / WINDOW.toFloat())
        while (true) {
            val w = (width / scale).toInt()
            val h = (height / scale).toInt()
            if (w <= WINDOW || h <= WINDOW) break
            // looking at every other place only is for the many small ones: it misses faces that are found just often enough
            look(shrunk(light, width, height, w, h), w, h, table, if (scale > 2f) 1 else 2) { x, y ->
                found += Face((x * scale + 0.5f).toInt(), (y * scale + 0.5f).toInt(), (WINDOW * scale + 0.5f).toInt(), 1)
            }
            scale *= GROW
        }
        val all = together(found).sortedByDescending { it.size }
        return all.filter { it.votes >= AGREE }.ifEmpty { all.filter { it.votes >= MAYBE && CLOSE * it.size >= minOf(width, height) && isSure(light, width, height, it) } }
    }

    /**
     * Looks once more and in finer steps at the one place where [face] may be. Hair over the brows or light from the side leaves a real face with
     * few votes, but then it is found many times over, also in the mirror. A window or a basket is not: the table is not the same on both sides.
     */
    private fun isSure(light: IntArray, width: Int, height: Int, face: Face): Boolean {
        val margin = face.size / 4
        val left = maxOf(0, face.x - margin)
        val top = maxOf(0, face.y - margin)
        val w = minOf(width, face.x + face.size + margin) - left
        val h = minOf(height, face.y + face.size + margin) - top
        return listOf(false, true).all { mirrored ->
            val part = IntArray(w * h) { light[(top + it / w) * width + left + if (mirrored) w - 1 - it % w else it % w] }
            var votes = 0
            for (step in -4..4) {
                val scale = face.size * 1.05f.pow(step) / WINDOW
                val across = (w / scale).toInt()
                val down = (h / scale).toInt()
                if (scale >= 1f && across > WINDOW && down > WINDOW) look(shrunk(part, w, h, across, down), across, down, table, 1) { _, _ -> votes++ }
            }
            votes >= AGREE_AGAIN
        }
    }

    private fun shrunk(a: IntArray, width: Int, height: Int, w: Int, h: Int): IntArray {
        if (w == width && h == height) return a
        val out = IntArray(w * h)
        val sx = width / w.toFloat()
        val sy = height / h.toFloat()
        for (y in 0 until h) {
            val fy = ((y + 0.5f) * sy - 0.5f).coerceIn(0f, height - 1.001f)
            val y0 = fy.toInt()
            val ay = fy - y0
            for (x in 0 until w) {
                val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, width - 1.001f)
                val x0 = fx.toInt()
                val ax = fx - x0
                val i = y0 * width + x0
                out[y * w + x] = ((a[i] * (1 - ax) + a[i + 1] * ax) * (1 - ay) + (a[i + width] * (1 - ax) + a[i + width + 1] * ax) * ay + 0.5f).toInt()
            }
        }
        return out
    }

    private fun look(a: IntArray, w: Int, h: Int, t: Table, step: Int, use: (Int, Int) -> Unit) {
        // sums of everything above and to the left, so any rectangle is four reads
        val row = w + 1
        val sum = IntArray(row * (h + 1))
        val squares = LongArray(row * (h + 1))
        for (y in 0 until h) {
            var s = 0
            var q = 0L
            for (x in 0 until w) {
                val v = a[y * w + x]
                s += v
                q += v.toLong() * v
                sum[(y + 1) * row + x + 1] = sum[y * row + x + 1] + s
                squares[(y + 1) * row + x + 1] = squares[y * row + x + 1] + q
            }
        }
        // where the corners of every rectangle lie from the corner of the window
        val nodes = t.nodes
        val from = IntArray(nodes.size / NODE * 3)
        val wide = IntArray(from.size)
        val down = IntArray(from.size)
        val weight = IntArray(from.size)
        for (i in from.indices) {
            val r = i / 3 * NODE + 2 + i % 3 * 5
            from[i] = nodes[r + 1] * row + nodes[r]
            wide[i] = nodes[r + 2]
            down[i] = nodes[r + 3] * row
            weight[i] = nodes[r + 4]
        }
        fun light(i: Int, at: Int): Int {
            val c = at + from[i]
            val d = c + down[i]
            return (sum[d + wide[i]] - sum[d] - sum[c + wide[i]] + sum[c]) * weight[i]
        }
        fun passes(at: Int, one: Float): Boolean {
            var tree = 0
            for (stage in t.ends.indices) {
                var points = 0f
                while (tree < t.ends[stage]) {
                    var node = 2 * tree
                    while (true) {
                        val r = 3 * node
                        val v = light(r, at) + light(r + 1, at) + (if (weight[r + 2] == 0) 0 else light(r + 2, at))
                        val next = nodes[node * NODE + if (v * one < t.levels[node]) 0 else 1]
                        if (next <= 0) {
                            points += t.leaves[3 * tree - next]
                            break
                        }
                        node++
                    }
                    tree++
                }
                if (points < t.limits[stage]) return false
            }
            return true
        }
        val inner = WINDOW - 2
        for (y in 0..h - WINDOW step step) for (x in 0..w - WINDOW step step) {
            val at = y * row + x
            // measured against the contrast in the window, so a face in the shade looks like one in the sun
            val p = at + row + 1
            val total = (sum[p + inner * row + inner] - sum[p + inner * row] - sum[p + inner] + sum[p]).toDouble()
            val square = (squares[p + inner * row + inner] - squares[p + inner * row] - squares[p + inner] + squares[p]).toDouble()
            val spread = square * inner * inner - total * total
            if (spread > 0.0 && passes(at, (1.0 / sqrt(spread)).toFloat())) use(x, y)
        }
    }

    /** Squares that lie nearly in the same place are one face. */
    private fun together(all: List<Face>): List<Face> {
        val group = IntArray(all.size) { it }
        fun root(i: Int): Int {
            var r = i
            while (group[r] != r) r = group[r]
            return r
        }
        for (i in all.indices) for (j in 0 until i) {
            val a = all[i]
            val b = all[j]
            val near = 0.2f * minOf(a.size, b.size)
            if (abs(a.x - b.x) <= near && abs(a.y - b.y) <= near && abs(a.x + a.size - b.x - b.size) <= near && abs(a.y + a.size - b.y - b.size) <= near) group[root(i)] = root(j)
        }
        return all.indices.groupBy { root(it) }.values.filter { it.size >= MAYBE }.map { g ->
            Face(g.sumOf { all[it].x } / g.size, g.sumOf { all[it].y } / g.size, g.sumOf { all[it].size } / g.size, g.size)
        }
    }

    /**
     * The skin of the largest face in a RAW frame, or null. [degrees] is how far the frame has to be turned to the right to stand upright.
     * Reads only every seventh pair of rows.
     */
    fun skinIn(frame: RawSource, meta: RawMeta, degrees: Int): Area? {
        val step = maxOf(2, minOf(frame.width, frame.height) / 200 and 1.inv())
        val w = frame.width / step
        val h = frame.height / step
        val a = ShortArray(frame.width)
        val b = ShortArray(frame.width)
        val quarter = Math.floorMod(degrees / 90, 4)
        val upright = if (quarter % 2 == 0) w to h else h to w
        val light = IntArray(w * h)
        val black = meta.black.average().toFloat()
        for (y in 0 until h) {
            frame.row(y * step, a, 0)
            frame.row(y * step + 1, b, 0)
            for (x in 0 until w) {
                var sum = 0
                for (i in x * step until (x + 1) * step) sum += (a[i].toInt() and 0xffff) + (b[i].toInt() and 0xffff)
                val v = (sum / (2f * step) - black) / (meta.white - black) * (meta.shading?.gain(1, x / (w - 1f), y / (h - 1f)) ?: 1f)
                val at = when (quarter) {
                    0 -> y * w + x
                    1 -> x * h + h - 1 - y
                    2 -> (h - 1 - y) * w + w - 1 - x
                    else -> (w - 1 - x) * h + y
                }
                // the table was learned from ordinary pictures, in which the shadows are lighter than on a sensor
                light[at] = (1023 * v.coerceIn(0f, 1f).pow(0.4f)).toInt()
            }
        }
        val face = find(light, upright.first, upright.second, 30).firstOrNull() ?: return null
        // the middle of it, without hair and what is behind
        val left = (face.x + 0.2f * face.size) / upright.first
        val right = (face.x + 0.8f * face.size) / upright.first
        val top = (face.y + 0.3f * face.size) / upright.second
        val bottom = (face.y + 0.9f * face.size) / upright.second
        return when (quarter) {
            0 -> Area(left, top, right, bottom)
            1 -> Area(top, 1 - right, bottom, 1 - left)
            2 -> Area(1 - right, 1 - bottom, 1 - left, 1 - top)
            else -> Area(1 - bottom, left, 1 - top, right)
        }
    }
}
