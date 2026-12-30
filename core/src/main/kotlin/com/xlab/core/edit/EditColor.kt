package com.xlab.core.edit

import com.xlab.core.look.Correction
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.bendAlike
import com.xlab.core.look.curveThrough
import com.xlab.core.look.hueOf
import com.xlab.core.look.lookPaint
import com.xlab.core.look.luma
import com.xlab.core.parallelChunks
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow

/** A color of the mixer and where it is on the color wheel, in degrees. */
class Family(val name: String, val center: Float)

val families = listOf(
    Family("Red", 0f), Family("Orange", 30f), Family("Yellow", 60f), Family("Green", 120f),
    Family("Aqua", 180f), Family("Blue", 220f), Family("Purple", 270f), Family("Magenta", 320f),
)

/**
 * The colors a photo starts from. [developed] is the look it was saved with when Xlab developed it, and null for the camera chip's own
 * picture. [film] is the one chosen in the editor.
 */
class Films(val developed: Look?, val film: Look?, val correction: Correction = Correction(), val table: (Look) -> CubeLut? = { null })

/** Fine enough for strong changes. See the test of the table. */
const val EDIT_TABLE = 65

/** Where a brighter picture starts to be held back, so steps in the sky do not all end in white. */
private const val KNEE = 0.6f

private const val STEPS = 2048

private fun linear(v: Float) = if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f)
private fun display(v: Float) = if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f

/** A curve worked out once, so each color only looks it up. */
private class Line(curve: (Float) -> Float) : (Float) -> Float {
    private val y = FloatArray(STEPS + 2) { curve(minOf(it, STEPS) / STEPS.toFloat()).coerceIn(0f, 1f) }

    override fun invoke(v: Float): Float {
        val at = v.coerceIn(0f, 1f) * STEPS
        val i = at.toInt()
        return y[i] + (y[i + 1] - y[i]) * (at - i)
    }
}

/** Exposure in [stops]. Brighter ends exactly at white, so steps in the sky do not all end there. */
internal fun exposed(stops: Float): (Float) -> Float {
    if (stops == 0f) return { it }
    val gain = 2f.pow(stops)
    val top = (display(gain) - KNEE) / (1f - KNEE)
    return { v ->
        var x = display(linear(v) * gain)
        if (gain > 1f && x > KNEE) {
            val t = (x - KNEE) / (1f - KNEE)
            // starts as steep as it was and ends exactly at white
            x = KNEE + (1f - KNEE) * t * (1f + t / (top * top)) / (1f + t)
        }
        x.coerceIn(0f, 1f)
    }
}

/** Highlights and Shadows look at what is around a pixel, which no table can. [locallyLit] does them before. */
private fun lightLine(a: Adjust): Line? {
    if (a.exposure == 0f && a.whites == 0f && a.blacks == 0f) return null
    val bright = exposed(a.exposure)
    return Line { v ->
        val x = bright(v)
        val rest = 1f - x
        x + a.blacks * 1.2f * x * rest.pow(6) + a.whites * 1.2f * rest * x.pow(6)
    }
}

/** Rises more steeply in the middle, or less, while black and white stay. */
private fun contrastLine(by: Float) = if (by == 0f) null else Line { v -> v + by * (v * v * (3f - 2f * v) - v) }

/**
 * More or less light on a color. Bending its brightest and darkest part alone turns lifted shadows to dust, and giving all three the same
 * share more makes them glow. Half way between looks right. The hue stays in both.
 */
private fun relight(p: FloatArray, line: Line) {
    val high = maxOf(p[0], p[1], p[2])
    if (high < 1e-5f) return bendAlike(p, line)
    val share = line(high) / high
    val r = p[0] * share
    val g = p[1] * share
    val b = p[2] * share
    bendAlike(p, line)
    p[0] = (p[0] + r) / 2f
    p[1] = (p[1] + g) / 2f
    p[2] = (p[2] + b) / 2f
}

private val none = Adjust().mixer

/** Gives each color its share of a light while black and white stay. */
private fun tinted(gain: Float) = Line { v -> linear(v).let { display(it * gain / (1f + it * (gain - 1f))) } }

