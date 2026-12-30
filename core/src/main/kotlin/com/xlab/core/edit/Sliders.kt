package com.xlab.core.edit

/** A slider that changes one value. */
class Slider(
    val label: String, val range: ClosedFloatingPointRange<Float>, val get: (Adjust) -> Float, val usual: Float = 0f,
    /** Whether it has anything to do. A slider without that is not shown. */
    val needed: (Adjust) -> Boolean = { true },
    val set: (Adjust, Float) -> Adjust,
)

internal val each = -1f..1f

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

internal val sliders = lightSliders + colorSliders + effectSliders + vignetteSliders + grainSliders + sharpSliders + noiseSliders
