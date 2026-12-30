package com.xlab.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import com.xlab.camera.save.coverOf
import com.xlab.core.edit.Dial
import com.xlab.core.edit.Share
import com.xlab.core.edit.Worked
import com.xlab.core.edit.autoBalance
import com.xlab.core.edit.autoLight
import com.xlab.core.edit.changed
import com.xlab.core.edit.effectSliders
import com.xlab.core.edit.focusOf
import com.xlab.core.edit.geometrySliders
import com.xlab.core.edit.gradingSliders
import com.xlab.core.edit.grainSliders
import com.xlab.core.edit.maskPicture
import com.xlab.core.edit.noiseSliders
import com.xlab.core.edit.regionSliders
import com.xlab.core.edit.sharpSliders
import com.xlab.core.edit.taking
import com.xlab.core.edit.vignetteSliders
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import com.xlab.camera.save.CloseUp
import com.xlab.core.render.Part
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Preset
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.lightSliders
import com.xlab.core.look.Look
import com.xlab.core.render.Extras
import com.xlab.core.settings.Keys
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
    /** The part someone looks at closely, sharper than [picture]. */
    val close: CloseUp? = null,
    /** Like [histogram], for red, green and blue. */
    val channels: List<List<Float>> = emptyList(),
    /** A small copy of the original, where colors are looked up. */
    val source: PackedImage? = null,
    /** The edit a photo has as the camera made it, and the one it was opened with. */
    val taken: PhotoEdit = PhotoEdit(),
    val opened: PhotoEdit = PhotoEdit(),
    /** Films someone marked. */
    val favourites: Set<String> = emptySet(),
    /** Something was copied from a photo, and another photo was edited before this one. */
    val canPaste: Boolean = false,
    val canRepeat: Boolean = false,
    /** What the next step back or forward is called. */
    val undoes: String? = null,
    val redoes: String? = null,
    val showsHistogram: Boolean = false,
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
    val keepPreset: (name: String, shares: Set<Share>, group: String) -> Unit = { _, _, _ -> },
    val deletePreset: (Preset) -> Unit = {},
    val changePreset: (Preset) -> Unit = {},
    /** To the left with -1, to the right with 1. */
    val movePreset: (Preset, Int) -> Unit = { _, _ -> },
    val favouriteFilm: (String, Boolean) -> Unit = { _, _ -> },
    val hideFilm: (String) -> Unit = {},
    val copy: (Set<Share>) -> Unit = {},
    val paste: () -> Unit = {},
    /** What was done to the photo before this one. */
    val repeat: () -> Unit = {},
    val histogram: (Boolean) -> Unit = {},
    val save: () -> Unit = {},
) {
    /** A change that is a step of its own, called [name]. */
    fun once(edit: PhotoEdit, name: String = "Change") {
        done()
        change(edit, name)
        done()
    }
}

private val tools = listOf(
    "Presets" to Glyph.FILM, "Crop" to Glyph.CROP, "Light" to Glyph.LIGHT, "Color" to Glyph.COLOR, "Curve" to Glyph.CURVE, "Mixer" to Glyph.MIXER, "Grading" to Glyph.GRADING,
    "Effects" to Glyph.EFFECTS, "Detail" to Glyph.DETAIL, "Masks" to Glyph.MASKS, "Retouch" to Glyph.RETOUCH, "Blur" to Glyph.BLUR, "Extras" to Glyph.EXTRAS,
)

/** What belongs to each tool. The dot over its icon says that something of it is changed. */
private fun sharesOf(tool: String): Set<Share> = when (tool) {
    "Presets" -> setOf(Share.FILM)
    "Crop" -> setOf(Share.CUT)
    "Light" -> setOf(Share.LIGHT)
    "Color" -> setOf(Share.COLOR)
    "Curve" -> setOf(Share.CURVE)
    "Mixer" -> setOf(Share.MIXER)
    "Grading" -> setOf(Share.GRADING)
    "Effects" -> setOf(Share.EFFECTS)
    "Detail" -> setOf(Share.DETAIL)
    "Masks" -> setOf(Share.MASKS)
    "Retouch" -> setOf(Share.RETOUCH)
    "Blur" -> setOf(Share.BLUR)
    else -> setOf(Share.EXTRAS)
}

