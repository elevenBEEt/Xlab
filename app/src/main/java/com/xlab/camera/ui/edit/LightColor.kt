package com.xlab.camera.ui.edit

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Slider
import com.xlab.core.edit.Spot
import com.xlab.core.edit.autoBalance
import com.xlab.core.edit.autoLight
import com.xlab.core.edit.balanceFor
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.lightSliders
import com.xlab.core.edit.without
import com.xlab.core.raw.PackedImage

/** Every slider of [these] back at its start. */
internal fun Adjust.without(these: Map<String, Slider>) = these.values.fold(this) { a, s -> s.set(a, s.usual) }

@Composable
internal fun LightPanel(open: (String) -> Unit, edit: PhotoEdit, t: EditTools, source: PackedImage?, act: EditActions, change: (Adjust, String) -> Unit) = Panel {
    val a = edit.adjust
    PanelRow {
        TextAction("Curve", glyph = Glyph.CURVE) { open("Curve") }
        TextAction("Auto light", enabled = source != null) { act.once(edit.copy(adjust = autoLight(source!!, a))) }
        TextAction("Reset", enabled = a != a.without(lightSliders)) { act.once(edit.copy(adjust = a.without(lightSliders))) }
    }
    Dials(lightSliders, a, change, act.done, setOf("exposure", "whites", "blacks")) { t.held = it }
}

@Composable
internal fun ColorPanel(open: (String) -> Unit, edit: PhotoEdit, t: EditTools, source: PackedImage?, act: EditActions, change: (Adjust, String) -> Unit) = Panel {
    val a = edit.adjust
    fun balance(warmth: Float, tint: Float) = act.once(edit.copy(adjust = a.copy(temperature = warmth, tint = tint)))
    PanelRow {
        TextAction("Mixer", glyph = Glyph.MIXER) { open("Mixer") }
        TextAction("Grading", glyph = Glyph.GRADING) { open("Grading") }
        ChoicePill("B&W", a.grey) { act.once(edit.copy(adjust = a.copy(grey = !a.grey))); if (!a.grey) open("Mixer") }
        ChoicePill("As shot", a.temperature == 0f && a.tint == 0f) { balance(0f, 0f) }
        TextAction("Auto color", enabled = source != null) { autoBalance(source!!).let { (warmth, tint) -> balance(warmth, tint) } }
        ChoicePill("Pick grey", t.pickGrey) { t.pickGrey = !t.pickGrey }
        TextAction("Reset", enabled = a != a.without(colorSliders)) { act.once(edit.copy(adjust = a.without(colorSliders))) }
    }
    if (t.pickGrey) Hint("Tap something in the photo that is really grey or white.")
    Dials(colorSliders, a, change, act.done)
}

/** The place someone taps becomes grey. Only when the finger is lifted, as the first of two that look closer means no color. */
internal fun Touching.colorTouch(): PhotoTool? = if (!t.pickGrey) null else PhotoTool({ at, _, _ -> t.path = listOf(at); true }, { t.path = listOf(it) }, {
    val c = source.sampleAt(original(t.path.last()))
    t.path = emptyList()
    val (warmth, tint) = balanceFor(c[0], c[1], c[2])
    t.pickGrey = false
    act.once(edit.copy(adjust = edit.adjust.copy(temperature = warmth, tint = tint)))
}, { t.path = emptyList() })

/** The color at a place of the original, averaged over a few pixels. */
internal fun PackedImage.sampleAt(p: Spot): FloatArray {
    val sum = FloatArray(3)
    val cx = (p.x * width).toInt()
    val cy = (p.y * height).toInt()
    for (dy in -2..2) for (dx in -2..2) {
        val v = data[(cy + dy).coerceIn(0, height - 1) * width + (cx + dx).coerceIn(0, width - 1)]
        for (c in 0..2) sum[c] += (v shr (20 - 10 * c) and 1023) / 1023f / 25f
    }
    return sum
}
