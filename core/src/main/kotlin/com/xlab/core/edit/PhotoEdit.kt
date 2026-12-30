package com.xlab.core.edit

import com.xlab.core.look.Look
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Kind
import com.xlab.core.settings.specs

/** One of the eight colors of the mixer, each value from -1 to 1. */
data class Mix(val hue: Float = 0f, val saturation: Float = 0f, val lightness: Float = 0f)

data class Curves(val all: Points = emptyList(), val red: Points = emptyList(), val green: Points = emptyList(), val blue: Points = emptyList())

/** What the sliders, the curves and the mixer change. It starts with no change at all, and most of it goes from -1 to 1. */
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
    val texture: Float = 0f,
    val clarity: Float = 0f,
    val haze: Float = 0f,
    val vignette: Float = 0f,
    val vignetteMiddle: Float = 0.5f,
    val vignetteFeather: Float = 0.5f,
    val vignetteRound: Float = 0f,
    val vignetteLights: Float = 0f,
    val grain: Float = 0f,
    val grainSize: Float = 0.25f,
    val grainRough: Float = 0.5f,
    val sharpness: Float = 0f,
    /** In pixels of the original. */
    val sharpRadius: Float = 1f,
    val sharpDetail: Float = 0.25f,
    val sharpMasking: Float = 0f,
    val noise: Float = 0f,
    val noiseDetail: Float = 0.5f,
    val noiseContrast: Float = 0f,
    val colorNoise: Float = 0f,
    val colorNoiseDetail: Float = 0.5f,
    val colorNoiseSmooth: Float = 0.5f,
    val regions: Regions = Regions(),
    val grading: Grading = Grading(),
    /** Black and white, with how bright each color gets, in the order of [families]. */
    val grey: Boolean = false,
    val greys: List<Float> = List(8) { 0f },
) {
    val detail get() = DetailParams(noise, noiseDetail, noiseContrast, colorNoise, colorNoiseDetail, colorNoiseSmooth, sharpness, sharpRadius, sharpDetail, sharpMasking, texture, clarity, haze)
}

/** A curve by its four regions, each from -1 to 1, and where one ends and the next begins. */
data class Regions(
    val shadows: Float = 0f, val darks: Float = 0f, val lights: Float = 0f, val highlights: Float = 0f,
    val low: Float = 0.25f, val middle: Float = 0.5f, val high: Float = 0.75f,
) {
    val straight get() = shadows == 0f && darks == 0f && lights == 0f && highlights == 0f

    /** Split [at], 0 to 2, moved. It cannot pass the others. */
    fun split(at: Int, to: Float) = when (at) {
        0 -> copy(low = to.coerceIn(0.05f, middle - 0.05f))
        1 -> copy(middle = to.coerceIn(low + 0.05f, high - 0.05f))
        else -> copy(high = to.coerceIn(middle + 0.05f, 0.95f))
    }
}

/** A color wheel: [hue] in degrees, [saturation] from 0 to 1 and [light] from -1 to 1. */
data class Shade(val hue: Float = 0f, val saturation: Float = 0f, val light: Float = 0f) {
    val nothing get() = saturation == 0f && light == 0f
}

data class Grading(
    val shadows: Shade = Shade(), val middle: Shade = Shade(), val highlights: Shade = Shade(), val all: Shade = Shade(),
    /** How far the three run into each other. */
    val blending: Float = 0.5f,
    /** Below zero more counts as shadow, above it more as highlight. */
    val balance: Float = 0f,
) {
    val nothing get() = shadows.nothing && middle.nothing && highlights.nothing && all.nothing
}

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
        (look?.copy(grain = look.grain * strength, glow = look.glow * strength, vignette = look.vignette * strength, sharpen = look.sharpen * strength) ?: Look("", "Edited")).let {
            if (adjust.grain == 0f) it else it.copy(grain = it.grain + 0.6f * adjust.grain, grainSize = 0.6f + 2.4f * adjust.grainSize, grainRough = adjust.grainRough)
        }

    /** One line of plain letters, kept inside the finished photo. */
    fun toText(): String = buildList {
        add(HEAD)
        fun put(key: String, value: Any, usual: Any) { if (value != usual) add("$key=$value") }
        put("start", if (neutral) "neutral" else "", "")
        put("film", film, "")
        put("strength", strength, 1f)
        for ((name, slider) in sliders) put(name, slider.get(adjust), slider.usual)
        for ((name, points) in listOf("all" to adjust.curves.all, "red" to adjust.curves.red, "green" to adjust.curves.green, "blue" to adjust.curves.blue)) {
            put("curve.$name", points.joinToString(",") { "${it.first}:${it.second}" }, "")
        }
        adjust.mixer.forEachIndexed { i, m -> put("mixer.$i", "${m.hue},${m.saturation},${m.lightness}", "0.0,0.0,0.0") }
        fun text(s: Shade) = "${s.hue},${s.saturation},${s.light}"
        for ((name, get) in wheels) put("wheel.$name", text(get(adjust.grading)), text(Shade()))
        put("grey", adjust.grey, false)
        put("greys", adjust.greys.joinToString(","), List(8) { 0f }.joinToString(","))
        val usual = Edit()
        put("quarter", cut.quarter, usual.quarter)
        put("angle", cut.angle, usual.angle)
        put("shape", cut.shape, usual.shape)
        put("zoom", cut.zoom, usual.zoom)
        put("x", cut.x, usual.x)
        put("y", cut.y, usual.y)
        for ((name, slider) in geometrySliders) put(name, slider.get(cut), slider.usual)
        put("fill", cut.fill, usual.fill)
        val plain = Extras()
        put("glow", extras.glow, plain.glow)
        put("border", extras.border, plain.border)
        put("date", extras.date, plain.date)
        put("leak", extras.leak, plain.leak)
    }.joinToString(";")
}

