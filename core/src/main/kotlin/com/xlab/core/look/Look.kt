package com.xlab.core.look

import java.io.StringReader
import java.util.Properties

/** How one family of colors is bent: hue turn in degrees, saturation multiplier, lightness shift. */
data class HueRule(val turn: Float, val saturation: Float, val lightness: Float)

/** Center of each color family in degrees around the color wheel. */
val hueFamilies = linkedMapOf(
    "red" to 0f, "orange" to 30f, "yellow" to 60f, "green" to 120f, "cyan" to 180f, "blue" to 240f, "magenta" to 300f,
)

data class Look(
    val id: String,
    val name: String,
    /** Whose color it follows, such as Fuji. Empty for neutral and for your own. */
    val brand: String = "",
    val order: Float = 100f,
    /** How much of the recipe below is applied. The sliders after it always apply. */
    val strength: Float = 1f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val grain: Float = 0f,
    val grainSize: Float = 1f,
    /** How much of the grain are uneven clumps. Only the editor asks for it. */
    val grainRough: Float = 0f,
    val vignette: Float = 0f,
    /** Red glow around very bright spots, as on film (halation). */
    val glow: Float = 0f,
    /** Deepens strong colors so they keep their detail, like Fuji's Color Chrome Effect. */
    val colorChrome: Float = 0f,
    val sharpen: Float = 0f,
    val lutFile: String? = null,
    val curve: List<Pair<Float, Float>> = emptyList(),
    val shadowTint: List<Float> = emptyList(),
    val highlightTint: List<Float> = emptyList(),
    val hues: Map<String, HueRule> = emptyMap(),
    val mono: List<Float> = emptyList(),
    /** Where the editor keeps it: warm, cool or mono. Empty for films. */
    val group: String = "",
) {
    val fullName: String get() = if (brand.isEmpty()) name else "$brand $name"

    fun toText(): String = buildString {
        appendLine("name=" + name.replace("\\", "").replace("\n", " "))
        if (brand.isNotEmpty()) appendLine("brand=" + brand.replace("\\", "").replace("\n", " "))
        if (group.isNotEmpty()) appendLine("group=" + group.replace("\\", "").replace("\n", " "))
        appendLine("order=$order")
        appendLine("strength=$strength")
        appendLine("contrast=$contrast")
        appendLine("saturation=$saturation")
        appendLine("warmth=$warmth")
        appendLine("grain=$grain")
        appendLine("grainSize=$grainSize")
        appendLine("vignette=$vignette")
        appendLine("glow=$glow")
        appendLine("colorChrome=$colorChrome")
        appendLine("sharpen=$sharpen")
        lutFile?.let { appendLine("lut=$it") }
        if (curve.isNotEmpty()) appendLine("curve=" + curve.joinToString(",") { "${it.first}:${it.second}" })
        if (shadowTint.isNotEmpty()) appendLine("shadowTint=" + shadowTint.joinToString(","))
        if (highlightTint.isNotEmpty()) appendLine("highlightTint=" + highlightTint.joinToString(","))
        hues.forEach { (name, h) -> appendLine("hue.$name=${h.turn},${h.saturation},${h.lightness}") }
        if (mono.isNotEmpty()) appendLine("mono=" + mono.joinToString(","))
    }
}

fun parseLook(id: String, text: String): Look {
    val p = Properties().apply { load(StringReader(text)) }
    fun number(key: String, default: Float, range: ClosedFloatingPointRange<Float>) =
        p.getProperty(key)?.trim()?.toFloatOrNull()?.takeIf { it in range } ?: default
    fun three(key: String): List<Float> =
        p.getProperty(key)?.split(",")?.mapNotNull { it.trim().toFloatOrNull()?.takeIf(Float::isFinite) }?.takeIf { it.size == 3 }.orEmpty()
    val curve = p.getProperty("curve")?.split(",")?.mapNotNull { point ->
        val xy = point.split(":").mapNotNull { it.trim().toFloatOrNull() }
        if (xy.size == 2 && xy.all { it in 0f..1f }) xy[0] to xy[1] else null
    }?.distinctBy { it.first }?.sortedBy { it.first }?.takeIf { it.size >= 2 }.orEmpty()
    val hues = LinkedHashMap<String, HueRule>()
    for (name in hueFamilies.keys) three("hue.$name").takeIf { it.isNotEmpty() }?.let { hues[name] = HueRule(it[0], it[1], it[2]) }
    return Look(
        id = id,
        name = p.getProperty("name")?.takeIf { it.isNotBlank() } ?: id,
        brand = p.getProperty("brand")?.trim().orEmpty(),
        order = number("order", 100f, -1e6f..1e6f),
        strength = number("strength", 1f, 0f..1f),
        contrast = number("contrast", 1f, 0.5f..2f),
        saturation = number("saturation", 1f, 0f..2f),
        warmth = number("warmth", 0f, -1f..1f),
        grain = number("grain", 0f, 0f..1f),
        grainSize = number("grainSize", 1f, 0.5f..3f),
        vignette = number("vignette", 0f, 0f..1f),
        glow = number("glow", 0f, 0f..1f),
        colorChrome = number("colorChrome", 0f, 0f..1f),
        sharpen = number("sharpen", 0f, 0f..1f),
        lutFile = p.getProperty("lut")?.takeIf { it.isNotBlank() },
        curve = curve,
        shadowTint = three("shadowTint"),
        highlightTint = three("highlightTint"),
        hues = hues,
        mono = three("mono"),
        group = p.getProperty("group")?.trim().orEmpty(),
    )
}

/** The [favourites] first, in the order they were marked, and everything else as it was. */
fun arranged(looks: List<Look>, favourites: List<String>): List<Look> {
    val first = favourites.mapNotNull { id -> looks.find { it.id == id } }
    return first + (looks - first.toSet())
}
