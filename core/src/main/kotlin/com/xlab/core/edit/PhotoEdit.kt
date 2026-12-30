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
    /** Turns every hue, -1 and 1 by half the wheel. Only masks offer it. */
    val hue: Float = 0f,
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
    val patches: List<Patch> = emptyList(),
    val masks: List<Mask> = emptyList(),
    val blur: Blur = Blur(),
) {
    /** The colors of a preset. What belongs to a place in the photo stays: cut, masks, retouching, blur and extras. */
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
        addAll(adjust.toParts(""))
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
        addAll(placesToParts(this@PhotoEdit))
    }.joinToString(";")
}

/** Colors, light and detail as parts of a line. [head] tells those of a mask from those of the photo. */
internal fun Adjust.toParts(head: String): List<String> = buildList {
    fun put(key: String, value: Any, usual: Any) { if (value != usual) add("$head$key=$value") }
    for ((name, slider) in sliders) put(name, slider.get(this@toParts), slider.usual)
    for ((name, points) in listOf("all" to curves.all, "red" to curves.red, "green" to curves.green, "blue" to curves.blue)) {
        put("curve.$name", points.joinToString(",") { "${it.first}:${it.second}" }, "")
    }
    mixer.forEachIndexed { i, m -> put("mixer.$i", "${m.hue},${m.saturation},${m.lightness}", "0.0,0.0,0.0") }
    fun text(s: Shade) = "${s.hue},${s.saturation},${s.light}"
    for ((name, get) in wheels) put("wheel.$name", text(get(grading)), text(Shade()))
    put("grey", grey, false)
    put("greys", greys.joinToString(","), List(8) { 0f }.joinToString(","))
}

private val wheels = listOf<Pair<String, (Grading) -> Shade>>("shadows" to { it.shadows }, "middle" to { it.middle }, "highlights" to { it.highlights }, "all" to { it.all })

/** The values of a line, and what they mean. What makes no sense is as if it was not there. */
internal class Parts(val values: Map<String, String>) {
    fun number(key: String, usual: Float, range: ClosedFloatingPointRange<Float>) = values[key]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(range) ?: usual
    fun numbers(key: String): List<Float>? = values[key]?.split(",")?.map { it.toFloatOrNull()?.takeIf { v -> v.isFinite() } ?: return null }

    private fun points(key: String): Points {
        val all = values[key]?.split(",").orEmpty().map { p -> p.split(":").mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in 0f..1f } } }
        val good = all.size >= 2 && all.all { it.size == 2 } && all.zipWithNext().all { (a, b) -> b[0] > a[0] }
        return if (good) all.map { it[0] to it[1] } else emptyList()
    }

    fun adjust(head: String): Adjust {
        fun shade(name: String) = numbers("${head}wheel.$name")?.takeIf { it.size == 3 && it[0] in 0f..360f && it[1] in 0f..1f && it[2] in each }?.let { Shade(it[0], it[1], it[2]) } ?: Shade()
        val a = sliders.entries.fold(Adjust()) { a, (name, s) -> s.set(a, number(head + name, s.usual, s.range)) }
        return a.copy(
            curves = Curves(points("${head}curve.all"), points("${head}curve.red"), points("${head}curve.green"), points("${head}curve.blue")),
            mixer = List(8) { i ->
                val m = numbers("${head}mixer.$i")?.filter { it in each }.orEmpty()
                if (m.size == 3) Mix(m[0], m[1], m[2]) else Mix()
            },
            regions = a.regions.takeIf { it.low < it.middle && it.middle < it.high } ?: a.regions.copy(low = 0.25f, middle = 0.5f, high = 0.75f),
            grading = a.grading.copy(shadows = shade("shadows"), middle = shade("middle"), highlights = shade("highlights"), all = shade("all")),
            grey = values["${head}grey"] == "true",
            greys = numbers("${head}greys")?.takeIf { g -> g.size == 8 && g.all { it in each } } ?: List(8) { 0f },
        )
    }
}

/** A slider that changes one value of [T]. */
class Dial<T>(
    val label: String, val range: ClosedFloatingPointRange<Float>, val get: (T) -> Float, val usual: Float = 0f,
    /** Whether it has anything to do. A slider without that is not shown. */
    val needed: (T) -> Boolean = { true },
    val set: (T, Float) -> T,
)

typealias Slider = Dial<Adjust>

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

private val part = 0f..1f

val effectSliders = linkedMapOf(
    "texture" to Slider("Texture", each, { it.texture }) { a, v -> a.copy(texture = v) },
    "clarity" to Slider("Clarity", each, { it.clarity }) { a, v -> a.copy(clarity = v) },
    "haze" to Slider("Dehaze", each, { it.haze }) { a, v -> a.copy(haze = v) },
)

