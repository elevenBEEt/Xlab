package com.xlab.camera.ui.edit

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xlab.camera.save.CloseUp
import com.xlab.camera.save.Preset
import com.xlab.camera.save.edgesOf
import com.xlab.camera.save.lostLight
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.GlyphAction
import com.xlab.camera.ui.GlyphIcon
import com.xlab.camera.ui.Hairline
import com.xlab.camera.ui.PanelSurface
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.TextAction
import com.xlab.camera.ui.Tool
import com.xlab.camera.ui.Track
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Share
import com.xlab.core.edit.Slider
import com.xlab.core.edit.Worked
import com.xlab.core.edit.autoBalance
import com.xlab.core.edit.autoLight
import com.xlab.core.edit.changed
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
import kotlinx.coroutines.delay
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
    /** Films someone marked. */
    val favourites: Set<String> = emptySet(),
    /** The same for red, green and blue. */
    val channels: List<List<Float>> = emptyList(),
    /** The photo as it came from the camera, and as it was when it was opened here. */
    val taken: PhotoEdit = PhotoEdit(),
    val opened: PhotoEdit = PhotoEdit(),
    /** Something was copied from a photo, and another photo was edited before this one. */
    val canPaste: Boolean = false,
    val canRepeat: Boolean = false,
    val showsHistogram: Boolean = false,
    /** What the next step back or forward is called. */
    val undoes: String? = null,
    val redoes: String? = null,
    /** It takes longer than usual to draw what was changed. */
    val busy: Boolean = false,
    /** [picture] is all of the photo, as [EditActions.whole] asked for. */
    val whole: Boolean = false,
    /** Only in Test mode. */
    val timer: EditTimer? = null,
) {
    /** What someone did to the photo. The camera already gave it a shape, a border or a date, and those are no change. */
    val changed: Set<Share> get() = edit.changed(PhotoEdit(neutral = edit.neutral, cut = taken.cut, extras = taken.extras))
}

class EditActions(
    val cancel: () -> Unit = {},
    /** Changes that follow each other under one name are one step for undo, until [done]. */
    val change: (PhotoEdit, String) -> Unit = { _, _ -> },
    val done: () -> Unit = {},
    val undo: () -> Unit = {},
    val redo: () -> Unit = {},
    val compare: (Boolean) -> Unit = {},
    val family: (Int) -> Unit = {},
    /** Picks the color at a place of the picture, as parts of its width and height, and says which of the mixer it is. Null for grey. */
    val pick: (Offset, picked: (Int?) -> Unit) -> Unit = { _, _ -> },
    /** All of the photo is needed, or only what is kept of it. */
    val whole: (Boolean) -> Unit = {},
    /** Which part of the picture fills the screen, or null for all of it. */
    val closer: (Part?) -> Unit = {},
    val keepPreset: (name: String, shares: Set<Share>, group: String) -> Unit = { _, _, _ -> },
    val deletePreset: (Preset) -> Unit = {},
    val changePreset: (Preset) -> Unit = {},
    /** They change places. */
    val swapPresets: (Preset, Preset) -> Unit = { _, _ -> },
    val favouriteFilm: (String, Boolean) -> Unit = { _, _ -> },
    val hideFilm: (String) -> Unit = {},
    val copy: (Set<Share>) -> Unit = {},
    val paste: () -> Unit = {},
    /** The colors of the photo that was edited last. */
    val repeat: () -> Unit = {},
    val histogram: (Boolean) -> Unit = {},
    val save: () -> Unit = {},
) {
    /** A change that is a step of its own. */
    fun once(edit: PhotoEdit) {
        done()
        change(edit, "once")
        done()
    }
}

/** What there is to do with a photo, in the row at the very bottom. */
internal val tools = listOf("Presets" to Glyph.FILM, "Crop" to Glyph.CROP, "Edit" to Glyph.EDIT, "Masks" to Glyph.MASKING)

/** The parts of Edit, in the row above it. */
internal val sections = listOf("Light" to Glyph.LIGHT, "Color" to Glyph.COLOR, "Effects" to Glyph.EFFECTS, "Detail" to Glyph.DETAIL, "Extras" to Glyph.EXTRAS)

/** What is opened from a part of Edit. */
private val inside = mapOf("Curve" to "Light", "Mixer" to "Color", "Grading" to "Color")

/** Which button leads to something that was changed. */
private fun sectionOf(share: Share) = when (share) {
    Share.FILM -> "Presets"
    Share.CUT -> "Crop"
    Share.LIGHT, Share.CURVE -> "Light"
    Share.COLOR, Share.MIXER, Share.GRADING -> "Color"
    Share.EFFECTS -> "Effects"
    Share.DETAIL -> "Detail"
    Share.EXTRAS -> "Extras"
}

