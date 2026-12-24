package com.xlab.core.raw

/** Reflects without repeating the edge, so the color pattern stays in step. */
private fun mirror(i: Int, n: Int): Int = if (i < 0) -i else if (i >= n) 2 * n - 2 - i else i

/** Fills in the two missing colors at one pixel (Malvar, He and Cutler). */
fun demosaicPixel(b: BayerImage, cfa: Cfa, x: Int, y: Int, out: FloatArray) {
    val w = b.width
    val d = b.data
    val h = b.height
    val ym2 = mirror(y - 2, h) * w
    val ym1 = mirror(y - 1, h) * w
    val y0 = y * w
    val yp1 = mirror(y + 1, h) * w
    val yp2 = mirror(y + 2, h) * w
    val xm2 = mirror(x - 2, w)
    val xm1 = mirror(x - 1, w)
    val xp1 = mirror(x + 1, w)
    val xp2 = mirror(x + 2, w)
    val c = d[y0 + x]
    val sides = d[y0 + xm1] + d[y0 + xp1]
    val ends = d[ym1 + x] + d[yp1 + x]
    val corners = d[ym1 + xm1] + d[ym1 + xp1] + d[yp1 + xm1] + d[yp1 + xp1]
    val farSides = d[y0 + xm2] + d[y0 + xp2]
    val farEnds = d[ym2 + x] + d[yp2 + x]
    val own = cfa.channel(x, y)
    if (own == 1) {
        val across = (5f * c + 4f * sides - corners - farSides + 0.5f * farEnds) / 8f
        val along = (5f * c + 4f * ends - corners - farEnds + 0.5f * farSides) / 8f
        out[1] = c
        val sideChannel = cfa.channel(x + 1, y)
        out[sideChannel] = across
        out[2 - sideChannel] = along
    } else {
        out[own] = c
        out[1] = (4f * c + 2f * (sides + ends) - farSides - farEnds) / 8f
        out[2 - own] = (6f * c + 2f * corners - 1.5f * (farSides + farEnds)) / 8f
    }
}