private val dark = { a: Adjust -> a.vignette != 0f }
val vignetteSliders = linkedMapOf(
    "vignette" to Slider("Vignette", each, { it.vignette }) { a, v -> a.copy(vignette = v) },
    "vignetteMiddle" to Slider("Midpoint", part, { it.vignetteMiddle }, 0.5f, dark) { a, v -> a.copy(vignetteMiddle = v) },
    "vignetteFeather" to Slider("Feather", part, { it.vignetteFeather }, 0.5f, dark) { a, v -> a.copy(vignetteFeather = v) },
    "vignetteRound" to Slider("Roundness", each, { it.vignetteRound }, 0f, dark) { a, v -> a.copy(vignetteRound = v) },
    "vignetteLights" to Slider("Highlights", part, { it.vignetteLights }, 0f, { it.vignette < 0f }) { a, v -> a.copy(vignetteLights = v) },
)

private val grainy = { a: Adjust -> a.grain > 0f }
val grainSliders = linkedMapOf(
    "grain" to Slider("Grain", part, { it.grain }) { a, v -> a.copy(grain = v) },
    "grainSize" to Slider("Size", part, { it.grainSize }, 0.25f, grainy) { a, v -> a.copy(grainSize = v) },
    "grainRough" to Slider("Roughness", part, { it.grainRough }, 0.5f, grainy) { a, v -> a.copy(grainRough = v) },
)

private val sharp = { a: Adjust -> a.sharpness > 0f }
val sharpSliders = linkedMapOf(
    "sharpness" to Slider("Sharpening", part, { it.sharpness }) { a, v -> a.copy(sharpness = v) },
    "sharpRadius" to Slider("Radius", 0.5f..3f, { it.sharpRadius }, 1f, sharp) { a, v -> a.copy(sharpRadius = v) },
    "sharpDetail" to Slider("Detail", part, { it.sharpDetail }, 0.25f, sharp) { a, v -> a.copy(sharpDetail = v) },
    "sharpMasking" to Slider("Masking", part, { it.sharpMasking }, 0f, sharp) { a, v -> a.copy(sharpMasking = v) },
)

private val calm = { a: Adjust -> a.noise > 0f }
private val calmColor = { a: Adjust -> a.colorNoise > 0f }
val noiseSliders = linkedMapOf(
    "noise" to Slider("Noise", part, { it.noise }) { a, v -> a.copy(noise = v) },
    "noiseDetail" to Slider("Detail", part, { it.noiseDetail }, 0.5f, calm) { a, v -> a.copy(noiseDetail = v) },
    "noiseContrast" to Slider("Contrast", part, { it.noiseContrast }, 0f, calm) { a, v -> a.copy(noiseContrast = v) },
    "colorNoise" to Slider("Color noise", part, { it.colorNoise }) { a, v -> a.copy(colorNoise = v) },
    "colorNoiseDetail" to Slider("Color detail", part, { it.colorNoiseDetail }, 0.5f, calmColor) { a, v -> a.copy(colorNoiseDetail = v) },
    "colorNoiseSmooth" to Slider("Smoothness", part, { it.colorNoiseSmooth }, 0.5f, calmColor) { a, v -> a.copy(colorNoiseSmooth = v) },
)

val regionSliders = linkedMapOf(
    "region.highlights" to Slider("Highlights", each, { it.regions.highlights }) { a, v -> a.copy(regions = a.regions.copy(highlights = v)) },
    "region.lights" to Slider("Lights", each, { it.regions.lights }) { a, v -> a.copy(regions = a.regions.copy(lights = v)) },
    "region.darks" to Slider("Darks", each, { it.regions.darks }) { a, v -> a.copy(regions = a.regions.copy(darks = v)) },
    "region.shadows" to Slider("Shadows", each, { it.regions.shadows }) { a, v -> a.copy(regions = a.regions.copy(shadows = v)) },
)

private val splits = linkedMapOf(
    "region.low" to Slider("Low split", 0.05f..0.95f, { it.regions.low }, 0.25f) { a, v -> a.copy(regions = a.regions.copy(low = v)) },
    "region.middle" to Slider("Middle split", 0.05f..0.95f, { it.regions.middle }, 0.5f) { a, v -> a.copy(regions = a.regions.copy(middle = v)) },
    "region.high" to Slider("High split", 0.05f..0.95f, { it.regions.high }, 0.75f) { a, v -> a.copy(regions = a.regions.copy(high = v)) },
)

