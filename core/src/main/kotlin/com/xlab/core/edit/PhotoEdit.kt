package com.xlab.core.edit

import com.xlab.core.look.Look
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Kind
import com.xlab.core.settings.specs

/** One of the eight colors of the mixer, each value from -1 to 1. */
data class Mix(val hue: Float = 0f, val saturation: Float = 0f, val lightness: Float = 0f)

/** Points of a curve from left to right. None is a straight line. */
typealias Points = List<Pair<Float, Float>>

data class Curves(val all: Points = emptyList(), val red: Points = emptyList(), val green: Points = emptyList(), val blue: Points = emptyList())

/** What the sliders, the curves and the mixer change. Zero is no change, and all go from -1 to 1 but [exposure]. */
data class Adjust(
    /** In stops, from -5 to 5. */
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val whites: Float = 0f,
    val blacks: Float = 0f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val vibrance: Float = 0f,
    val saturation: Float = 0f,
    val curves: Curves = Curves(),
    /** In the order of [families]. */
    val mixer: List<Mix> = List(8) { Mix() },
)

/** Everything a person changed about a photo. The original stays as it is, so all of it can be changed again. */
data class PhotoEdit(
    /** The id of a film, or empty for none. */
    val film: String = "",
    val strength: Float = 1f,
    val adjust: Adjust = Adjust(),
    val cut: Edit = Edit(),
    val extras: Extras = Extras(),
    /** Xlab developed this photo, so Neutral lies under everything. Not so for the camera chip's own picture. */
    val neutral: Boolean = false,
) {
    /** The colors of a preset. Cut and extras belong to the photo and stay. */
    fun withColorsOf(preset: PhotoEdit) = copy(film = preset.film, strength = preset.strength, adjust = preset.adjust)

    fun sameColorsAs(other: PhotoEdit) = withColorsOf(other) == this

    /** What is drawn besides color: grain, glow and dark corners, as strong as the [look] is used. */
    fun finish(look: Look?): Look =
        look?.copy(grain = look.grain * strength, glow = look.glow * strength, vignette = look.vignette * strength, sharpen = look.sharpen * strength) ?: Look("", "Edited")

    /** One line of plain letters, kept inside the finished photo. */
    fun toText(): String = buildList {
        add(HEAD)
        fun put(key: String, value: Any, usual: Any) { if (value != usual) add("$key=$value") }
        put("start", if (neutral) "neutral" else "", "")
        put("film", film, "")
        put("strength", strength, 1f)
        for ((name, slider) in sliders) put(name, slider.get(adjust), 0f)
        for ((name, points) in listOf("all" to adjust.curves.all, "red" to adjust.curves.red, "green" to adjust.curves.green, "blue" to adjust.curves.blue)) {
            put("curve.$name", points.joinToString(",") { "${it.first}:${it.second}" }, "")
        }
        adjust.mixer.forEachIndexed { i, m -> put("mixer.$i", "${m.hue},${m.saturation},${m.lightness}", "0.0,0.0,0.0") }
        val usual = Edit()
        put("quarter", cut.quarter, usual.quarter)
        put("angle", cut.angle, usual.angle)
        put("shape", cut.shape, usual.shape)
        put("zoom", cut.zoom, usual.zoom)
        put("x", cut.x, usual.x)
        put("y", cut.y, usual.y)
        val plain = Extras()
        put("glow", extras.glow, plain.glow)
        put("border", extras.border, plain.border)
        put("date", extras.date, plain.date)
        put("leak", extras.leak, plain.leak)
    }.joinToString(";")
}

/** A slider of the light or color tools. */
class Slider(val label: String, val range: ClosedFloatingPointRange<Float>, val get: (Adjust) -> Float, val set: (Adjust, Float) -> Adjust)

private val each = -1f..1f

val lightSliders = linkedMapOf(
    "exposure" to Slider("Exposure", -5f..5f, { it.exposure }) { a, v -> a.copy(exposure = v) },
    "contrast" to Slider("Contrast", each, { it.contrast }) { a, v -> a.copy(contrast = v) },
    "highlights" to Slider("Highlights", each, { it.highlights }) { a, v -> a.copy(highlights = v) },
    "shadows" to Slider("Shadows", each, { it.shadows }) { a, v -> a.copy(shadows = v) },
    "whites" to Slider("Whites", each, { it.whites }) { a, v -> a.copy(whites = v) },
    "blacks" to Slider("Blacks", each, { it.blacks }) { a, v -> a.copy(blacks = v) },
)