/** The sliders of a part of Edit, on the pages it has. */
private fun pagesOf(section: String): List<Pair<String, Map<String, Slider>>> = when (section) {
    "Light" -> listOf("Light" to lightSliders)
    "Color" -> listOf("Color" to colorSliders)
    "Effects" -> listOf("Look" to effectSliders, "Vignette" to vignetteSliders, "Grain" to grainSliders)
    "Detail" -> listOf("Sharpness" to sharpSliders, "Noise" to noiseSliders)
    else -> emptyList()
}

/** What a finger that rests on a slider asks to see. */
@Composable
private fun coverFor(ui: EditUi, t: EditTools): Cover? {
    val held = t.held.takeIf { !ui.comparing }
    val edit = ui.edit
    // the edges come from the original, lost light from the picture as it is shown
    val edges = held == "sharpMasking"
    val made by produceState<Pair<String, Cover>?>(null, held, if (edges) listOf(edit.adjust.detail, edit.cut, edit.extras.border, ui.source) else ui.close ?: ui.picture) {
        val from = ui.source
        val shown = ui.picture
        val close = ui.close
        value = if (held == null || from == null || shown == null) null else withContext(Dispatchers.Default) {
            held to when {
                edges -> Cover(edgesOf(from, edit), true)
                // only this one follows the finger close up. It never has a border in it
                close != null -> Cover(lostLight(close.bitmap, PhotoEdit()), part = close.part)
                else -> Cover(lostLight(shown, edit))
            }
        }
    }
    return made?.takeIf { it.first == held }?.second
}