/** The sliders a swipe over the photo can move. */
private fun slidersOf(tool: String): Map<String, Dial<Adjust>> = when (tool) {
    "Light" -> lightSliders
    "Color" -> colorSliders
    "Effects" -> effectSliders + vignetteSliders + grainSliders
    "Detail" -> sharpSliders + noiseSliders
    else -> emptyMap()
}

private val names = (lightSliders + colorSliders + effectSliders + vignetteSliders + grainSliders + sharpSliders + noiseSliders + regionSliders + gradingSliders).mapValues { it.value.label } +
    geometrySliders.mapValues { it.value.label } + mapOf("angle" to "Straighten", "move" to "Framing", "glow" to "Film glow", "strength" to "Strength", "blur" to "Blur", "grey" to "Black & white")

/** How a step is called for the one who takes it back. */
internal fun stepName(key: String): String = names[key] ?: when (key.substringBefore(".")) {
    "mask", "piece" -> "Mask"
    "patch", "source" -> "Retouching"
    "blur", "focus" -> "Lens blur"
    "curve", "region" -> "Curve"
    "mixer", "greys" -> "Mixer"
    "wheel", "wheels" -> "Grading"
    "preset" -> "Preset"
    else -> key
}

/** Makes a new photo from the original of another one. */
@Composable
fun EditPhoto(ui: EditUi, act: EditActions) = Column(Modifier.fillMaxSize()) {
    var tab by rememberSaveable { mutableStateOf("Presets") }
    val t = remember { EditTools() }
    var said by remember { mutableStateOf<String?>(null) }
    var copying by remember { mutableStateOf(false) }
    val edit = ui.edit
    fun adjust(to: Adjust, key: String) {
        if (key in slidersOf(tab)) t.active[tab] = key
        act.change(edit.copy(adjust = to), key)
    }
    val ready = !ui.working && ui.picture != null
    LaunchedEffect(said) {
        delay(1_400)
        said = null
    }
    // what was chosen can be gone after a step back
    if (t.mask?.let { it >= edit.masks.size } == true) t.mask = null
    if (t.patch?.let { it >= edit.patches.size } == true) t.patch = null
    fun step(name: String?, word: String, does: () -> Unit) {
        does()
        said = name?.let { "${stepName(it)} $word" }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        TextAction("Cancel", enabled = !ui.working, tone = Color.Transparent, onClick = act.cancel)
        Row {
            GlyphAction(Glyph.UNDO, "Undo", enabled = ready && ui.canUndo) { step(ui.undoes, "undone", act.undo) }
            GlyphAction(Glyph.REDO, "Redo", enabled = ready && ui.canRedo) { step(ui.redoes, "again", act.redo) }
            if (ready) MoreMenu("More", buildList {
                add("Copy settings" to { copying = true })
                if (ui.canPaste) add("Paste settings" to act.paste)
                if (ui.canRepeat) add("Same as last photo" to act.repeat)
                add((if (ui.showsHistogram) "Hide histogram" else "Show histogram") to { act.histogram(!ui.showsHistogram) })
                val adjusted = edit.taking(PhotoEdit(), setOf(Share.LIGHT, Share.COLOR))
                if (adjusted != edit) add("Reset light and color" to { act.once(adjusted, "Reset light and color") })
                t.mask?.let { k -> edit.masks.getOrNull(k)?.let { m -> if (tab == "Masks" && m.adjust != Adjust()) add("Reset this mask" to { act.once(edit.copy(masks = edit.masks.mapIndexed { i, old -> if (i == k) m.copy(adjust = Adjust()) else old }), "Reset mask") }) } }
                if (edit != ui.opened) add("Back to how it opened" to { act.once(ui.opened, "Reset") })
                if (edit != ui.taken && ui.taken != ui.opened) add("Back to how it was taken" to { act.once(ui.taken, "Reset") })
            }) else Spacer(Modifier.width(48.dp))
        }
        // the photo it is made from stays as it is
        TextAction(if (ui.working) "Saving" else if (LocalDensity.current.fontScale > 1.3f) "Save" else "Save copy", enabled = ready, tone = Color.Transparent, onClick = act.save)
    }
    val touching = remember(edit.cut, edit, act, ui.source, ui.family, ui.extrasKey) { Touching(edit, act, t, ui.source, ui.family) }
    val tool = if (ui.working || ui.picture == null) null else touching.forTab(tab)
    val cover = coverFor(ui, tab, t)
    Box(Modifier.weight(1f).fillMaxWidth().padding(bottom = 12.dp), Alignment.Center) {
        if (ui.picture != null) Shown(ui, tab, act, t, tool, cover, said, ::adjust) else Text(ui.problem ?: "Opening the photo", color = Quiet)
        if (ui.picture != null && tab == "Curve") CurveOverPhoto(edit.adjust, t.channel, listOf(ui.histogram) + ui.channels, ui.comparing, act.compare, ::adjust, act.done)
        else if (tool != null) CompareButton(ui.comparing, act.compare, Modifier.align(Alignment.BottomEnd))
        if (ui.picture != null && ui.showsHistogram && tab != "Curve" && !ui.comparing) Histogram(ui.histogram, ui.channels, Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 6.dp))
        if (ui.busy && ui.picture != null) CircularProgressIndicator(Modifier.align(Alignment.TopEnd).padding(12.dp).size(24.dp).semantics { contentDescription = "Working on the photo" }, color = Bright, strokeWidth = 2.5.dp)
    }
    if (ui.problem != null && ui.picture != null) Text(ui.problem, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(PanelSurface)) {
        // one height for all, so the picture stays where it is. Only the curve needs no more than a row, as it lies on the photo.
        Box(Modifier.fillMaxWidth().then(if (tab == "Curve") Modifier.padding(bottom = 6.dp) else Modifier.height(250.dp)).padding(top = if (tab == "Curve") 6.dp else 10.dp)) {
            when (tab) {
                "Presets" -> PresetPanel(ui, act)
                "Light" -> Panel {
                    PanelRow {
                        TextAction("Auto", enabled = ui.source != null) { act.once(edit.copy(adjust = autoLight(ui.source!!, edit.adjust)), "Auto light") }
                        TextAction("Reset", enabled = lightSliders.values.any { it.get(edit.adjust) != 0f }) { act.once(edit.taking(PhotoEdit(), setOf(Share.LIGHT)), "Reset light") }
                    }
                    Dials(lightSliders, edit.adjust, ::adjust, act.done) { key, on -> t.held = key.takeIf { on && it in setOf("exposure", "whites", "blacks") } }
                }
                "Color" -> Panel {
                    PanelRow {
                        ChoicePill("As shot", edit.adjust.temperature == 0f && edit.adjust.tint == 0f) { act.once(edit.copy(adjust = edit.adjust.copy(temperature = 0f, tint = 0f)), "White balance") }
                        TextAction("Auto", enabled = ui.source != null) { autoBalance(ui.source!!).let { (w, g) -> act.once(edit.copy(adjust = edit.adjust.copy(temperature = w, tint = g)), "White balance") } }
                        ChoicePill("Pick grey", t.pickGrey) { t.pickGrey = !t.pickGrey }
                        TextAction("Reset", enabled = colorSliders.values.any { it.get(edit.adjust) != 0f }) { act.once(edit.taking(PhotoEdit(), setOf(Share.COLOR)), "Reset color") }
                    }
                    if (t.pickGrey) Hint("Tap something in the photo that is really grey or white.")
                    Dials(colorSliders, edit.adjust, ::adjust, act.done)
                }
                "Curve" -> CurvePanel(edit.adjust, t.channel, { t.channel = it }, ::adjust, act.done)
                "Mixer" -> MixerPanel(edit.adjust, ui.family, act.family, t.dragMix, { t.dragMix = it }, t.mixPart, { t.mixPart = it }, ::adjust, act.done)
                "Grading" -> GradingPanel(edit.adjust, t.wheel, { t.wheel = it }, ::adjust, act.done)
                "Effects" -> Panel { Dials(effectSliders + vignetteSliders + grainSliders, edit.adjust, ::adjust, act.done) }
                "Detail" -> Panel {
                    Dials(sharpSliders + noiseSliders, edit.adjust, ::adjust, act.done) { key, on -> t.held = key.takeIf { on && it == "sharpMasking" } }
                    if (edit.adjust.sharpness > 0f) Hint("Hold Masking to see in white what is sharpened.")
                }
                "Masks" -> MaskPanel(edit, t, act)
                "Retouch" -> RetouchPanel(edit, t, ui.source, act)
                "Blur" -> BlurPanel(edit, t, act)
                "Crop" -> CropPanel(edit, t, ui.source, act)
                else -> ExtrasPanel(edit.extras, (ui.looks.find { it.id == edit.film }?.glow ?: 0f) > 0f, { act.once(edit.copy(extras = it), "Extras") }, { act.change(edit.copy(extras = it), "glow") }, act.done)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Hairline))
        val changed = remember(edit, ui.taken) { edit.changed(ui.taken) }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp)) {
            for ((name, glyph) in tools) {
                val on = name == tab
                Column(
                    Modifier.widthIn(min = 62.dp).clip(RoundedCornerShape(14.dp)).selectable(on, enabled = !ui.working, role = Role.Tab) { t.tool(); t.pickGrey = false; t.crop = CropTouch.FRAME; tab = name }.padding(horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        Tool(glyph, name, color = if (on) Bright else Quiet)
                        if (sharesOf(name).any { it in changed }) Box(Modifier.align(Alignment.TopEnd).offset(x = 2.dp, y = 7.dp).size(6.dp).clip(CircleShape).background(Accent))
                    }
                    Box(Modifier.size(26.dp, 2.dp).clip(CircleShape).background(if (on) Accent else Color.Transparent))
                }
            }
        }
    }
    if (copying) CopyDialog(edit.changed(ui.taken), { copying = false }) { copying = false; act.copy(it) }
}

