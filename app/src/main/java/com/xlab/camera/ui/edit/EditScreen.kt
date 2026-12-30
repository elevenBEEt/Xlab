package com.xlab.camera.ui.edit

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.CloseUp
import com.xlab.camera.save.Preset
import com.xlab.camera.save.edgesOf
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.GlyphAction
import com.xlab.camera.ui.Hairline
import com.xlab.camera.ui.PanelSurface
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.TextAction
import com.xlab.camera.ui.Tool
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Worked
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.effectSliders
import com.xlab.core.edit.grainSliders
import com.xlab.core.edit.lightSliders
import com.xlab.core.edit.noiseSliders
import com.xlab.core.edit.sharpSliders
import com.xlab.core.edit.vignetteSliders
import com.xlab.core.look.Look
import com.xlab.core.render.Extras
import com.xlab.core.render.Part
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Everything the editor shows. */
data class EditUi(
    val picture: Bitmap?,
    val edit: PhotoEdit,
    val looks: List<Look>,
    /** Small pictures of the films by their id, of the presets by theirs, and of no film under an empty name. */
    val samples: Map<String, Bitmap> = emptyMap(),
    val mine: List<Preset> = emptyList(),
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    /** How much of the photo is how bright, from black to white, the most of it as 1. */
    val histogram: List<Float> = emptyList(),
    /** The color of the mixer that is being changed. */
    val family: Int = 0,
    /** Where a color was picked, as parts of the width and height. */
    val touched: Offset? = null,
    /** The photo is shown as it was before. */
    val comparing: Boolean = false,
    val problem: String? = null,
    val working: Boolean = false,
    /** The part someone looks at closely, sharper than [picture]. */
    val close: CloseUp? = null,
    /** A small copy of the original. */
    val source: Worked? = null,
    /** It takes longer than usual to draw what was changed. */
    val busy: Boolean = false,
)

class EditActions(
    val cancel: () -> Unit = {},
    /** Changes that follow each other under one name are one step for undo, until [done]. */
    val change: (PhotoEdit, String) -> Unit = { _, _ -> },
    val done: () -> Unit = {},
    val undo: () -> Unit = {},
    val redo: () -> Unit = {},
    val compare: (Boolean) -> Unit = {},
    val family: (Int) -> Unit = {},
    /** Picks the color at a place of the picture, as parts of its width and height. */
    val pick: (Offset) -> Unit = {},
    /** Fingers moved over the picture, as parts of its width and height, and spread by a factor. */
    val move: (dx: Float, dy: Float, factor: Float) -> Unit = { _, _, _ -> },
    /** Which part of the picture fills the screen, or null for all of it. */
    val closer: (Part?) -> Unit = {},
    val keepPreset: (String) -> Unit = {},
    val deletePreset: (Preset) -> Unit = {},
    val save: () -> Unit = {},
) {
    /** A change that is a step of its own. */
    fun once(edit: PhotoEdit) {
        done()
        change(edit, "once")
        done()
    }
}

internal val tools = listOf(
    "Presets" to Glyph.FILM, "Light" to Glyph.LIGHT, "Color" to Glyph.COLOR, "Curve" to Glyph.CURVE, "Mixer" to Glyph.MIXER, "Effects" to Glyph.EFFECTS, "Detail" to Glyph.DETAIL,
    "Crop" to Glyph.CROP, "Extras" to Glyph.EXTRAS,
)