/** Makes a new photo from the original of another one. */
@Composable
fun EditPhoto(ui: EditUi, act: EditActions) = Column(Modifier.fillMaxSize().timed(ui.timer, ui.edit)) {
    ui.timer?.let { FramesFor(it) }
    // which of the tools is open, or none, so the photo has all the room
    var main by rememberSaveable { mutableStateOf("") }
    var section by rememberSaveable { mutableStateOf("Light") }
    // the sliders of Edit are folded away, and its row stays
    var folded by rememberSaveable { mutableStateOf(false) }
    var channel by rememberSaveable { mutableStateOf("All") }
    val t = remember { EditTools() }
    val edit = ui.edit
    val tab = if (main != "Edit") main else if (folded) "" else section
    val pages = pagesOf(tab)
    val page = pages.getOrNull(t.pages[tab] ?: 0) ?: pages.firstOrNull()
    val masking = main == "Masks"
    t.follow(edit.masks)
    val mask = t.maskOf(edit).takeIf { masking }
    // it can be gone after a step back, and its sliders with it
    if (masking && mask == null) t.maskSection = SHAPE
    val sliders = if (masking) maskSlidersOf(t.maskSection) else page?.second.orEmpty()
    val cover = coverFor(ui, t) ?: if (masking) maskCover(ui, t) else null
    // Not a function handed on as ::adjust: Compose counts two of those as the same one, even when each holds another edit. The first
    // would stay in use, and take back whatever else was changed since.
    val adjust = { to: Adjust, key: String ->
        if (key in sliders) t.active[tab] = key
        if (mask == null) act.change(edit.copy(adjust = to), key) else act.change(edit.withMask(t.mask, mask.copy(adjust = to)), "mask.${t.mask}.$key")
    }
    /** What a finger still does in one tool ends before the next one opens. */
    fun go(does: () -> Unit) {
        t.leave()
        act.done()
        does()
    }
    val ready = !ui.working && ui.picture != null
    // what a step back or forward changed. The number tells two steps with the same name apart
    var said by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(said) {
        delay(1_400)
        said = null
    }
    fun step(name: String?, word: String, does: () -> Unit) {
        does()
        said = name?.let { "$it $word" to (said?.second ?: 0) + 1 }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphAction(Glyph.BACK, "Close the editor", enabled = !ui.working, onClick = act.cancel)
        Spacer(Modifier.weight(1f))
        GlyphAction(Glyph.UNDO, "Undo", enabled = ready && ui.canUndo, onClick = { step(ui.undoes, "undone", act.undo) })
        GlyphAction(Glyph.REDO, "Redo", enabled = ready && ui.canRedo, onClick = { step(ui.redoes, "redone", act.redo) })
        EditMenu(ui, act, ready)
        // the photo it is made from stays as it is
        TextAction(if (ui.working) "Saving" else if (LocalDensity.current.fontScale > 1.5f) "Save" else "Save copy", enabled = ready, tone = Color.Transparent, onClick = act.save)
    }
    val source = ui.source?.picture
    val touch = if (ui.working || ui.picture == null || source == null) null else remember(edit, act, source, ui.whole) { Touching(edit, act, t, source, ui.whole) }
    val cutting = tab == "Crop"
    LaunchedEffect(cutting) { act.whole(cutting) }
    // a moment passes until the photo is there as this tool needs it
    val tool = touch?.takeIf { ui.whole == cutting }?.forTab(tab)
    Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 12.dp).then(if (tab == "Curve") Modifier.pinchesThrough(t) else Modifier), Alignment.Center) {
        if (ui.picture != null) Shown(ui, tab, act, t, cover, tool, if (ui.working) emptyMap() else sliders, mask?.adjust ?: edit.adjust, said?.first, adjust) else Text(ui.problem ?: "Opening the photo", color = Quiet)
        if (ui.picture != null && tab == "Curve") CurveOverPhoto(edit.adjust, channel, ui.histogram, ui.comparing, act.compare, adjust, act.done)
        // nothing lies over the photo but the mask itself. Its sliders have holding the photo to compare
        else if (tool != null && !masking && !cutting) CompareButton(ui.comparing, act.compare, Modifier.align(Alignment.BottomEnd))
        if (ui.picture != null && ui.showsHistogram && tab != "Curve" && !ui.comparing && !(masking && t.maskSection == SHAPE)) Histogram(ui.histogram, ui.channels, Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 6.dp))
        if (ui.busy && ui.picture != null) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(12.dp).size(24.dp).semantics { contentDescription = "Working on the photo" }, color = Bright, strokeWidth = 2.5.dp)
    }
    if (ui.problem != null && ui.picture != null) Text(ui.problem, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(PanelSurface)) {
        // what was opened from a part of Edit has its own way back, and takes the room of the row. So the photo stays where it is
        val withRow = masking || main == "Edit" && tab !in inside
        val row = 46.dp + with(LocalDensity.current) { 17.sp.toDp() }
        // the curve needs no more than a row, as it lies on the photo
        val height = if (tab == "Curve") Modifier.padding(top = 6.dp, bottom = 6.dp) else Modifier.height(if (masking) MASK_PANEL else PANEL + if (withRow) 0.dp else row + 1.dp).padding(top = 10.dp)
        val back = inside[tab]?.let { from -> WayBack(from) { go { section = from } } }
        // the arrow scrolls away with a long panel, so the back button and the button of Edit lead there too
        BackHandler(enabled = back != null && !ui.working) { back?.go?.invoke() }
        val choice = MaskChoice(edit, t, act, touch)
        if (masking) MaskRow(edit, t, act, choice, source)
        if (tab.isNotEmpty()) CompositionLocalProvider(LocalWayBack provides back) {
            Box(Modifier.fillMaxWidth().then(height)) {
                when (tab) {
                    "Presets" -> PresetPanel(ui, t, act)
                    "Masks" -> if (t.maskSection == SHAPE) ShapePanel(edit, t, act, choice) else MaskPanel(edit, t, act, adjust)
                    "Crop" -> CropPanel(edit, ui.taken.cut.shape, t, source, act)
                    "Light" -> LightPanel({ go { section = it } }, edit, t, source, act, adjust)
                    "Color" -> ColorPanel({ go { section = it } }, edit, t, source, act, adjust)
                    "Curve" -> CurvePanel(edit.adjust, channel, { channel = it }, adjust, act.done)
                    "Mixer" -> MixerPanel(edit.adjust, ui.family, act.family, t.dragMix, { t.dragMix = it }, t.mixPart, { t.mixPart = it }, adjust, act.done)
                    "Grading" -> GradingPanel(edit.adjust, t.wheel, { t.wheel = it }, adjust, act.done)
                    "Extras" -> ExtrasPanel(edit.extras, (ui.looks.find { it.id == edit.film }?.glow ?: 0f) > 0f, { act.once(edit.copy(extras = it)) }, { act.change(edit.copy(extras = it), "glow") }, act.done)
                    else -> Column {
                        Pages(pages.map { it.first }, page!!.first, pages.filter { (_, s) -> edit.adjust != edit.adjust.without(s) }.map { it.first }) { t.held = null; act.done(); t.pages[tab] = it }
                        SlidersPanel(sliders, edit.adjust, adjust, act.done, setOf("sharpMasking"), { t.held = it }) {
                            if ("sharpMasking" in sliders && edit.adjust.sharpness > 0f) Hint("Hold Masking to see in white what is sharpened.")
                        }
                    }
                }
            }
        }
        val used = remember(edit, ui.taken) { ui.changed.mapTo(HashSet(), ::sectionOf) }
        if (masking) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
            ButtonRow(maskSections.size) { each ->
                val changed = mask?.used().orEmpty()
                for ((name, glyph) in maskSections) {
                    val on = t.maskSection == name
                    ToolButton(name, glyph, each.height(row), on, name in changed, (mask != null || name == SHAPE) && !ui.working) { go { t.maskSection = name } }
                }
            }
        } else if (withRow) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
            ButtonRow(sections.size + 1) { each ->
                ToolButton("Auto", Glyph.AUTO, each.height(row), false, false, ready && source != null, Role.Button) {
                    go {
                        val (warmth, tint) = autoBalance(source!!)
                        act.once(edit.copy(adjust = autoLight(source, edit.adjust).copy(temperature = warmth, tint = tint)))
                    }
                }
                for ((name, glyph) in sections) {
                    val on = !folded && (inside[section] ?: section) == name
                    ToolButton(name, glyph, each.height(row).folding(on) { go { folded = it } }, on, name in used, !ui.working) {
                        go { if (on && section == name) folded = true else { section = name; folded = false } }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        if (main == "Crop") Task("Crop", edit.cut, { edit.copy(cut = it) }, ui.working, act) { go { main = "" } }
        else if (masking) Task("Masks", edit.masks, { edit.copy(masks = it) }, ui.working, act) { go { main = "" } }
        else ButtonRow(tools.size) { each ->
            for ((name, glyph) in tools) {
                val on = main == name
                val changed = if (name == "Edit") used.any { k -> sections.any { it.first == k } } else if (name == "Masks") edit.masks.isNotEmpty() else name in used
                // with a tool open the words make room for it
                ToolButton(name, glyph, each.folding(on) { go { if (it) main = "" } }, on, changed, !ui.working, words = main.isEmpty()) { if (on && back != null) back.go() else go { main = if (on) "" else name; folded = false } }
            }
        }
    }
}

/** How high the sliders of Edit are. */
private val PANEL = 206.dp

/** Lower, as the row of masks is above it. */
private val MASK_PANEL = 178.dp

/** What TalkBack offers for a tool that is open. */
private fun Modifier.folding(open: Boolean, fold: (Boolean) -> Unit) = semantics { if (open) collapse { fold(true); true } }

/** Buttons side by side over the whole width. Only letters too large for that make the row longer than the screen. */
@Composable
private fun ButtonRow(count: Int, buttons: @Composable (Modifier) -> Unit) = BoxWithConstraints(Modifier.fillMaxWidth()) {
    val each = (maxWidth - 8.dp) / count
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp)) { buttons(Modifier.widthIn(min = each)) }
}