/** Brings a color back into what can be shown by taking color out, so neither its hue nor its light changes. */
private fun fit(p: FloatArray) {
    val high = maxOf(p[0], p[1], p[2])
    val low = minOf(p[0], p[1], p[2])
    if (high <= 1f && low >= 0f) return
    val l = luma(p).coerceIn(0f, 1f)
    val k = minOf(if (high > 1f) (1f - l) / (high - l) else 1f, if (low < 0f) l / (l - low) else 1f)
    for (c in 0..2) p[c] = (l + (p[c] - l) * k).coerceIn(0f, 1f)
}

private fun saturate(p: FloatArray, by: Float) {
    val l = luma(p)
    for (c in 0..2) p[c] = l + (p[c] - l) * by
    fit(p)
}

/** Does what an edit does to colors. It keeps notes while it works, so each thread needs one of its own. */
class EditColor(edit: PhotoEdit, films: Films) {
    private val a = edit.adjust
    private val warm = if (a.temperature == 0f && a.tint == 0f) null else {
        val r = 2f.pow(0.55f * a.temperature + 0.2f * a.tint)
        val g = 2f.pow(-0.35f * a.tint)
        val b = 2f.pow(-0.75f * a.temperature + 0.2f * a.tint)
        // a warmer light is no brighter light
        val all = 0.2126f * r + 0.7152f * g + 0.0722f * b
        Array(3) { tinted(floatArrayOf(r, g, b)[it] / all) }
    }
    private val light = lightLine(a)
    private val contrast = contrastLine(a.contrast)
    private val developed = films.developed?.let { lookPaint(it, films.correction, films.table(it)) }
    private val film = films.film?.let { lookPaint(it, films.correction, films.table(it)) }
    private val strength = edit.strength
    private val mixes = a.mixer != none

    /** In black and white the mixer decides how bright each color gets, so it comes before the film. */
    private val mixFirst = films.film?.mono?.isNotEmpty() == true
    private fun line(points: Points) = if (points.isEmpty()) null else Line(curveThrough(points))
    private val all = line(a.curves.all)
    private val single = listOf(line(a.curves.red), line(a.curves.green), line(a.curves.blue))
    private val plain = FloatArray(3)

    fun paint(p: FloatArray) {
        toMixer(p)
        if (!mixFirst) mix(p)
        if (all != null) bendAlike(p, all)
        for (c in 0..2) single[c]?.let { p[c] = it(p[c]) }
    }

    /** All that comes before the mixer, and the film. */
    private fun toMixer(p: FloatArray) {
        lit(p)
        if (a.vibrance != 0f) vibrate(p)
        if (a.saturation != 0f) saturate(p, 1f + a.saturation)
        if (mixFirst) mix(p)
        if (film == null || strength < 1f) {
            p.copyInto(plain)
            developed?.invoke(plain)
        }
        if (film != null) film.invoke(p) else plain.copyInto(p)
        if (film != null && strength < 1f) for (c in 0..2) p[c] = plain[c] + (p[c] - plain[c]) * strength
    }

    private fun lit(p: FloatArray) {
        if (warm != null) for (c in 0..2) p[c] = warm[c](p[c])
        if (light != null) relight(p, light)
        if (contrast != null) bendAlike(p, contrast)
    }

    private fun vibrate(p: FloatArray) {
        val high = maxOf(p[0], p[1], p[2])
        val chroma = high - minOf(p[0], p[1], p[2])
        if (chroma < 1e-5f) return
        val pale = 1f - chroma / high
        if (a.vibrance < 0f) return saturate(p, 1f + 0.7f * a.vibrance * (0.4f + 0.6f * pale))
        // skin is pale too, but nobody wants more color in it
        val skin = (1f - abs(hueOf(p, high, chroma) - 28f) / 30f).coerceIn(0f, 1f)
        saturate(p, 1f + 0.9f * a.vibrance * pale * (1f - 0.65f * skin))
    }

