package com.xlab.core.edit

/** Points of a curve from left to right. None is a straight line. */
typealias Points = List<Pair<Float, Float>>

/** The nearest two points of a curve can be. */
const val CURVE_GAP = 0.02f

private val straight: Points = listOf(0f to 0f, 1f to 1f)

/** The points as a person sees them: a straight line has its two ends. */
fun Points.shown(): Points = ifEmpty { straight }

/** A straight line needs no points, so nothing counts as changed. */
internal fun Points.plain(): Points = if (this == straight) emptyList() else this

/** With one more point, and which one that is. Null where the points beside it leave no room. */
fun Points.withPoint(x: Float, y: Float): Pair<Points, Int>? {
    val at = shown().count { it.first < x }.coerceIn(1, shown().size - 1)
    if (shown()[at].first - shown()[at - 1].first < 2.01f * CURVE_GAP) return null
    return shown().toMutableList().apply { add(at, x to y) }.moved(at, x, y) to at
}

/** Point [at] moved, but never past its neighbours. */
fun Points.moved(at: Int, x: Float, y: Float): Points {
    val p = shown()
    val low = if (at == 0) 0f else p[at - 1].first + CURVE_GAP
    val high = if (at == p.size - 1) 1f else p[at + 1].first - CURVE_GAP
    return p.mapIndexed { i, point -> if (i == at) (if (low < high) x.coerceIn(low, high) else point.first) to y.coerceIn(0f, 1f) else point }.plain()
}

/** Without point [at]. The two ends stay. */
fun Points.without(at: Int): Points = if (at <= 0 || at >= shown().size - 1) this else shown().filterIndexed { i, _ -> i != at }.plain()
