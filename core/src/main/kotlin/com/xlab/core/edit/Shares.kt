package com.xlab.core.edit

import com.xlab.core.render.Edit

/** The parts of an edit that can be kept or carried to another photo on their own. */
enum class Share(val label: String) {
    FILM("Film"), LIGHT("Light"), COLOR("Color"), CURVE("Curve"), MIXER("Mixer"), GRADING("Grading"), EFFECTS("Effects"), DETAIL("Detail"),
    CUT("Crop"), MASKS("Masks"), RETOUCH("Retouching"), BLUR("Lens blur"), EXTRAS("Extras");

    companion object {
        /** What a preset can hold. The others belong to a place in one photo. */
        val colors = setOf(FILM, LIGHT, COLOR, CURVE, MIXER, GRADING, EFFECTS, DETAIL)
    }
}

private fun Adjust.with(sliders: Map<String, Slider>, from: Adjust) = sliders.values.fold(this) { a, s -> s.set(a, s.get(from)) }

/** With the [shares] of [from] in place of its own. */
fun PhotoEdit.taking(from: PhotoEdit, shares: Set<Share>): PhotoEdit = shares.fold(this) { e, share ->
    val a = e.adjust
    when (share) {
        Share.FILM -> e.copy(film = from.film, strength = from.strength)
        Share.LIGHT -> e.copy(adjust = a.with(lightSliders, from.adjust))
        Share.COLOR -> e.copy(adjust = a.with(colorSliders, from.adjust))
        Share.CURVE -> e.copy(adjust = a.copy(curves = from.adjust.curves, regions = from.adjust.regions))
        Share.MIXER -> e.copy(adjust = a.copy(mixer = from.adjust.mixer, grey = from.adjust.grey, greys = from.adjust.greys))
        Share.GRADING -> e.copy(adjust = a.copy(grading = from.adjust.grading))
        Share.EFFECTS -> e.copy(adjust = a.with(effectSliders + vignetteSliders + grainSliders, from.adjust))
        Share.DETAIL -> e.copy(adjust = a.with(sharpSliders + noiseSliders, from.adjust))
        Share.CUT -> e.copy(cut = from.cut)
        Share.MASKS -> e.copy(masks = from.masks)
        Share.RETOUCH -> e.copy(patches = from.patches)
        Share.BLUR -> e.copy(blur = from.blur)
        Share.EXTRAS -> e.copy(extras = from.extras)
    }
}

/** What someone changed, compared to [start]. */
fun PhotoEdit.changed(start: PhotoEdit = PhotoEdit(neutral = neutral, cut = Edit(shape = cut.shape), extras = extras)): Set<Share> =
    Share.entries.filterTo(LinkedHashSet()) { taking(start, setOf(it)) != this }

/** All that changes something, [by] times as strong. What only says how, like a radius, stays. */
fun Adjust.scaled(by: Float): Adjust {
    if (by == 1f) return this
    // nothing times something can be a zero below zero, which would count as a change
    fun Float.more(low: Float = -1f) = (this * by).coerceIn(low, 1f) + 0f
    val strengths = lightSliders + colorSliders + effectSliders + regionSliders + hueSlider + listOf("vignette", "grain", "sharpness", "noise", "colorNoise").associateWith { (vignetteSliders + grainSliders + sharpSliders + noiseSliders).getValue(it) }
    fun Points.more(): Points {
        val p = map { (x, y) -> x to (x + (y - x) * by).coerceIn(0f, 1f) }
        return if (p.all { it.first == it.second } && p.size == 2) emptyList() else p
    }
    fun Shade.more() = copy(saturation = saturation.more(0f), light = light.more())
    return strengths.values.fold(this) { a, s -> s.set(a, (s.get(this) * by).coerceIn(s.range) + 0f) }.copy(
        curves = Curves(curves.all.more(), curves.red.more(), curves.green.more(), curves.blue.more()),
        mixer = mixer.map { Mix(it.hue.more(), it.saturation.more(), it.lightness.more()) },
        greys = greys.map { it.more() },
        grading = grading.copy(shadows = grading.shadows.more(), middle = grading.middle.more(), highlights = grading.highlights.more(), all = grading.all.more()),
    )
}

/** A preset laid over this photo, from not at all to twice as strong as it was kept. */
fun PhotoEdit.withPreset(preset: PhotoEdit, shares: Set<Share>, amount: Float): PhotoEdit =
    taking(preset.copy(strength = (preset.strength * amount).coerceIn(0f, 2f), adjust = preset.adjust.scaled(amount)), shares intersect Share.colors)
