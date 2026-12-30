package com.xlab.camera.ui.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Mix
import com.xlab.core.edit.families

/** In the order of [families]. */
private val familyColors = listOf(0xFFE5443B, 0xFFEF8A34, 0xFFECC83D, 0xFF58B256, 0xFF45B8B0, 0xFF3F7FE0, 0xFF8458D6, 0xFFD64FA8).map { Color(it) }

fun familyColor(k: Int) = familyColors[k]

/** The colors a slider of the mixer goes through. */
private fun mixTrack(k: Int, what: String): List<Color> {
    val c = familyColors[k]
    return when (what) {
        "hue" -> listOf(familyColors[(k + 7) % 8], c, familyColors[(k + 1) % 8])
        "saturation" -> listOf(Color(0xFF808080), c)
        else -> listOf(lerp(c, Color.Black, 0.75f), c, lerp(c, Color.White, 0.75f))
    }
}

/** What a drag on the photo changes in the mixer. */
internal val mixParts = listOf("Hue", "Saturation", "Lightness")

internal fun Mix.part(k: Int) = when (k) { 0 -> hue; 1 -> saturation; else -> lightness }
internal fun Mix.withPart(k: Int, v: Float) = when (k) { 0 -> copy(hue = v); 1 -> copy(saturation = v); else -> copy(lightness = v) }

@Composable
fun MixerPanel(
    adjust: Adjust, family: Int, choose: (Int) -> Unit, dragging: Boolean, drag: (Boolean) -> Unit, part: Int, partOf: (Int) -> Unit, change: (Adjust, String) -> Unit, done: () -> Unit,
) = Panel {
    val mixer = adjust.mixer
    PanelRow {
        ChoicePill("Black & white", adjust.grey) { done(); change(adjust.copy(grey = !adjust.grey), "grey"); done() }
        ChoicePill("Drag on photo", dragging) { drag(!dragging) }
        TextAction("Reset", enabled = mixer != Adjust().mixer || adjust.greys != Adjust().greys) { done(); change(adjust.copy(mixer = Adjust().mixer, greys = Adjust().greys), "mixer.reset"); done() }
    }
    if (adjust.grey) {
        families.forEachIndexed { k, f ->
            val v = adjust.greys[k]
            AdjustRow(f.name, v, -1f..1f, hundred(v), onDone = done, track = listOf(Color.Black, familyColors[k], Color.White)) { to -> change(adjust.copy(greys = adjust.greys.mapIndexed { i, old -> if (i == k) to else old }), "greys.$k") }
        }
        return@Panel
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        families.forEachIndexed { k, f ->
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).selectable(k == family, role = Role.RadioButton) { choose(k) }
                    .semantics { contentDescription = f.name }.padding(top = 5.dp, bottom = 3.dp),
                Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(36.dp).border(2.dp, if (k == family) Bright else Color.Transparent, CircleShape).padding(5.dp).clip(CircleShape).background(familyColors[k]))
                Box(Modifier.size(5.dp).clip(CircleShape).background(if (mixer[k] != Mix()) Accent else Color.Transparent))
            }
        }
    }
    val m = mixer[family]
    mixParts.forEachIndexed { k, name ->
        AdjustRow(name, m.part(k), -1f..1f, hundred(m.part(k)), onDone = done, track = mixTrack(family, name.lowercase())) { to ->
            partOf(k)
            change(adjust.copy(mixer = mixer.mapIndexed { i, old -> if (i == family) m.withPart(k, to) else old }), "mixer.$family.${name.lowercase()}")
        }
    }
    Text(
        if (dragging) "Drag up or down on a color in the photo: ${mixParts[part].lowercase()}." else "Or touch a color in the photo to pick it.",
        Modifier.padding(horizontal = 18.dp, vertical = 6.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium,
    )
}

/** Up and down on a color of the photo. */
internal fun Touching.mixerTouch(): PhotoTool? = if (!t.dragMix) null else PhotoTool(
    { at, _, _ ->
        // which color is under the finger is known a moment later, and until then nothing changes. Grey never does
        val asked = Grab("asked", at)
        t.grab = asked
        act.pick(at) { k -> if (t.grab === asked) t.grab = if (k == null) null else Grab("mix", at, listOf(edit.adjust.mixed(k, t.mixPart)), k) }
        true
    },
    { at ->
        t.grab?.takeIf { it.what == "mix" }?.let { g ->
            val to = (g.v[0] + (g.at.y - at.y) * 2.2f).coerceIn(-1f, 1f)
            act.change(edit.copy(adjust = edit.adjust.withMixed(g.number, t.mixPart, to)), "mixer.drag.${g.number}")
        }
    },
    { t.grab = null; act.done() }, { t.grab = null; act.done() },
)

/** What a drag on color [k] changes: how bright it gets in black and white, or else the chosen [part] of the mixer. */
private fun Adjust.mixed(k: Int, part: Int) = if (grey) greys[k] else mixer[k].part(part)
private fun Adjust.withMixed(k: Int, part: Int, to: Float) =
    if (grey) copy(greys = greys.mapIndexed { i, v -> if (i == k) to else v }) else copy(mixer = mixer.mapIndexed { i, m -> if (i == k) m.withPart(part, to) else m })
