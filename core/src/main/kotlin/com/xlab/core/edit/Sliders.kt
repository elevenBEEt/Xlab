package com.xlab.core.edit

/** A slider of the light or color tools. */
class Slider(val label: String, val range: ClosedFloatingPointRange<Float>, val get: (Adjust) -> Float, val set: (Adjust, Float) -> Adjust)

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

internal val sliders = lightSliders + colorSliders