/** Makes a new photo from the original of another one. */
@Composable
fun EditPhoto(ui: EditUi, act: EditActions) = Column(Modifier.fillMaxSize()) {
    var tab by rememberSaveable { mutableStateOf("Presets") }
    var channel by rememberSaveable { mutableStateOf("All") }
    val t = remember { EditTools() }
    // a finger rests on Masking
    var held by remember { mutableStateOf(false) }
    val edit = ui.edit
    val edges by produceState<Bitmap?>(null, held && tab == "Detail" && !ui.comparing, edit.adjust.detail, edit.cut, edit.extras.border, ui.source) {
        val from = ui.source
        value = if (!held || tab != "Detail" || ui.comparing || from == null) null else withContext(Dispatchers.Default) { edgesOf(from, edit) }
    }
    fun adjust(to: Adjust, key: String) = act.change(edit.copy(adjust = to), key)
    val ready = !ui.working && ui.picture != null
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        TextAction("Cancel", enabled = !ui.working, tone = Color.Transparent, onClick = act.cancel)
        Row {
            GlyphAction(Glyph.UNDO, "Undo", enabled = ready && ui.canUndo, onClick = act.undo)
            GlyphAction(Glyph.REDO, "Redo", enabled = ready && ui.canRedo, onClick = act.redo)
        }
        // the photo it is made from stays as it is
        TextAction(if (ui.working) "Saving" else if (LocalDensity.current.fontScale > 1.5f) "Save" else "Save copy", enabled = ready, tone = Color.Transparent, onClick = act.save)
    }
    val source = ui.source?.picture
    val tool = if (ui.working || ui.picture == null || source == null) null else remember(edit, act, source) { Touching(edit, act, t, source) }.forTab(tab)
    Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 12.dp), Alignment.Center) {
        if (ui.picture != null) Shown(ui, tab, act, edges, tool) else Text(ui.problem ?: "Opening the photo", color = Quiet)
        if (ui.picture != null && tab == "Curve") CurveOverPhoto(edit.adjust.curves, channel, ui.histogram, ui.comparing, act.compare, { c, key -> adjust(edit.adjust.copy(curves = c), key) }, act.done)
        else if (tool != null) CompareButton(ui.comparing, act.compare, Modifier.align(Alignment.BottomEnd))
        if (ui.busy && ui.picture != null) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(12.dp).size(24.dp).semantics { contentDescription = "Working on the photo" }, color = Bright, strokeWidth = 2.5.dp)
    }
    if (ui.problem != null && ui.picture != null) Text(ui.problem, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(PanelSurface)) {
        // one height for all, so the picture stays where it is. Only the curve needs no more than a row, as it lies on the photo.
        Box(Modifier.fillMaxWidth().then(if (tab == "Curve") Modifier.padding(bottom = 6.dp) else Modifier.height(250.dp)).padding(top = if (tab == "Curve") 6.dp else 10.dp)) {
            when (tab) {
                "Presets" -> PresetPanel(ui, act)
                "Light" -> SlidersPanel(lightSliders, edit.adjust, ::adjust, act.done)
                "Color" -> SlidersPanel(colorSliders, edit.adjust, ::adjust, act.done)
                "Curve" -> CurvePanel(edit.adjust.curves, channel, { channel = it }, { c, key -> adjust(edit.adjust.copy(curves = c), key) }, act.done)
                "Mixer" -> MixerPanel(edit.adjust.mixer, ui.family, act.family, { m, key -> adjust(edit.adjust.copy(mixer = m), key) }, act.done)
                "Effects" -> SlidersPanel(effectSliders + vignetteSliders + grainSliders, edit.adjust, ::adjust, act.done)
                "Detail" -> SlidersPanel(sharpSliders + noiseSliders, edit.adjust, ::adjust, act.done, "sharpMasking" to { held = it }) {
                    if (edit.adjust.sharpness > 0f) Hint("Hold Masking to see in white what is sharpened.")
                }
                "Crop" -> CropPanel(edit, t, source, act)
                else -> ExtrasPanel(edit.extras, (ui.looks.find { it.id == edit.film }?.glow ?: 0f) > 0f, { act.once(edit.copy(extras = it)) }, { act.change(edit.copy(extras = it), "glow") }, act.done)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
            for ((name, glyph) in tools) {
                val on = name == tab
                Column(
                    Modifier.widthIn(min = 66.dp).clip(RoundedCornerShape(14.dp)).selectable(on, enabled = !ui.working, role = Role.Tab) { t.leave(); tab = name }.padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Tool(glyph, name, color = if (on) Bright else Quiet)
                    Box(Modifier.size(26.dp, 2.dp).clip(CircleShape).background(if (on) Accent else Color.Transparent))
                }
            }
        }
    }
}