/** Where the touch layer has to be made anew: the border moves the photo. */
private val EditUi.extrasKey get() = edit.extras.border

@Composable
private fun CopyDialog(there: Set<Share>, close: () -> Unit, copy: (Set<Share>) -> Unit) {
    // what belongs to a place in this photo rarely fits another one
    var chosen by remember { mutableStateOf(there - setOf(Share.CUT, Share.MASKS, Share.RETOUCH, Share.BLUR)) }
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text("Copy settings") },
        text = { if (there.isEmpty()) Text("Nothing is changed about this photo yet.", color = Quiet) else Column(Modifier.verticalScroll(rememberScrollState())) { ShareList(there, chosen) { chosen = it } } },
        confirmButton = { TextAction("Copy", enabled = chosen.isNotEmpty()) { copy(chosen) } },
        dismissButton = { TextAction("Cancel", tone = Color.Transparent, onClick = close) },
    )
}

/** What lies over the photo: the place of a mask, what is out of focus, lost light, or the edges that are sharpened. */
private class Cover(val picture: Bitmap, val onBlack: Boolean = false)

@Composable
private fun coverFor(ui: EditUi, tab: String, t: EditTools): Cover? {
    val edit = ui.edit
    val mask = t.mask?.let { edit.masks.getOrNull(it) }?.takeIf { tab == "Masks" && t.page == "Shape" && t.cover }
    val focus = edit.blur.takeIf { tab == "Blur" && t.focusCover && it.amount > 0f }
    val asked: Any? = when {
        ui.comparing -> null
        t.held == "sharpMasking" -> listOf("edges", edit.adjust.detail)
        t.held != null -> listOf("lost", ui.picture)
        mask != null -> listOf(mask.pieces, mask.inverted, t.coverColor, t.coverMost)
        focus != null -> focus
        else -> null
    }
    val made by produceState<Pair<Any, Cover>?>(null, asked, edit.cut, ui.source) {
        val from = ui.source
        if (asked == null || from == null) { value = null; return@produceState }
        value = withContext(Dispatchers.Default) {
            asked to when {
                t.held == "sharpMasking" -> Worked(from).edges(edit).let { e -> Cover(coverOf(ByteArray(e.data.size) { (e.data[it] and 1023 shr 2).toByte() }, e.width, e.height, edit, 0xffffff, 1f), true) }
                t.held != null -> Cover(lost(ui.picture!!))
                mask != null -> Cover(coverOf(maskPicture(mask, from), from.width, from.height, edit, coverColors[t.coverColor].toArgb(), t.coverMost))
                else -> focusOf(focus!!, from).let { f -> Cover(coverOf(ByteArray(f.v.size) { (f.v[it] * 255f).toInt().coerceIn(0, 255).toByte() }, f.width, f.height, edit, 0x3F8CFF, 0.7f)) }
            }
        }
    }
    return made?.takeIf { asked != null }?.second
}

