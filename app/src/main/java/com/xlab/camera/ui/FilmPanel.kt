package com.xlab.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.core.look.Look

/** One thing about a look that a slider can change. */
class Control(val name: String, val help: String, val range: ClosedFloatingPointRange<Float>, val get: (Look) -> Float, val set: (Look, Float) -> Look)

val controls = listOf(
    Control("Strength", "How much of the film's color is used.", 0f..1f, { it.strength }) { l, v -> l.copy(strength = v) },
    Control("Grain", "Film grain.", 0f..1f, { it.grain }) { l, v -> l.copy(grain = v) },
    Control("Grain size", "Small is fine film, large is fast film.", 0.5f..3f, { it.grainSize }) { l, v -> l.copy(grainSize = v) },
    Control("Color chrome", "Deepens strong colors so they keep their detail.", 0f..1f, { it.colorChrome }) { l, v -> l.copy(colorChrome = v) },
    Control("Warmth", "Left is cooler, right is warmer.", -1f..1f, { it.warmth }) { l, v -> l.copy(warmth = v) },
    Control("Contrast", "", 0.5f..2f, { it.contrast }) { l, v -> l.copy(contrast = v) },
    Control("Saturation", "", 0f..2f, { it.saturation }) { l, v -> l.copy(saturation = v) },
    Control("Dark corners", "", 0f..1f, { it.vignette }) { l, v -> l.copy(vignette = v) },
    Control("Glow", "Red glow around lamps and bright windows. It shows in the finished photo, not live.", 0f..1f, { it.glow }) { l, v -> l.copy(glow = v) },
    Control("Sharpness", "Added to the sharpening in Settings.", 0f..1f, { it.sharpen }) { l, v -> l.copy(sharpen = v) },
)

/** Changes the film while the picture above shows it live. */
@Composable
fun FilmPanel(look: Look, changed: Boolean, onChange: (Look) -> Unit, onDone: () -> Unit, onReset: () -> Unit, onMore: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    var chosen by rememberSaveable { mutableStateOf("Grain") }
    val control = controls.first { it.name == chosen }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text(look.fullName, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (changed) TextAction("Undo changes", onClick = onReset)
        TextAction("More", onClick = onMore)
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp)) {
        controls.forEach { c -> ChoicePill(c.name, c.name == chosen) { chosen = c.name } }
    }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val signed = control.range.start < 0f
        ThinSlider("${control.name} amount", control.get(look), control.range, Modifier.weight(1f), onDone) { onChange(control.set(look, it)) }
        Text(
            Math.round(control.get(look) * 100).let { if (signed && it > 0) "+$it" else "$it" }, Modifier.width(48.dp),
            color = Bright, textAlign = TextAlign.End, style = MaterialTheme.typography.labelLarge,
        )
    }
}
