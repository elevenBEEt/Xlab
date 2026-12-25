package com.xlab.core.raw

import kotlin.math.abs

/** Reflects without repeating the edge, so the color pattern stays in step. */
private fun mirror(i: Int, n: Int): Int = if (i < 0) -i else if (i >= n) 2 * n - 2 - i else i

/** A value may lie beyond both its neighbors by a fifth to a quarter of theirs. More is an overshoot, a dark or colored dot beside a bright edge. */
private fun within(v: Float, a: Float, b: Float): Float {
    val low = minOf(a, b)
    val high = maxOf(a, b)
    return v.coerceIn(low - 0.2f * abs(low), high + 0.25f * abs(high))
}

private const val TINY = 1e-6f

/** Green everywhere: across and along the picture, each counting less the more the picture changes that way. */
private fun greenAt(b: BayerImage, cfa: Cfa, x0: Int, y0: Int): Float {
    val x = mirror(x0, b.width)
    val y = mirror(y0, b.height)
    fun at(dx: Int, dy: Int) = b.data[mirror(y + dy, b.height) * b.width + mirror(x + dx, b.width)]
    val c = at(0, 0)
    if (cfa.channel(x, y) == 1) return c
    val left = at(-1, 0)
    val right = at(1, 0)
    val up = at(0, -1)
    val down = at(0, 1)
    val bendAcross = 2f * c - at(-2, 0) - at(2, 0)
    val bendAlong = 2f * c - at(0, -2) - at(0, 2)
    val across = within((left + right) / 2f + bendAcross / 4f, left, right)
    val along = within((up + down) / 2f + bendAlong / 4f, up, down)
    val changeAcross = abs(left - right) + abs(bendAcross) + TINY
    val changeAlong = abs(up - down) + abs(bendAlong) + TINY
    return (across * changeAlong + along * changeAcross) / (changeAcross + changeAlong)
}

/**
 * Fills in the two missing colors at one pixel. Green comes first, along edges instead of across them. The others follow from how much
 * they differ from green next door, where the neighbor that is as bright as this pixel counts most: across the edge of a dark beam
 * before a bright sky the difference belongs to something else.
 */
fun demosaicPixel(b: BayerImage, cfa: Cfa, x: Int, y: Int, out: FloatArray) {
    val g = greenAt(b, cfa, x, y)
    fun between(x1: Int, y1: Int, x2: Int, y2: Int): Float {
        val g1 = greenAt(b, cfa, x1, y1)
        val g2 = greenAt(b, cfa, x2, y2)
        val d1 = b.data[mirror(y1, b.height) * b.width + mirror(x1, b.width)] - g1
        val d2 = b.data[mirror(y2, b.height) * b.width + mirror(x2, b.width)] - g2
        val least = 0.05f * abs(g) + 1e-3f
        val apart1 = abs(g1 - g) + least
        val apart2 = abs(g2 - g) + least
        return (d1 * apart2 + d2 * apart1) / (apart1 + apart2)
    }
    out[1] = g
    val own = cfa.channel(x, y)
    if (own == 1) {
        val side = cfa.channel(x + 1, y)
        out[side] = g + between(x - 1, y, x + 1, y)
        out[2 - side] = g + between(x, y - 1, x, y + 1)
    } else {
        out[own] = b.data[y * b.width + x]
        out[2 - own] = g + (between(x - 1, y - 1, x + 1, y + 1) + between(x + 1, y - 1, x - 1, y + 1)) / 2f
    }
}