/** Red where light is lost to white, blue where it is lost to black. */
private fun lost(picture: Bitmap): Bitmap {
    val pixels = IntArray(picture.width * picture.height)
    picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
    for (i in pixels.indices) {
        val v = pixels[i]
        val r = v shr 16 and 255
        val g = v shr 8 and 255
        val b = v and 255
        pixels[i] = if (maxOf(r, g, b) >= 254) 0xffff3b30.toInt() else if (maxOf(r, g, b) <= 1) 0xff3f8cff.toInt() else 0
    }
    return Bitmap.createBitmap(pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888)
}

@Composable
private fun Histogram(all: List<Float>, colors: List<List<Float>>, modifier: Modifier) = Canvas(
    modifier.size(104.dp, 56.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.5f)).semantics { contentDescription = "Histogram" },
) {
    fun shape(v: List<Float>, color: Color) = drawPath(Path().apply {
        moveTo(0f, size.height)
        v.forEachIndexed { i, y -> for (x in listOf(i, i + 1)) lineTo(x * size.width / v.size, size.height * (1f - 0.94f * y)) }
        lineTo(size.width, size.height)
        close()
    }, color, blendMode = BlendMode.Screen)
    if (colors.size == 3) colors.forEachIndexed { k, v -> shape(v, listOf(Color(0xFFB03028), Color(0xFF2C8A45), Color(0xFF2F5FC4))[k]) } else shape(all, Color(0xFF9A9A9A))
}