val colorSliders = linkedMapOf(
    "temperature" to Slider("Warmth", each, { it.temperature }) { a, v -> a.copy(temperature = v) },
    "tint" to Slider("Tint", each, { it.tint }) { a, v -> a.copy(tint = v) },
    "vibrance" to Slider("Vibrance", each, { it.vibrance }) { a, v -> a.copy(vibrance = v) },
    "saturation" to Slider("Saturation", each, { it.saturation }) { a, v -> a.copy(saturation = v) },
)

private val sliders = lightSliders + colorSliders

private const val HEAD = "Xlab edit 1"

private fun choices(key: String) = (specs.first { it.key == key }.kind as Kind.Choice).options.map { it.first }

/** Reads [PhotoEdit.toText]. What makes no sense is left as it was, and text that is no edit gives null. */
fun parsePhotoEdit(text: String): PhotoEdit? {
    val parts = text.trim().split(";")
    if (parts.first() != HEAD) return null
    val values = parts.drop(1).associate { it.substringBefore("=") to it.substringAfter("=", "") }
    fun number(key: String, usual: Float, range: ClosedFloatingPointRange<Float>) = values[key]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(range) ?: usual
    fun choice(key: String, setting: String, usual: String) = values[key]?.takeIf { it in choices(setting) } ?: usual
    fun points(name: String): Points {
        val all = values["curve.$name"]?.split(",").orEmpty().map { p -> p.split(":").mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in 0f..1f } } }
        val good = all.size >= 2 && all.all { it.size == 2 } && all.zipWithNext().all { (a, b) -> b[0] > a[0] }
        return if (good) all.map { it[0] to it[1] } else emptyList()
    }
    val usual = Edit()
    val plain = Extras()
    return PhotoEdit(
        values["film"].orEmpty(), number("strength", 1f, 0f..1f),
        sliders.entries.fold(Adjust()) { a, (name, s) -> s.set(a, number(name, 0f, s.range)) }.copy(
            curves = Curves(points("all"), points("red"), points("green"), points("blue")),
            mixer = List(8) { i ->
                val m = values["mixer.$i"]?.split(",")?.mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in each } }.orEmpty()
                if (m.size == 3) Mix(m[0], m[1], m[2]) else Mix()
            },
        ),
        Edit(
            number("quarter", 0f, 0f..3f).toInt(), number("angle", usual.angle, -15f..15f), choice("shape", Keys.ASPECT, usual.shape),
            number("zoom", usual.zoom, 1f..Edit.MOST_ZOOM), number("x", usual.x, 0f..1f), number("y", usual.y, 0f..1f),
        ),
        Extras(number("glow", plain.glow, 0f..2f), choice("border", Keys.BORDER, plain.border), values["date"] == "true", choice("leak", Keys.LEAK, plain.leak)),
        values["start"] == "neutral",
    )
}

/** What was done, so it can be undone. Values that follow each other under one [key] are one step, until [settled]. */
data class History<T>(val now: T, private val before: List<T> = emptyList(), private val after: List<T> = emptyList(), private val key: String? = null) {
    val canUndo get() = before.isNotEmpty()
    val canRedo get() = after.isNotEmpty()

    fun put(value: T, key: String): History<T> = when {
        value == now -> this
        key == this.key && canUndo -> copy(now = value, after = emptyList())
        else -> History(value, before + now, emptyList(), key)
    }

    /** The finger was lifted. */
    fun settled() = copy(key = null)

    fun undo() = if (canUndo) History(before.last(), before.dropLast(1), listOf(now) + after) else this
    fun redo() = if (canRedo) History(after.first(), before + now, after.drop(1)) else this
}

/** The nearest two points of a curve can be. */
const val CURVE_GAP = 0.02f

private val straight: Points = listOf(0f to 0f, 1f to 1f)

/** The points as a person sees them: a straight line has its two ends. */
fun Points.shown(): Points = ifEmpty { straight }

/** A straight line needs no points, so nothing counts as changed. */
private fun Points.plain(): Points = if (this == straight) emptyList() else this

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
