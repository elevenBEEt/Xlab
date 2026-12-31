package com.xlab.camera.ui.edit

import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.Accent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenu
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.xlab.camera.ui.Glyph
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Slider
import com.xlab.core.edit.Spot
import com.xlab.core.edit.autoBalance
import com.xlab.core.edit.balanceFor
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.lightSliders
import com.xlab.core.edit.without
import com.xlab.core.raw.PackedImage

/** Every slider of [these] back at its start. */
internal fun Adjust.without(these: Map<String, Slider>) = these.values.fold(this) { a, s -> s.set(a, s.usual) }

@Composable
internal fun LightPanel(open: (String) -> Unit, edit: PhotoEdit, t: EditTools, act: EditActions, change: (Adjust, String) -> Unit) = Panel {
    val a = edit.adjust
    PanelRow(end = true) {
        PanelButton("Curve", Glyph.CURVE) { open("Curve") }
    }
    Dials(lightSliders, a, change, act.done, setOf("exposure", "whites", "blacks")) { t.held = it }
}

@Composable
internal fun ColorPanel(open: (String) -> Unit, edit: PhotoEdit, t: EditTools, source: PackedImage?, act: EditActions, change: (Adjust, String) -> Unit) = Panel {
    val a = edit.adjust
    fun balance(warmth: Float, tint: Float) = act.once(edit.copy(adjust = a.copy(temperature = warmth, tint = tint)))
    PanelRow {
        Balance(when { t.pickGrey -> "Pick grey"; a.temperature == 0f && a.tint == 0f -> "As shot"; else -> "Own" }, listOf(
            "As shot" to { t.pickGrey = false; balance(0f, 0f) },
            "Auto color" to { if (source != null) autoBalance(source).let { (warmth, tint) -> t.pickGrey = false; balance(warmth, tint) } },
            (if (t.pickGrey) "Pick no grey" else "Pick grey") to { t.pickGrey = !t.pickGrey },
        ))
        Spacer(Modifier.weight(1f))
        PanelButton("Mixer", Glyph.MIXER) { open("Mixer") }
        PanelButton("Grading", Glyph.GRADING) { open("Grading") }
    }
    if (t.pickGrey) Hint("Tap something in the photo that is really grey or white.")
    Dials(colorSliders, a, change, act.done)
}

/** Where white comes from, and the other places it can come from behind it. */
@Composable
private fun Balance(now: String, choices: List<Pair<String, () -> Unit>>) {
    var open by remember { mutableStateOf(false) }
    Box {
        Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button) { open = true }.semantics { contentDescription = "White balance" }.heightIn(min = 48.dp), Alignment.CenterStart) {
            Text(now, Modifier.drawBehind { drawLine(Accent, Offset(0f, size.height + 3.dp.toPx()), Offset(size.width, size.height + 3.dp.toPx()), 1.dp.toPx()) }, style = MaterialTheme.typography.bodyMedium, color = if (now == "As shot") Quiet else Accent, maxLines = 1)
        }
        DropdownMenu(open, { open = false }, containerColor = Raised) {
            for ((name, does) in choices) DropdownMenuItem({ Text(name, style = MaterialTheme.typography.bodyLarge) }, onClick = { open = false; does() })
        }
    }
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