/** How the photo lies on the screen: [scale] times as large as it fits, and [offset] from the middle. */
private data class Closer(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /** After fingers around [at], from the middle, moved by [pan] and spread by [factor]. What is between them stays there. */
    fun moved(pan: Offset, factor: Float, at: Offset, photo: Size, area: Size): Closer {
        val to = (scale * factor).coerceIn(1f, MOST_CLOSE)
        val next = at + pan - (at - offset) * (to / scale)
        // no further than the edges of the photo
        val x = maxOf(0f, (photo.width * to - area.width) / 2)
        val y = maxOf(0f, (photo.height * to - area.height) / 2)
        return Closer(to, Offset(next.x.coerceIn(-x, x), next.y.coerceIn(-y, y)))
    }

    /** A place of the area, from the middle, as parts of the photo's width and height. */
    fun place(at: Offset, photo: Size) = ((at - offset) / scale).let { Offset(it.x / photo.width + 0.5f, it.y / photo.height + 0.5f) }

    fun part(photo: Size, area: Size): Part? {
        if (scale == 1f) return null
        val from = place(Offset(-area.width / 2, -area.height / 2), photo)
        val to = place(Offset(area.width / 2, area.height / 2), photo)
        return Part(from.x.coerceIn(0f, 1f), from.y.coerceIn(0f, 1f), to.x.coerceIn(0f, 1f), to.y.coerceIn(0f, 1f))
    }
}

private const val MOST_CLOSE = 8f

private fun IntSize.middle() = Offset(width / 2f, height / 2f)

/** The largest of this shape that fits into the area. */
private fun IntSize.fitted(shape: Float) = if (width > height * shape) Size(height * shape, height.toFloat()) else Size(width.toFloat(), width / shape)