private val wheels = listOf<Pair<String, (Grading) -> Shade>>("shadows" to { it.shadows }, "middle" to { it.middle }, "highlights" to { it.highlights }, "all" to { it.all })

private const val HEAD = "Xlab edit 1"

private fun choices(key: String) = (specs.first { it.key == key }.kind as Kind.Choice).options.map { it.first }

/** Reads [PhotoEdit.toText]. What makes no sense is left as it was, and text that is no edit gives null. */
fun parsePhotoEdit(text: String): PhotoEdit? {
    val parts = text.trim().split(";")
    if (parts.first() != HEAD) return null
    val values = parts.drop(1).associate { it.substringBefore("=") to it.substringAfter("=", "") }
    fun number(key: String, usual: Float, range: ClosedFloatingPointRange<Float>) = values[key]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(range) ?: usual
    fun numbers(key: String): List<Float>? = values[key]?.split(",")?.map { it.toFloatOrNull()?.takeIf { v -> v.isFinite() } ?: return null }
    fun shade(name: String) = numbers("wheel.$name")?.takeIf { it.size == 3 && it[0] in 0f..360f && it[1] in 0f..1f && it[2] in each }?.let { Shade(it[0], it[1], it[2]) } ?: Shade()
    fun choice(key: String, setting: String, usual: String) = values[key]?.takeIf { it in choices(setting) } ?: usual
    fun points(name: String): Points {
        val all = values["curve.$name"]?.split(",").orEmpty().map { p -> p.split(":").mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in 0f..1f } } }
        val good = all.size >= 2 && all.all { it.size == 2 } && all.zipWithNext().all { (a, b) -> b[0] > a[0] }
        return if (good) all.map { it[0] to it[1] } else emptyList()
    }
    val usual = Edit()
    val plain = Extras()
    val read = sliders.entries.fold(Adjust()) { a, (name, s) -> s.set(a, number(name, s.usual, s.range)) }
    return PhotoEdit(
        values["film"].orEmpty(), number("strength", 1f, 0f..2f),
        read.copy(
            curves = Curves(points("all"), points("red"), points("green"), points("blue")),
            mixer = List(8) { i ->
                val m = values["mixer.$i"]?.split(",")?.mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in each } }.orEmpty()
                if (m.size == 3) Mix(m[0], m[1], m[2]) else Mix()
            },
            regions = read.regions.takeIf { it.low < it.middle && it.middle < it.high } ?: read.regions.copy(low = 0.25f, middle = 0.5f, high = 0.75f),
            grading = read.grading.copy(shadows = shade("shadows"), middle = shade("middle"), highlights = shade("highlights"), all = shade("all")),
            grey = values["grey"] == "true",
            greys = numbers("greys")?.takeIf { g -> g.size == 8 && g.all { it in each } } ?: List(8) { 0f },
        ),
        geometrySliders.entries.fold(Edit(
            number("quarter", 0f, 0f..3f).toInt(), number("angle", usual.angle, -15f..15f), values["shape"]?.takeIf { s -> shapes.any { it.first == s } } ?: usual.shape,
            number("zoom", usual.zoom, 1f..Edit.MOST_ZOOM), number("x", usual.x, 0f..1f), number("y", usual.y, 0f..1f), fill = values["fill"] != "false",
        )) { c, (name, s) -> s.set(c, number(name, s.usual, s.range)) },
        Extras(number("glow", plain.glow, 0f..2f), choice("border", Keys.BORDER, plain.border), values["date"] == "true", choice("leak", Keys.LEAK, plain.leak)),
        values["start"] == "neutral",
    )
}
