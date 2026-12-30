package com.xlab.core.look

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** What this phone's camera gets wrong, corrected before every look. */
data class Correction(
    val red: Float = 0f,
    val green: Float = 0f,
    val blue: Float = 0f,
    val brightness: Float = 0f,
    val saturation: Float = 1f,
)

const val LUT_SIZE = 33

fun luma(p: FloatArray) = 0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2]

/** Moves midtones by [amount] while black stays black and white stays white. */
private fun bend(x: Float, amount: Float) = x + 2f * amount * x * (1f - x)

private fun saturate(p: FloatArray, amount: Float) {
    val l = luma(p)
    for (c in 0..2) p[c] = (l + (p[c] - l) * amount).coerceIn(0f, 1f)
}

/** Smooth curve through the points that never wiggles (monotone cubic). */
fun curveThrough(points: List<Pair<Float, Float>>): (Float) -> Float {
    val n = points.size
    val x = FloatArray(n) { points[it].first }
    val y = FloatArray(n) { points[it].second }
    val d = FloatArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]) }
    val m = FloatArray(n) {
        when {
            it == 0 -> d[0]
            it == n - 1 -> d[n - 2]
            d[it - 1] * d[it] <= 0f -> 0f
            else -> (d[it - 1] + d[it]) / 2f
        }
    }
    for (i in 0 until n - 1) {
        if (d[i] == 0f) {
            m[i] = 0f
            m[i + 1] = 0f
        } else {
            val a = m[i] / d[i]
            val b = m[i + 1] / d[i]
            val s = a * a + b * b
            if (s > 9f) {
                val t = 3f / sqrt(s)
                m[i] = t * a * d[i]
                m[i + 1] = t * b * d[i]
            }
        }
    }
    return { v ->
        if (v <= x[0]) y[0] else if (v >= x[n - 1]) y[n - 1] else {
            var i = 0
            while (v > x[i + 1]) i++
            val h = x[i + 1] - x[i]
            val t = (v - x[i]) / h
            val t2 = t * t
            val t3 = t2 * t
            (2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * h * m[i] + (-2 * t3 + 3 * t2) * y[i + 1] + (t3 - t2) * h * m[i + 1]
        }
    }
}

/**
 * The brightest and the darkest of the three colors follow the [curve] and the one between them keeps its place, so the hue stays.
 * Each on its own would turn light skin yellow and dark skin red.
 */
internal fun bendAlike(p: FloatArray, curve: (Float) -> Float) {
    val high = maxOf(p[0], p[1], p[2])
    val low = minOf(p[0], p[1], p[2])
    val top = curve(high)
    val bottom = curve(low)
    for (c in 0..2) p[c] = if (high - low < 1e-5f) curve(p[c]) else bottom + (top - bottom) * (p[c] - low) / (high - low)
}

internal fun hueOf(p: FloatArray, max: Float, chroma: Float): Float {
    val h = when (max) {
        p[0] -> (p[1] - p[2]) / chroma
        p[1] -> (p[2] - p[0]) / chroma + 2f
        else -> (p[0] - p[1]) / chroma + 4f
    } * 60f
    return if (h < 0f) h + 360f else h
}

private fun applyHues(p: FloatArray, hues: Map<String, HueRule>) {
    val max = maxOf(p[0], p[1], p[2])
    val chroma = max - minOf(p[0], p[1], p[2])
    if (chroma < 1e-5f) return
    val hue = hueOf(p, max, chroma)
    val colorful = minOf(1f, 2f * chroma / max)
    var turn = 0f
    var saturation = 1f
    var lightness = 0f
    for ((name, rule) in hues) {
        val center = hueFamilies.getValue(name)
        val away = abs((hue - center + 540f) % 360f - 180f)
        val width = if (center <= 60f) 35f else 60f
        if (away >= width) continue
        val w = (0.5f + 0.5f * cos(Math.PI.toFloat() * away / width)) * colorful
        turn += rule.turn * w
        saturation *= 1f + (rule.saturation - 1f) * w
        lightness += rule.lightness * w * chroma
    }
    if (turn != 0f) {
        // rotation around the grey axis
        val a = Math.toRadians(turn.toDouble()).toFloat()
        val k = (1f - cos(a)) / 3f
        val s = sin(a) / sqrt(3f)
        val (r, g, b) = p
        val c = cos(a)
        p[0] = (c + k) * r + (k - s) * g + (k + s) * b
        p[1] = (k + s) * r + (c + k) * g + (k - s) * b
        p[2] = (k - s) * r + (k + s) * g + (c + k) * b
    }
    val l = luma(p)
    for (i in 0..2) p[i] = (l + (p[i] - l) * saturation + lightness).coerceIn(0f, 1f)
}

/** Turns phone correction, recipe and sliders into the one table used by preview and photo. */
fun bakeLook(look: Look, correction: Correction, table: CubeLut?, size: Int = LUT_SIZE): CubeLut = CubeLut.build(size, lookPaint(look, correction, table))

/** What [bakeLook] does to one color. It keeps notes while it works, so each thread needs one of its own. */
internal fun lookPaint(look: Look, correction: Correction, table: CubeLut?): (FloatArray) -> Unit {
    val curve = if (look.curve.isEmpty()) null else curveThrough(look.curve)
    val before = FloatArray(3)
    return { p ->
        p[0] = bend(p[0], correction.red + correction.brightness)
        p[1] = bend(p[1], correction.green + correction.brightness)
        p[2] = bend(p[2], correction.blue + correction.brightness)
        if (correction.saturation != 1f) saturate(p, correction.saturation)
        p[0] = bend(p[0], 0.25f * look.warmth)
        p[2] = bend(p[2], -0.25f * look.warmth)
        for (c in 0..2) p[c] = p[c].coerceIn(0f, 1f)

        p.copyInto(before)
        if (look.hues.isNotEmpty()) applyHues(p, look.hues)
        if (look.mono.isNotEmpty()) p.fill((p[0] * look.mono[0] + p[1] * look.mono[1] + p[2] * look.mono[2]).coerceIn(0f, 1f))
        if (curve != null) bendAlike(p, curve)
        val l = luma(p)
        if (look.shadowTint.isNotEmpty()) for (c in 0..2) p[c] += look.shadowTint[c] * (1f - l) * (1f - l)
        if (look.highlightTint.isNotEmpty()) for (c in 0..2) p[c] += look.highlightTint[c] * l * l
        for (c in 0..2) p[c] = p[c].coerceIn(0f, 1f)
        table?.sample(p[0], p[1], p[2], p)
        for (c in 0..2) p[c] = before[c] + (p[c] - before[c]) * look.strength

        if (look.contrast != 1f) for (c in 0..2) {
            val x = p[c]
            val s = x * x * (3f - 2f * x)
            // above 1 blends toward an S curve, below 1 toward flat grey
            p[c] = if (look.contrast > 1f) x + (s - x) * (look.contrast - 1f) else 0.5f + (x - 0.5f) * look.contrast
        }
        if (look.saturation != 1f) saturate(p, look.saturation)
        if (look.colorChrome > 0f) {
            val max = maxOf(p[0], p[1], p[2])
            val strong = if (max < 1e-4f) 0f else (((max - minOf(p[0], p[1], p[2])) / max - 0.35f) / 0.65f).coerceIn(0f, 1f) * max
            for (c in 0..2) p[c] *= 1f - 0.35f * look.colorChrome * strong
        }
        for (c in 0..2) p[c] = p[c].coerceIn(0f, 1f)
    }
}