@Composable
private fun Shown(ui: EditUi, tab: String, act: EditActions, t: EditTools, tool: PhotoTool?, cover: Cover?, said: String?, adjust: (Adjust, String) -> Unit) {
    val picture = ui.picture ?: return
    val does by rememberUpdatedState(act)
    val cutting = tab == "Crop" && !ui.working && tool == null
    val touches = tool != null
    val now by rememberUpdatedState(tool)
    val edit by rememberUpdatedState(ui.edit)
    val change by rememberUpdatedState(adjust)
    val sliders = if (ui.working) emptyMap() else slidersOf(tab)
    var swiping by remember { mutableStateOf(false) }
    val picking = tab == "Mixer" && !ui.working
    // it changes a little while a finger is down, and that must not end the touch
    val shape by rememberUpdatedState(picture.width.toFloat() / picture.height)
    var hint by remember { mutableStateOf(true) }
    var closer by remember { mutableStateOf(Closer()) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    val comparing by rememberUpdatedState(ui.comparing)
    LaunchedEffect(Unit) {
        delay(3_000)
        hint = false
    }
    // whoever cuts has to see all of it
    LaunchedEffect(tab == "Crop") { if (tab == "Crop") closer = Closer() }
    LaunchedEffect(closer, area, shape, ui.working) {
        val photo = area.fitted(shape)
        // the area can have become larger or smaller with another tool
        val fits = if (area == IntSize.Zero) closer else closer.moved(Offset.Zero, 1f, Offset.Zero, photo, area.toSize())
        closer = fits
        // saving needs the memory for itself
        does.closer(if (area == IntSize.Zero || ui.working) null else fits.part(photo, area.toSize()))
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { area = it }
            .pointerInput(cutting, touches) {
                if (!touches) return@pointerInput
                // one finger is for the tool, two look closer
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val photo = size.fitted(shape)
                    val near = 30.dp.toPx() / (photo.width * closer.scale)
                    fun place(at: Offset) = closer.place(at - size.middle(), photo)
                    val from = place(down.position)
                    var mine = from.x in -0.02f..1.02f && from.y in -0.02f..1.02f && now?.down?.invoke(from, closer.scale, near) == true
                    var several = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        if (event.changes.count { it.pressed } > 1) several = true
                        if (several) {
                            if (mine) now?.cancel?.invoke()
                            mine = false
                            closer = closer.moved(event.calculatePan(), event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it.isSpecified }?.minus(size.middle()) ?: Offset.Zero, photo, size.toSize())
                        } else if (mine) event.changes.firstOrNull { it.id == down.id }?.let { if (it.positionChanged()) now?.move?.invoke(place(it.position)) }
                        event.changes.forEach { it.consume() }
                    }
                    if (mine) now?.up?.invoke()
                }
            }
            .pointerInput(cutting, touches, sliders.keys) {
                if (cutting || touches) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var moving = false
                    var swipe: Dial<Adjust>? = null
                    var at = 0f
                    var way = Offset.Zero
                    do {
                        val event = awaitPointerEvent()
                        val several = event.changes.count { it.pressed } > 1
                        val pan = event.calculatePan()
                        way += pan
                        // a finger that rests to compare is never quite still
                        if (several || way.getDistance() > viewConfiguration.touchSlop && closer.scale > 1f && !comparing) moving = true
                        if (several) swipe = null
                        if (!moving && !comparing && sliders.isNotEmpty() && (swipe != null || way.getDistance() > 1.5f * viewConfiguration.touchSlop)) {
                            val there = sliders.filterValues { it.needed(edit.adjust) }.keys.toList()
                            val key = t.active[tab]?.takeIf { it in there } ?: there.first()
                            if (swipe == null) {
                                if (abs(way.x) >= abs(way.y)) {
                                    swipe = sliders.getValue(key)
                                    at = swipe.get(edit.adjust)
                                    swiping = true
                                    t.active[tab] = key
                                } else if (abs(way.y) > 34.dp.toPx()) {
                                    // up and down goes to another slider
                                    t.active[tab] = there[(there.indexOf(key) + if (way.y > 0) 1 else -1).coerceIn(there.indices)]
                                    swiping = true
                                    way = Offset.Zero
                                }
                            } else {
                                val span = swipe.range.endInclusive - swipe.range.start
                                at = (at + pan.x / size.width * span * 0.7f).coerceIn(swipe.range)
                                change(swipe.set(edit.adjust, if (abs(at - swipe.usual) < span * 0.01f) swipe.usual else at), key)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                        if (moving && event.changes.none { it.isConsumed }) {
                            closer = closer.moved(pan, event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it.isSpecified }?.minus(size.middle()) ?: Offset.Zero, size.fitted(shape), size.toSize())
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                    if (swiping) does.done()
                    swiping = false
                }
            }
            .pointerInput(cutting, touches, picking) {
                if (touches) return@pointerInput
                // asked for with each touch, as another tool can leave the photo more room or less
                fun photo() = size.fitted(shape)
                if (!cutting) {
                    detectTapGestures(
                        onLongPress = { hint = false; does.compare(true) },
                        onPress = { tryAwaitRelease(); does.compare(false) },
                        onDoubleTap = { closer = if (closer.scale > 1f) Closer() else closer.moved(Offset.Zero, 3f, it - size.middle(), photo(), size.toSize()) },
                        onTap = { tap -> closer.place(tap - size.middle(), photo()).let { if (picking && it.x in 0f..1f && it.y in 0f..1f) does.pick(it) } },
                    )
                    return@pointerInput
                }
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pan = event.calculatePan()
                        val spread = event.calculateZoom()
                        if (pan != Offset.Zero || spread != 1f) does.move(pan.x / photo().width, pan.y / photo().height, spread)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                    does.done()
                }
            },
        Alignment.Center,
    ) {
        Box(Modifier.aspectRatio(shape)) {
            Image(
                picture.asImageBitmap(), "The photo as it will be saved",
                Modifier.fillMaxSize().graphicsLayer { scaleX = closer.scale; scaleY = closer.scale; translationX = closer.offset.x; translationY = closer.offset.y }.drawWithContent {
                    drawContent()
                    if (cover?.onBlack == true) drawRect(Color.Black)
                    if (closer.scale > 1f) ui.close?.let {
                        val from = Offset(it.part.left * size.width, it.part.top * size.height)
                        // drawn in its own place, as whole pixels of the screen would be a step too coarse here
                        withTransform({
                            translate(from.x, from.y)
                            scale((it.part.right - it.part.left) * size.width / it.bitmap.width, (it.part.bottom - it.part.top) * size.height / it.bitmap.height, Offset.Zero)
                        }) { drawImage(it.bitmap.asImageBitmap(), filterQuality = FilterQuality.Medium, dstSize = IntSize(it.bitmap.width, it.bitmap.height)) }
                    }
                    cover?.let { drawImage(it.picture.asImageBitmap(), dstSize = IntSize(size.width.toInt() + 1, size.height.toInt() + 1)) }
                    if (cutting) for (k in 1..2) {
                        val line = Color.White.copy(alpha = 0.5f)
                        drawLine(line, Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height), 1.dp.toPx())
                        drawLine(line, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1.dp.toPx())
                    }
                    if (picking && !ui.comparing) ui.touched?.let {
                        val at = Offset(it.x * size.width, it.y * size.height)
                        // as large on the screen however close the photo is
                        drawCircle(familyColor(ui.family), 10.dp.toPx() / closer.scale, at)
                        drawCircle(Color.White, 14.dp.toPx() / closer.scale, at, style = Stroke(2.dp.toPx() / closer.scale))
                    }
                }.semantics {
                    customActions = listOf(CustomAccessibilityAction(if (ui.comparing) "Show it as it will be" else "Show it as it was") { does.compare(!ui.comparing); true }) +
                        if (cutting) emptyList() else listOf(CustomAccessibilityAction(if (closer.scale > 1f) "Show all of it" else "Look closer") {
                            closer = if (closer.scale > 1f) Closer() else closer.moved(Offset.Zero, 3f, Offset.Zero, area.fitted(shape), area.toSize())
                            true
                        })
                },
            )
        }
        if (tool != null && !ui.comparing) Canvas(Modifier.aspectRatio(shape)) { tool.draw(this, Seen(size.width, size.height, closer.scale, closer.offset)) }
        val swiped = if (swiping) sliders[t.active[tab]] else null
        if (swiped != null) Text(
            "${swiped.label}  ${swiped.shown(swiped.get(ui.edit.adjust))}",
            Modifier.align(Alignment.TopCenter).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge.steady, maxLines = 1,
        )
        val word = if (ui.comparing) "As it was" else said ?: if (hint && !cutting && !touches && tab != "Curve" && closer.scale == 1f) "Hold to compare" else null
        if (word != null) Box(Modifier.aspectRatio(shape), if (tab == "Curve") Alignment.TopCenter else Alignment.BottomCenter) {
            Text(
                // may be wider than a narrow photo
                word, Modifier.wrapContentWidth(unbounded = true).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 1,
            )
        }
    }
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
