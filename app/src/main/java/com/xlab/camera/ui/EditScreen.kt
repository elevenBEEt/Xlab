package com.xlab.camera.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Preset
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.lightSliders
import com.xlab.core.look.Look
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.settings.Keys
import java.util.Locale
import kotlinx.coroutines.delay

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

private val tools = listOf(
    "Presets" to Glyph.FILM, "Light" to Glyph.LIGHT, "Color" to Glyph.COLOR, "Curve" to Glyph.CURVE, "Mixer" to Glyph.MIXER, "Crop" to Glyph.CROP, "Extras" to Glyph.EXTRAS,
)

/** Makes a new photo from the original of another one. */
@Composable
fun EditPhoto(ui: EditUi, act: EditActions) = Column(Modifier.fillMaxSize()) {
    var tab by rememberSaveable { mutableStateOf("Presets") }
    var channel by rememberSaveable { mutableStateOf("All") }
    val edit = ui.edit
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
    Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 12.dp), Alignment.Center) {
        if (ui.picture != null) Shown(ui, tab, act) else Text(ui.problem ?: "Opening the photo", color = Quiet)
        if (ui.picture != null && tab == "Curve") CurveOverPhoto(edit.adjust.curves, channel, ui.histogram, ui.comparing, act.compare, { c, key -> adjust(edit.adjust.copy(curves = c), key) }, act.done)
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
                "Crop" -> CropPanel(edit.cut, { act.once(edit.copy(cut = it)) }, { act.change(edit.copy(cut = it), "angle") }, act.done)
                else -> ExtrasPanel(edit.extras, (ui.looks.find { it.id == edit.film }?.glow ?: 0f) > 0f, { act.once(edit.copy(extras = it)) }, { act.change(edit.copy(extras = it), "glow") }, act.done)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
            for ((name, glyph) in tools) {
                val on = name == tab
                Column(
                    Modifier.widthIn(min = 66.dp).clip(RoundedCornerShape(14.dp)).selectable(on, enabled = !ui.working, role = Role.Tab) { tab = name }.padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Tool(glyph, name, color = if (on) Bright else Quiet)
                    Box(Modifier.size(26.dp, 2.dp).clip(CircleShape).background(if (on) Accent else Color.Transparent))
                }
            }
        }
    }
}

@Composable
private fun Shown(ui: EditUi, tab: String, act: EditActions) {
    val picture = ui.picture ?: return
    val does by rememberUpdatedState(act)
    val cutting = tab == "Crop" && !ui.working
    val picking = tab == "Mixer" && !ui.working
    var hint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(3_000)
        hint = false
    }
    Box(Modifier.aspectRatio(picture.width.toFloat() / picture.height), if (tab == "Curve") Alignment.TopCenter else Alignment.BottomCenter) {
        Image(
            picture.asImageBitmap(), "The photo as it will be saved",
            Modifier.fillMaxSize().drawWithContent {
                drawContent()
                if (cutting) for (k in 1..2) {
                    val line = Color.White.copy(alpha = 0.5f)
                    drawLine(line, Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height), 1.dp.toPx())
                    drawLine(line, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1.dp.toPx())
                }
                if (picking && !ui.comparing) ui.touched?.let {
                    val at = Offset(it.x * size.width, it.y * size.height)
                    drawCircle(familyColor(ui.family), 10.dp.toPx(), at)
                    drawCircle(Color.White, 14.dp.toPx(), at, style = Stroke(2.dp.toPx()))
                }
            }.semantics { customActions = listOf(CustomAccessibilityAction(if (ui.comparing) "Show it as it will be" else "Show it as it was") { does.compare(!ui.comparing); true }) }
                .pointerInput(cutting, picking) {
                    if (!cutting) {
                        detectTapGestures(
                            onLongPress = { hint = false; does.compare(true) },
                            onPress = { tryAwaitRelease(); does.compare(false) },
                            onTap = { if (picking) does.pick(Offset(it.x / size.width, it.y / size.height)) },
                        )
                        return@pointerInput
                    }
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val pan = event.calculatePan()
                            val spread = event.calculateZoom()
                            if (pan != Offset.Zero || spread != 1f) does.move(pan.x / size.width, pan.y / size.height, spread)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        } while (event.changes.any { it.pressed })
                        does.done()
                    }
                },
        )
        val word = if (ui.comparing) "As it was" else if (hint && !cutting && tab != "Curve") "Hold to compare" else null
        if (word != null) Text(
            // may be wider than a narrow photo
            word, Modifier.wrapContentWidth(unbounded = true).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 12.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium, maxLines = 1,
        )
    }
}

@Composable
private fun CropPanel(edit: Edit, change: (Edit) -> Unit, turn: (Edit) -> Unit, done: () -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        optionsOf(Keys.ASPECT).forEach { (shape, label) -> ChoicePill(label, edit.shape == shape) { change(edit.copy(shape = shape)) } }
        Spacer(Modifier.width(8.dp))
        TextAction("Turn", glyph = Glyph.TURN) { change(edit.copy(quarter = (edit.quarter + 1) % 4)) }
    }
    AdjustRow("Straighten", edit.angle, -15f..15f, String.format(Locale.US, "%.1f°", edit.angle), onDone = done) { turn(edit.copy(angle = it)) }
    Text("Drag or pinch the photo to frame it.", Modifier.fillMaxWidth(), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ExtrasPanel(extras: Extras, glows: Boolean, change: (Extras) -> Unit, glow: (Extras) -> Unit, done: () -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
    @Composable
    fun Line(name: String, content: @Composable () -> Unit) = if (LocalDensity.current.fontScale > 1.5f) Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.spacedBy(4.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        // the largest letters need more room than there is
        Box(Modifier.horizontalScroll(rememberScrollState())) { content() }
    } else Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        content()
    }
    Line("Border") { Segments(optionsOf(Keys.BORDER), extras.border) { change(extras.copy(border = it)) } }
    Line("Light leak") { Segments(optionsOf(Keys.LEAK), extras.leak) { change(extras.copy(leak = it)) } }
    Line("Date") { Segments(listOf("false" to "Off", "true" to "On"), extras.date.toString()) { change(extras.copy(date = it == "true")) } }
    if (glows) AdjustRow("Film glow", extras.glow, 0f..1.5f, "${Math.round(extras.glow * 100)}", 1f, done) { glow(extras.copy(glow = it)) }
}