/** Opens a tool, and has a dot when something was changed with it. */
@Composable
private fun ToolButton(name: String, glyph: Glyph, modifier: Modifier, on: Boolean, changed: Boolean, enabled: Boolean, role: Role = Role.Tab, words: Boolean = true, click: () -> Unit) = Box(
    modifier.clip(RoundedCornerShape(14.dp)).then(if (role == Role.Tab) Modifier.selectable(on, enabled = enabled, role = role, onClick = click) else Modifier.clickable(enabled = enabled, role = role, onClick = click))
        .then(if (words) Modifier else Modifier.semantics { contentDescription = name }),
    Alignment.Center,
) {
    Box(contentAlignment = Alignment.TopCenter) {
        val color = if (!enabled) Track else if (on) Bright else Quiet
        if (words) Tool(glyph, name, Modifier.padding(horizontal = 4.dp), color)
        else Box(Modifier.padding(vertical = 5.dp).size(56.dp, 40.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Accent else Color.Transparent), Alignment.Center) { GlyphIcon(glyph, Modifier.size(22.dp), color) }
        // the open one shows itself what was changed, and blue on blue is not seen
        if (changed && (words || !on)) ChangedDot("$name is changed", Modifier.padding(start = 28.dp, top = 6.dp))
        if (words && on) Box(Modifier.matchParentSize(), Alignment.BottomCenter) { Box(Modifier.size(26.dp, 2.dp).clip(CircleShape).background(Accent)) }
    }
}

/** Cutting and masking are tasks of their own: what was done is kept, or left as if nothing had been tried. */
@Composable
private fun <T> Task(name: String, now: T, with: (T) -> PhotoEdit, working: Boolean, act: EditActions, close: () -> Unit) {
    val before = remember { now }
    BackHandler(enabled = !working, onBack = close)
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 1.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        GlyphAction(Glyph.CLOSE, "Leave it as it was", enabled = !working) { if (now != before) act.once(with(before)); close() }
        Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        GlyphAction(Glyph.CHECK, "Done", enabled = !working, onClick = close)
    }
}