private val graded = { a: Adjust -> !a.grading.nothing }
val gradingSliders = linkedMapOf(
    "blending" to Slider("Blending", part, { it.grading.blending }, 0.5f, graded) { a, v -> a.copy(grading = a.grading.copy(blending = v)) },
    "balance" to Slider("Balance", each, { it.grading.balance }, 0f, graded) { a, v -> a.copy(grading = a.grading.copy(balance = v)) },
)

val hueSlider = linkedMapOf("hue" to Slider("Hue", each, { it.hue }) { a, v -> a.copy(hue = v) })

private val sliders = lightSliders + colorSliders + effectSliders + vignetteSliders + grainSliders + sharpSliders + noiseSliders + regionSliders + splits + gradingSliders + hueSlider

/** The shapes a photo can be cut to. */
val shapes = listOf("full" to "Original", "1:1" to "1:1", "4:3" to "4:3", "3:2" to "3:2", "16:9" to "16:9", "5:4" to "5:4", "7:5" to "7:5")

val geometrySliders = linkedMapOf(
    "vertical" to Dial<Edit>("Vertical", each, { it.vertical }) { c, v -> c.copy(vertical = v) },
    "horizontal" to Dial("Horizontal", each, { it.horizontal }) { c, v -> c.copy(horizontal = v) },
    "distortion" to Dial("Distortion", each, { it.distortion }) { c, v -> c.copy(distortion = v) },
    "aspect" to Dial("Aspect", each, { it.aspect }) { c, v -> c.copy(aspect = v) },
    "scale" to Dial("Scale", 0.5f..1.5f, { it.scale }, 1f) { c, v -> c.copy(scale = v) },
    "shiftX" to Dial("Move X", each, { it.shiftX }) { c, v -> c.copy(shiftX = v) },
    "shiftY" to Dial("Move Y", each, { it.shiftY }) { c, v -> c.copy(shiftY = v) },
)

private const val HEAD = "Xlab edit 1"

private fun choices(key: String) = (specs.first { it.key == key }.kind as Kind.Choice).options.map { it.first }

/** Reads [PhotoEdit.toText]. What makes no sense is left as it was, and text that is no edit gives null. */
fun parsePhotoEdit(text: String): PhotoEdit? {
    val parts = text.trim().split(";")
    if (parts.first() != HEAD) return null
    val read = Parts(parts.drop(1).associate { it.substringBefore("=") to it.substringAfter("=", "") })
    val values = read.values
    fun choice(key: String, setting: String, usual: String) = values[key]?.takeIf { it in choices(setting) } ?: usual
    val usual = Edit()
    val plain = Extras()
    val cut = Edit(
        read.number("quarter", 0f, 0f..3f).toInt(), read.number("angle", usual.angle, -15f..15f), values["shape"]?.takeIf { s -> shapes.any { it.first == s } } ?: usual.shape,
        read.number("zoom", usual.zoom, 1f..Edit.MOST_ZOOM), read.number("x", usual.x, 0f..1f), read.number("y", usual.y, 0f..1f), fill = values["fill"] != "false",
    )
    return PhotoEdit(
        values["film"].orEmpty(), read.number("strength", 1f, 0f..2f), read.adjust(""),
        geometrySliders.entries.fold(cut) { c, (name, s) -> s.set(c, read.number(name, s.usual, s.range)) },
        Extras(read.number("glow", plain.glow, 0f..2f), choice("border", Keys.BORDER, plain.border), values["date"] == "true", choice("leak", Keys.LEAK, plain.leak)),
        values["start"] == "neutral", read.patches(), read.masks(), read.blur(),
    )
}

/** What was done, so it can be undone. Values that follow each other under one [key] are one step, until [settled]. */
data class History<T>(
    val now: T, private val before: List<Pair<T, String>> = emptyList(), private val after: List<Pair<T, String>> = emptyList(), private val key: String? = null,
) {
    val canUndo get() = before.isNotEmpty()
    val canRedo get() = after.isNotEmpty()
    /** What the next step back or forward is called. */
    val undoes get() = before.lastOrNull()?.second
    val redoes get() = after.firstOrNull()?.second

    fun put(value: T, key: String, name: String = key): History<T> = when {
        value == now -> this
        key == this.key && canUndo -> copy(now = value, after = emptyList())
        // enough for a long evening, and strokes do not fill the memory
        else -> History(value, (before + (now to name)).takeLast(200), emptyList(), key)
    }

    /** The finger was lifted. */
    fun settled() = copy(key = null)

    fun undo() = if (canUndo) History(before.last().first, before.dropLast(1), listOf(now to before.last().second) + after) else this
    fun redo() = if (canRedo) History(after.first().first, before + (now to after.first().second), after.drop(1)) else this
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