    private fun mix(p: FloatArray) {
        if (!mixes) return
        val high = maxOf(p[0], p[1], p[2])
        val low = minOf(p[0], p[1], p[2])
        val chroma = high - low
        val much = colorful(high, chroma)
        if (much <= 0f) return
        val hue = hueOf(p, high, chroma)
        var turn = 0f
        var saturation = 0f
        var lightness = 0f
        for (k in families.indices) {
            val w = share(k, hue)
            if (w == 0f) continue
            turn += 30f * a.mixer[k].hue * w
            saturation += a.mixer[k].saturation * w
            lightness += a.mixer[k].lightness * w * much
        }
        val before = luma(p)
        if (turn != 0f) {
            turned(p, hue + turn * much, low, chroma)
            val gone = before - luma(p)
            for (c in 0..2) p[c] += gone
            fit(p)
        }
        // grey has no color to lose, so taking color out need not spare it
        if (saturation != 0f) saturate(p, 1f + saturation * if (saturation > 0f) much else 1f)
        if (lightness != 0f && before > 0f) {
            val by = if (lightness > 0f) (1f + 0.8f * lightness) / (1f + 0.8f * lightness * before) else 1f + 0.6f * lightness
            for (c in 0..2) p[c] *= by
            fit(p)
        }
    }

    /** Which color of the mixer changes a [packed] pixel of the original most. Null for grey. */
    fun familyOf(packed: Int): Int? {
        val p = floatArrayOf((packed ushr 20) / 1023f, (packed shr 10 and 1023) / 1023f, (packed and 1023) / 1023f)
        // the film of black and white leaves no color to look at
        if (mixFirst) lit(p) else toMixer(p)
        val high = maxOf(p[0], p[1], p[2])
        val chroma = high - minOf(p[0], p[1], p[2])
        if (colorful(high, chroma) < 0.15f) return null
        val hue = hueOf(p, high, chroma)
        return families.indices.maxBy { share(it, hue) }
    }
}

/** How sure the hue of a color is, from 0 for grey: in noise and near black it means nothing. */
private fun colorful(high: Float, chroma: Float) = if (chroma < 1e-5f) 0f else minOf(1f, 3f * chroma / high, chroma / 0.04f)

/** How much color [k] of the mixer has a say in this [hue]. All eight together always make one. */
private fun share(k: Int, hue: Float): Float {
    val center = families[k].center
    val away = (hue - center + 540f) % 360f - 180f
    val next = families[(k + if (away >= 0f) 1 else 7) % 8].center
    val width = abs((next - center + 540f) % 360f - 180f)
    return if (abs(away) >= width) 0f else 0.5f + 0.5f * cos(Math.PI.toFloat() * away / width)
}

/** The color with this [hue] in degrees, as strong as before. */
private fun turned(p: FloatArray, hue: Float, low: Float, chroma: Float) {
    val h = (hue + 360f) % 360f / 60f
    for (c in 0..2) {
        val k = (h - 2f * c + 9f) % 6f - 3f
        p[c] = low + chroma * (2f - abs(k)).coerceIn(0f, 1f)
    }
}

/** The one table the preview and the saved photo are both made with. */
fun bakeEdit(edit: PhotoEdit, films: Films, size: Int = EDIT_TABLE): CubeLut {
    val data = FloatArray(size * size * size * 3)
    parallelChunks(size, maxOf(1, size / 8)) { from, until ->
        val color = EditColor(edit, films)
        val p = FloatArray(3)
        var at = from * size * size * 3
        for (b in from until until) for (g in 0 until size) for (r in 0 until size) {
            p[0] = r / (size - 1f)
            p[1] = g / (size - 1f)
            p[2] = b / (size - 1f)
            color.paint(p)
            for (c in 0..2) data[at++] = p[c]
        }
    }
    return CubeLut(size, data)
}

/** How many of these pixels are how bright, in 64 steps from black to white. The most is 1, but all that is lost at the two ends does not count for that. */
fun histogram(argb: IntArray): List<Float> {
    val counts = IntArray(64)
    for (v in argb) counts[((v shr 16 and 255) * 54 + (v shr 8 and 255) * 183 + (v and 255) * 19) shr 10]++
    val most = maxOf(1, (1..62).maxOf { counts[it] })
    return counts.map { minOf(1f, it / most.toFloat()) }
}
