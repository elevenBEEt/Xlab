package com.xlab.core.camera

import com.xlab.core.face.Area
import com.xlab.core.parallelChunks
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import kotlin.math.sqrt

/** Where the lens is put to look at something far, in diopters. Photos of one yard were sharp with it at 0.11, 0.25 and 0.52. */
const val FAR = 0.3f

/** From here on, in diopters, a far place is clearly blurred. */
private const val NEAR = 1.2f

/** Time times ISO. In the darkest places this phone's live picture ends at 1792e9. Wrong answers were only seen close to that. */
private const val DARK = 1000e9

/** Nobody chose where the lens should stand, and there is [room] for the frames it takes to look. */
fun mayLookFar(tapped: Boolean, onFace: Boolean, held: Boolean, byHand: Boolean, room: Boolean): Boolean = !tapped && !onFace && !held && !byHand && room

/** So much longer than usual frames with these exposures, in nanoseconds, may take: twice their own time. */
fun extraWaitMs(exposures: List<Long>): Long = exposures.sum() / 500_000

/**
 * Whether the camera may be wrong about something far away. In the dark it sometimes stops with the lens close by and calls that sharp.
 * [light] is time times ISO. A [face] is looked after by its size instead, see [misses].
 */
fun mayBeFar(lens: Float?, light: Double, face: Area?): Boolean = lens != null && lens > NEAR && light >= DARK && face == null

/**
 * So many parts of the picture were clearly [sharper] with the lens far away, so many of them in the [middle], and so many [softer]. [inside]
 * counts the softer ones that are not close to the edge.
 */
data class Compared(val sharper: Int, val middle: Int, val softer: Int, val inside: Int, val far: Boolean)

/** Pixels in a cell, so that most of the grain is gone and an edge that is out of focus is still wide. */
private const val CELL = 8

/** Cells along a part of the picture. */
private const val PART = 32

/** Cells around a lamp that do not count: out of focus it is a white disc with an edge as sharp as any. */
private const val LAMP = 5

/** This share of the middle third has to get sharper. Someone close by would be there, maybe too dark to see them get softer. */
private const val MOST = 0.45f

/**
 * So many parts have to get sharper for each one that gets softer, which may be grain or something that moved. In photos turned back into
 * sensor frames it was 17 or more for a far yard, and 4.4 or less with a person close by.
 */
private const val FOR_EACH = 8

/**
 * Only parts closer to the edge than this share may get softer. Anywhere else a single one means that something is close by, like a cup on a
 * table. In photos of far yards turned back into sensor frames there was none.
 */
private const val EDGE = 5

/** So much more detail is clearly sharper, and so little more is already softer. */
private const val SHARPER = 1.5f
private const val SOFTER = 1.4f

/** How many times the possible error a difference has to be. */
private const val SURE = 3f

/**
 * Compares a frame taken with the lens where the camera left it, [near], with one of the same place taken with the lens [far] away. Far is
 * only right when the middle gets clearly sharper, nothing there gets softer and next to nothing at the edge: someone close by would get softer, whatever is behind them.
 */
fun compare(near: RawSource, far: RawSource, meta: RawMeta): Compared {
    if (near.width != far.width || near.height != far.height) return Compared(0, 0, 0, 0, false)
    val a = Cells(near, meta)
    val b = Cells(far, meta)
    val white = BooleanArray(a.w * a.h) { a.white[it] || b.white[it] }
    spread(white, a.w, a.h)
    val across = a.w / PART
    val down = a.h / PART
    val sharper = BooleanArray(across * down)
    val softer = BooleanArray(across * down)
    parallelChunks(across * down, 1) { from, _ ->
        val (before, unsureBefore) = a.detail(from % across * PART, from / across * PART, white)
        val (after, unsureAfter) = b.detail(from % across * PART, from / across * PART, white)
        val unsure = sqrt(unsureBefore + unsureAfter)
        sharper[from] = after > SHARPER * before && after - before > SURE * unsure
        softer[from] = before > SOFTER * after && before - after > SURE * unsure
    }
    fun within(part: Int) = (0 until across * down).filter { it % across in across / part until across - across / part && it / across in down / part until down - down / part }
    val middle = within(3)
    val inside = within(EDGE).count { softer[it] }
    val there = middle.count { sharper[it] }
    val up = sharper.count { it }
    val lost = softer.count { it }
    return Compared(up, there, lost, inside, inside == 0 && there > 0 && there >= MOST * middle.size && up >= FOR_EACH * lost)
}

/** The green of a frame in cells of [CELL] pixels, once from the rows with red and once from those with blue. The grain of the two has nothing in common. */
private class Cells(frame: RawSource, meta: RawMeta) {
    val w = frame.width / CELL
    val h = frame.height / CELL
    val white = BooleanArray(w * h)
    private val one = FloatArray(w * h)
    private val two = FloatArray(w * h)

    init {
        val limit = 0.95f * meta.white
        parallelChunks(h, 16) { from, until ->
            val line = ShortArray(frame.width)
            for (y in from until until) for (j in 0 until CELL) {
                frame.row(y * CELL + j, line, 0)
                val sums = if (j % 2 == 0) one else two
                val first = if (meta.cfa.channel(0, j) == 1) 0 else 1
                for (x in 0 until w) {
                    var sum = 0
                    for (i in x * CELL + first until (x + 1) * CELL step 2) {
                        val v = line[i].toInt() and 0xffff
                        sum += v
                        if (v >= limit) white[y * w + x] = true
                    }
                    sums[y * w + x] += sum.toFloat()
                }
            }
        }
    }

    /**
     * How much the light bends from cell to cell in a part of the picture, squared, and the square of how far that may be off. Both greens are
     * multiplied instead of squaring one, so grain adds to it as often as it takes away, and does not pass for detail.
     */
    fun detail(left: Int, top: Int, skip: BooleanArray): Pair<Float, Float> {
        var sum = 0f
        var squares = 0f
        for (y in maxOf(top, 1) until minOf(top + PART, h - 1)) for (x in maxOf(left, 1) until minOf(left + PART, w - 1)) {
            val i = y * w + x
            if (skip[i]) continue
            for (step in intArrayOf(1, w)) {
                val v = (one[i - step] - 2 * one[i] + one[i + step]) * (two[i - step] - 2 * two[i] + two[i + step])
                sum += v
                squares += v * v
            }
        }
        return sum to squares
    }
}

/** Marks everything within [LAMP] cells too. */
private fun spread(marks: BooleanArray, w: Int, h: Int) {
    for (across in listOf(true, false)) {
        val lines = if (across) h else w
        val length = if (across) w else h
        for (line in 0 until lines) {
            fun at(i: Int) = if (across) line * w + i else i * w + line
            var last = -LAMP - 1
            val near = BooleanArray(length)
            for (i in 0 until length) { if (marks[at(i)]) last = i; if (i - last <= LAMP) near[i] = true }
            last = length + LAMP + 1
            for (i in length - 1 downTo 0) { if (marks[at(i)]) last = i; if (last - i <= LAMP) near[i] = true }
            for (i in 0 until length) marks[at(i)] = near[i]
        }
    }
}
