package com.xlab.camera.ui.edit

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Line
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.MOST_NOTES
import com.xlab.camera.save.coverOf
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.GlyphAction
import com.xlab.camera.ui.GlyphIcon
import com.xlab.camera.ui.Ink
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.camera.ui.steady
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Covers
import com.xlab.core.edit.Grading
import com.xlab.core.edit.Join
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.edit.Shade
import com.xlab.core.edit.Slider
import com.xlab.core.edit.Spot
import com.xlab.core.edit.Stroke
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.effectSliders
import com.xlab.core.edit.hueSlider
import com.xlab.core.edit.lightSliders
import com.xlab.core.edit.maskPicture
import com.xlab.core.edit.maskSliders
import com.xlab.core.edit.onPhoto
import com.xlab.core.edit.textWithin
import com.xlab.core.edit.thinned
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.render.half
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

/** Leaves room for what sliders add to the notes later. */
private const val MOST_STROKES = MOST_NOTES - 2_000

/** The parts of a mask that change the photo, as those of the whole photo. */
internal val maskSections = listOf("Light" to Glyph.LIGHT, "Color" to Glyph.COLOR, "Effects" to Glyph.EFFECTS, "Detail" to Glyph.DETAIL)

internal fun maskSlidersOf(section: String): Map<String, Slider> = when (section) {
    "Light" -> lightSliders
    "Color" -> colorSliders + hueSlider
    "Effects" -> effectSliders
    "Detail" -> maskSliders.filterKeys { it == "sharpness" || it == "noise" }
    else -> emptyMap()
}

/** Which of [maskSections] change something. */
internal fun Mask.used(): Set<String> = maskSections.map { it.first }.filterTo(HashSet()) { adjust != adjust.without(it) }

private fun Adjust.without(section: String) = without(maskSlidersOf(section)).let { if (section == "Color") it.copy(grading = Grading()) else it }

/** The chosen mask, unless a step back took it away. */
internal fun EditTools.maskOf(edit: PhotoEdit): Mask? = mask?.let { edit.masks.getOrNull(it) }

/** The chosen part of it. */
internal fun EditTools.pieceOf(m: Mask): Int = piece.coerceIn(0, maxOf(0, m.pieces.size - 1))

internal fun PhotoEdit.withMask(at: Int?, m: Mask) = copy(masks = masks.mapIndexed { i, old -> if (i == at) m else old })
private fun Mask.withPiece(at: Int, p: Piece) = copy(pieces = pieces.mapIndexed { i, old -> if (i == at) p else old })

private val PieceKind.glyph get() = when (this) {
    PieceKind.BRUSH -> Glyph.BRUSH
    PieceKind.LINEAR -> Glyph.LINEAR
    PieceKind.RADIAL -> Glyph.RADIAL
    PieceKind.LIGHT -> Glyph.LIGHT
    PieceKind.COLOR -> Glyph.COLOR
}

/** What a finger does with the chosen part, in a line under the photo. */
internal fun maskHint(edit: PhotoEdit, t: EditTools): String {
    if (t.full) return "This photo has no room for more brush strokes or masks."
    val m = t.maskOf(edit) ?: return if (edit.masks.isEmpty()) "A mask changes only a part of the photo. Tap the plus to add one." else "Tap a mask to change it, or the plus to add one."
    val p = m.pieces.getOrNull(t.pieceOf(m)) ?: return "Add a part to this mask."
    return when (p.kind) {
        PieceKind.BRUSH -> if (t.erase) "Paint over what should not be in it." else "Paint over the photo. Two fingers look closer."
        PieceKind.LINEAR -> "Drag its ends, or the middle to move it."
        PieceKind.RADIAL -> "Drag its edges, the middle to move it, or the arrow to turn it."
        PieceKind.LIGHT -> "Tap something as bright as what you want."
        PieceKind.COLOR -> if (p.v.size < 4) "Tap a color in the photo." else "Tap more colors to add them, up to five."
    }
}

/** How a mask changes the photo. */
@Composable
internal fun MaskPanel(edit: PhotoEdit, t: EditTools, act: EditActions, adjust: (Adjust, String) -> Unit) = Panel {
    val m = t.maskOf(edit) ?: return@Panel
    val at = t.mask
    if (t.maskSection == "Light") AdjustRow("Amount", m.amount, 0f..1f, "${Math.round(m.amount * 100)}", 1f, act.done) { act.change(edit.withMask(at, m.copy(amount = it)), "mask.$at.amount") }
    Dials(maskSlidersOf(t.maskSection), m.adjust, adjust, act.done)
    if (t.maskSection == "Color") {
        val s = m.adjust.grading.all
        fun shade(to: Shade) = adjust(m.adjust.copy(grading = m.adjust.grading.copy(all = to)), "tone")
        AdjustRow("Tone", s.saturation, 0f..1f, "${Math.round(s.saturation * 100)}", onDone = act.done) { shade(s.copy(saturation = it)) }
        if (s.saturation > 0f) AdjustRow("Tone color", s.hue, 0f..360f, "${Math.round(s.hue)}°", onDone = act.done, unit = 1f, track = List(7) { Color.hsv(it * 60f % 360f, 0.7f, 0.9f) }) { shade(s.copy(hue = it)) }
    }
    val plain = m.adjust.without(t.maskSection)
    PanelRow { TextAction("Reset", enabled = m.adjust != plain) { act.once(edit.withMask(at, m.copy(adjust = plain))) } }
}

/** The masks at the right edge of the photo: a plus, a small picture of each, and under the chosen one what it is made of. */
@Composable
internal fun MaskStrip(edit: PhotoEdit, t: EditTools, touch: Touching, act: EditActions, modifier: Modifier = Modifier) = Column(
    modifier.padding(end = 8.dp).clip(RoundedCornerShape(16.dp)).background(Raised.copy(alpha = 0.8f)).verticalScroll(rememberScrollState()).padding(4.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
) {
    val choose = { i: Int?, piece: Int, masks: List<Mask> ->
        t.leave()
        act.done()
        t.choose(i, piece, masks)
        t.parts = true
    }
    // what would never fit into the saved photo is not begun
    val add = { i: Int, piece: Int, masks: List<Mask> ->
        val to = edit.copy(masks = masks)
        if (to.textWithin(MOST_STROKES) == null) { t.maskSection = ""; t.full = true } else { choose(i, piece, masks); act.once(to) }
    }
    KindMenu(Glyph.PLUS, "New mask", listOf(null)) { _, kind ->
        // the next number that is free
        val n = generateSequence(1) { it + 1 }.first { k -> edit.masks.none { it.name == "Mask $k" } }
        t.maskSection = ""
        add(edit.masks.size, 0, edit.masks + Mask("Mask $n", listOf(touch.newPiece(kind, Join.ADD))))
    }
    edit.masks.forEachIndexed { i, m ->
        val on = i == t.mask
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Raised).border(2.dp, if (on) Accent else Color.Transparent, RoundedCornerShape(12.dp))
                .selectable(on, role = Role.RadioButton) { if (on) t.parts = !t.parts else choose(i, 0, edit.masks) }
                .semantics { contentDescription = m.name; stateDescription = if (!m.shown) "Hidden" else if (on && t.parts) "Its parts are shown" else "" }, Alignment.Center,
        ) {
            MaskPreview(m, edit, touch.source, Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)).alpha(if (m.shown) 1f else 0.35f))
            if (!m.shown) GlyphIcon(Glyph.CLOSE, Modifier.size(20.dp))
        }
        if (on) {
            if (t.parts) m.pieces.forEachIndexed { k, p ->
                val chosen = k == t.pieceOf(m)
                Box(
                    Modifier.size(48.dp, 40.dp).clip(RoundedCornerShape(10.dp)).background(if (chosen) Accent.copy(alpha = 0.35f) else Color.Transparent)
                        .selectable(chosen, role = Role.RadioButton) { choose(i, k, edit.masks); t.maskSection = "" }
                        .semantics { contentDescription = "Part ${k + 1}, ${p.kind.label}" + when (p.join) { Join.ADD -> ""; Join.SUBTRACT -> ", taken away"; Join.INTERSECT -> ", only where both are" } }, Alignment.Center,
                ) {
                    GlyphIcon(p.kind.glyph, Modifier.size(20.dp))
                    if (p.join != Join.ADD) Text(if (p.join == Join.SUBTRACT) "−" else "∩", Modifier.align(Alignment.TopEnd).padding(end = 5.dp).clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge)
                }
            }
            KindMenu(Glyph.PLUS_MINUS, "Add or take away", Join.entries) { join, kind ->
                t.maskSection = ""
                add(i, m.pieces.size, edit.withMask(i, m.copy(pieces = m.pieces + touch.newPiece(kind, join!!))).masks)
            }
            MaskMenu(i, m, edit, t, act, add) { at, masks -> choose(at, 0, masks); act.once(edit.copy(masks = masks)) }
        }
    }
}

private val Join.words get() = when (this) { Join.ADD -> "Add to the mask"; Join.SUBTRACT -> "Take away from it"; Join.INTERSECT -> "Keep only where both are" }

/** Asks how a new part is joined, where there is a choice, and then what it is. */
@Composable
private fun KindMenu(glyph: Glyph, description: String, joins: List<Join?>, choose: (Join?, PieceKind) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var join by remember { mutableStateOf<Join?>(null) }
    Box {
        GlyphAction(glyph, description) { join = null; open = true }
        DropdownMenu(open, { open = false }, containerColor = Raised) {
            if (join == null && joins.size > 1) for (j in joins.filterNotNull()) KindRow(j.words, null) { join = j }
            else for (kind in PieceKind.entries) KindRow(kind.label, kind.glyph) { open = false; choose(join, kind) }
        }
    }
}

@Composable
private fun KindRow(name: String, glyph: Glyph?, does: () -> Unit) =
    DropdownMenuItem({ Text(name, style = MaterialTheme.typography.bodyLarge) }, does, leadingIcon = glyph?.let { { GlyphIcon(it, Modifier.size(20.dp)) } })

/** Everything else that can be done with a mask. */
@Composable
private fun MaskMenu(i: Int, m: Mask, edit: PhotoEdit, t: EditTools, act: EditActions, add: (Int, Int, List<Mask>) -> Unit, put: (Int?, List<Mask>) -> Unit) {
    var naming by remember { mutableStateOf(false) }
    var thick by remember { mutableStateOf(false) }
    fun copied(inverted: Boolean) {
        val name = (generateSequence(2) { it + 1 }.map { " copy $it" }.let { sequenceOf(" copy") + it }).map { m.name.take(30 - it.length) + it }.first { n -> edit.masks.none { it.name == n } }
        add(i + 1, 0, edit.masks.take(i + 1) + m.copy(name = name, inverted = inverted) + edit.masks.drop(i + 1))
    }
    fun moved(to: Int) {
        put(to, edit.masks.toMutableList().apply { add(to, removeAt(i)) })
    }
    MoreMenu("More about ${m.name}", buildList {
        if (m.pieces.getOrNull(t.pieceOf(m))?.kind == PieceKind.BRUSH) {
            add((if (t.auto) "Paint on every color" else "Stay on one color") to { t.auto = !t.auto })
            add("Density of the brush" to { thick = true })
        }
        add((if (t.cover) "Show the red only while shaping" else "Always show it in red") to { t.cover = !t.cover })
        add("Rename" to { naming = true })
        add("Duplicate" to { copied(m.inverted) })
        add("Duplicate and invert" to { copied(!m.inverted) })
        add((if (m.inverted) "Invert it back" else "Invert all of it") to { act.once(edit.withMask(i, m.copy(inverted = !m.inverted))) })
        add((if (m.shown) "Hide" else "Show again") to { act.once(edit.withMask(i, m.copy(shown = !m.shown))) })
        if (i > 0) add("Move up" to { moved(i - 1) })
        if (i < edit.masks.size - 1) add("Move down" to { moved(i + 1) })
        add("Delete the mask" to { put(null, edit.masks.filterIndexed { k, _ -> k != i }) })
    })
    if (naming) TypeDialog("Name of the mask", m.name, KeyboardType.Text, "Save", { naming = false }) { name ->
        naming = false
        if (name.isNotBlank()) act.once(edit.withMask(i, m.copy(name = name.trim())))
    }
    if (thick) NumberDialog("Density", t.density, 0.05f..1f, 100f, { thick = false }) { t.density = it }
}

/** What belongs to the chosen part, at the left edge of the photo. Numbers change by dragging up or down on them. */
@Composable
internal fun PartStrip(edit: PhotoEdit, t: EditTools, act: EditActions, modifier: Modifier = Modifier) {
    val m = t.maskOf(edit) ?: return
    val k = t.pieceOf(m)
    val p = m.pieces.getOrNull(k) ?: return
    fun put(to: Piece) = edit.withMask(t.mask, m.withPiece(k, to))
    fun value(i: Int, v: Float) = act.change(put(p.copy(v = p.v.mapIndexed { n, old -> if (n == i) v else old })), "piece.$i")
    Column(modifier.padding(start = 8.dp).clip(RoundedCornerShape(16.dp)).background(Raised.copy(alpha = 0.8f)).verticalScroll(rememberScrollState()).padding(4.dp), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally) {
        when (p.kind) {
            PieceKind.BRUSH -> {
                EdgeDial("Size", t.size, 0.005f..0.25f, 0.06f, t, 400f) { t.size = it }
                EdgeDial("Feather", t.feather, 0f..1f, 0.5f, t) { t.feather = it }
                EdgeDial("Flow", t.flow, 0.05f..1f, 1f, t) { t.flow = it }
                Switch(Glyph.ERASER, "Eraser", t.erase) { t.erase = !t.erase }
            }
            PieceKind.LINEAR -> Unit
            PieceKind.RADIAL -> EdgeDial("Feather", p.v[5], 0f..1f, 0.5f, t, done = act.done) { value(5, it) }
            PieceKind.LIGHT -> {
                val r = LightRange(p.v)
                fun range(to: LightRange) = act.change(put(p.copy(v = to.numbers())), "piece.range")
                EdgeDial("From", r.from, 0f..1f, 0.5f, t, done = act.done) { range(LightRange(it, maxOf(it, r.to), r.soft)) }
                EdgeDial("To", r.to, 0f..1f, 1f, t, done = act.done) { range(LightRange(minOf(r.from, it), it, r.soft)) }
                EdgeDial("Feather", r.soft, 0.01f..0.5f, 0.12f, t, done = act.done) { range(r.copy(soft = it)) }
            }
            PieceKind.COLOR -> EdgeDial("Range", p.v[0], 0f..1f, 0.35f, t, done = act.done) { value(0, it) }
        }
        Switch(Glyph.INVERT, "Invert this part", p.inverted) { act.once(put(p.copy(inverted = !p.inverted))) }
        GlyphAction(Glyph.DELETE, "Delete this part", size = 20.dp) {
            act.done()
            if (m.pieces.size > 1) {
                // the first one has nothing before it to take away from
                val left = m.pieces.filterIndexed { i, _ -> i != k }.mapIndexed { i, p -> if (i == 0) p.copy(join = Join.ADD) else p }
                val to = edit.withMask(t.mask, m.copy(pieces = left))
                t.choose(t.mask, maxOf(0, k - 1), to.masks)
                act.once(to)
            } else {
                // nothing would be left of it
                val left = edit.masks.filterIndexed { i, _ -> i != t.mask }
                t.choose(null, 0, left)
                act.once(edit.copy(masks = left))
            }
        }
    }
}

/** Brightness that is full [from] here [to] there, and how far it fades beyond. What is saved are the four places where that begins and ends. */
internal data class LightRange(val from: Float, val to: Float, val soft: Float) {
    constructor(v: List<Float>) : this(v[1], v[2], maxOf(v[1] - v[0], v[3] - v[2]))
    fun numbers() = listOf(from - soft, from, to, to + soft)
}

@Composable
private fun Switch(glyph: Glyph, name: String, on: Boolean, click: () -> Unit) = Box(
    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Accent else Color.Transparent).toggleable(on, role = Role.Switch) { click() }.semantics { contentDescription = name }, Alignment.Center,
) { GlyphIcon(glyph, Modifier.size(20.dp)) }

/** A number that grows when a finger drags up on it. A tap asks for another one, and two set it back. */
@Composable
private fun EdgeDial(name: String, value: Float, range: ClosedFloatingPointRange<Float>, usual: Float, t: EditTools, unit: Float = 100f, done: () -> Unit = {}, change: (Float) -> Unit) {
    val now by rememberUpdatedState(value)
    val set by rememberUpdatedState(change)
    val end by rememberUpdatedState(done)
    var typing by remember { mutableStateOf(false) }
    fun shown(v: Float) = "${Math.round(v * unit)}"
    fun reset() { end(); set(usual); end() }
    Column(
        Modifier.widthIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).pointerInput(range.start, range.endInclusive) { detectTapGestures(onDoubleTap = { reset() }) { typing = true } }
            .pointerInput(range.start, range.endInclusive) {
                var at = 0f
                fun over() { t.telling = null; t.finger = false; end() }
                detectVerticalDragGestures(onDragStart = { at = now; t.finger = true }, onDragEnd = ::over, onDragCancel = ::over) { touch, dy ->
                    touch.consume()
                    at = (at - dy / 220.dp.toPx() * (range.endInclusive - range.start)).coerceIn(range.start, range.endInclusive)
                    set(at)
                    t.telling = name to shown(at)
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = name
                stateDescription = shown(value)
                progressBarRangeInfo = ProgressBarRangeInfo(value, range)
                setProgress { set(it.coerceIn(range.start, range.endInclusive)); end(); true }
                customActions = listOf(CustomAccessibilityAction("Set back") { reset(); true }, CustomAccessibilityAction("Type a number") { typing = true; true })
            }.padding(vertical = 5.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(shown(value), style = MaterialTheme.typography.labelLarge.steady, color = if (value == usual) Bright else Accent, maxLines = 1)
        Text(name, style = MaterialTheme.typography.labelSmall, color = Bright.copy(alpha = 0.8f), maxLines = 1)
    }
    if (typing) NumberDialog(name, value, range, unit, { typing = false }) { end(); set(it); end() }
}

/** What a mask covers, in white on black. */
@Composable
private fun MaskPreview(m: Mask, edit: PhotoEdit, source: PackedImage, modifier: Modifier) {
    val made by produceState<Bitmap?>(null, m.pieces, m.inverted, edit.cut, source) {
        value = withContext(Dispatchers.Default) {
            var small = source
            while (maxOf(small.width, small.height) > 200) small = small.half()
            coverOf(maskPicture(m, small), small.width, small.height, edit.copy(extras = Extras()), 0xffffff, 1f)
        }
    }
    Box(modifier.background(Color.Black)) { made?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
}

/** The red that shows what a mask covers: while a finger shapes it and a moment after, or until the mask changes something. */
@Composable
internal fun maskCover(ui: EditUi, t: EditTools): Cover? {
    val m = t.maskOf(ui.edit)
    var lingers by remember { mutableStateOf(false) }
    LaunchedEffect(t.finger) {
        if (!t.finger) delay(900)
        lingers = t.finger
    }
    val wanted = m != null && t.maskSection.isEmpty() && !ui.comparing && (t.cover || t.finger || lingers || m.adjust == Adjust())
    val asked by rememberUpdatedState(if (wanted) Asked(m, listOf(t.mask, ui.edit.masks.size), ui.edit.cut, ui.edit.extras) else null)
    var made by remember { mutableStateOf<Pair<Asked, Cover>?>(null) }
    val source = ui.source
    val covers = remember(source) { Covers() }
    // one after the other, and only the newest, as a finger is faster than this
    LaunchedEffect(source) {
        if (source == null) return@LaunchedEffect
        snapshotFlow { asked }.conflate().collect { a ->
            made = if (a == null) null else a to withContext(Dispatchers.Default) {
                Cover(coverOf(maskPicture(a.mask, source.picture, covers), source.picture.width, source.picture.height, PhotoEdit(cut = a.cut, extras = a.extras), 0xff3b30, 0.5f))
            }
        }
    }
    // the last one stays while the next is made, but never that of another mask
    return made?.takeIf { wanted && it.first.at == listOf(t.mask, ui.edit.masks.size) }?.second
}

private class Asked private constructor(val mask: Mask, val at: List<Int?>, val cut: Edit, val extras: Extras, private val key: Any) {
    // what it changes does not matter for what it covers
    constructor(mask: Mask, at: List<Int?>, cut: Edit, extras: Extras) : this(mask, at, cut, extras, listOf(at, mask.pieces, mask.inverted, cut, extras.border))
    override fun equals(other: Any?) = other is Asked && other.key == key
    override fun hashCode() = key.hashCode()
}

/** A new part, where it can be seen however the photo is cut. */
internal fun Touching.newPiece(kind: PieceKind, join: Join): Piece {
    val middle = original(Offset(0.5f, 0.5f))
    return Piece(kind, when (kind) {
        PieceKind.BRUSH -> emptyList()
        PieceKind.LINEAR -> listOf(original(Offset(0.5f, 0.25f)), original(Offset(0.5f, 0.6f))).flatMap { listOf(it.x, it.y) }
        PieceKind.RADIAL -> listOf(middle.x, middle.y, 0.2f, 0.2f, 0f, 0.5f)
        PieceKind.LIGHT -> LightRange(0.5f, 1f, 0.12f).numbers()
        PieceKind.COLOR -> listOf(0.35f)
    }, join = join)
}

internal fun Touching.maskTouch(): PhotoTool? {
    val m = t.maskOf(edit)?.takeIf { t.maskSection.isEmpty() } ?: return null
    val k = t.pieceOf(m)
    val p = m.pieces.getOrNull(k) ?: return null
    fun with(to: Piece) = edit.withMask(t.mask, m.withPiece(k, to))
    return when (p.kind) {
        PieceKind.BRUSH -> brush { points, size ->
            val e = with(p.copy(strokes = p.strokes + Stroke(points, size, t.feather, t.flow, t.density, t.erase, t.auto).onPhoto().thinned()))
            t.full = e.textWithin(MOST_STROKES) == null
            if (!t.full) act.once(e)
        }
        PieceKind.LINEAR -> shaped(p.v, false) { act.change(with(p.copy(v = it)), "piece") }
        PieceKind.RADIAL -> shaped(p.v, true) { act.change(with(p.copy(v = it)), "piece") }
        PieceKind.LIGHT -> tapped { c ->
            val l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
            act.once(with(p.copy(v = LightRange((l - 0.08f).coerceAtLeast(0f), (l + 0.08f).coerceAtMost(1f), LightRange(p.v).soft).numbers())))
        }
        // the first number says how far a color may be off
        PieceKind.COLOR -> tapped { c -> act.once(with(p.copy(v = p.v.take(1) + (p.v.drop(1).chunked(3).takeLast(4) + listOf(c.toList())).flatten()))) }
    }
}

/** Takes the color of the original where the finger is lifted, as the first of two that look closer means none. */
private fun Touching.tapped(take: (FloatArray) -> Unit) = PhotoTool({ at, _, _ -> t.path = listOf(at); t.finger = true; true }, { t.path = listOf(it) }, {
    val at = t.path.lastOrNull()
    t.path = emptyList()
    t.finger = false
    if (at != null) take(source.sampleAt(original(at)))
}, { t.path = emptyList(); t.finger = false }, listOf("Use the middle of the photo" to { take(source.sampleAt(original(Offset(0.5f, 0.5f)))) }))

/** Draws a stroke. The brush is as large on the screen however close the photo is. */
private fun Touching.brush(finish: (points: List<Spot>, size: Float) -> Unit): PhotoTool {
    fun over() { t.path = emptyList(); t.grab = null; t.finger = false }
    return PhotoTool(
        { at, zoom, _ -> t.grab = Grab("brush", at, listOf(t.size / zoom)); t.path = listOf(at); t.finger = true; true },
        { at -> if (t.grab?.what == "brush") t.path += at },
        {
            val real = t.grab?.v?.firstOrNull()
            val points = t.path.map(::original)
            over()
            if (real != null && points.isNotEmpty()) finish(points, real)
        },
        ::over,
        listOf("Paint the middle of the photo" to { finish(listOf(original(Offset(0.5f, 0.5f))), t.size) }),
    ) { seen ->
        t.grab?.v?.firstOrNull()?.let { outline(t.path.map(seen::at), if (t.erase) Color.Black else Color(0xFFFF3B30), maxOf(2f, 2 * it * placing.scale * seen.long), 0.45f) }
        // how large it is, while someone changes that
        if (t.telling?.first == "Size") drawCircle(Bright, t.size * placing.scale * seen.long / seen.zoom, center, style = Line(2.dp.toPx()))
    }
}

private fun Offset.away(b: Offset, shape: Float) = hypot(x - b.x, (y - b.y) / shape)

/** Handles of a gradient or an ellipse. */
private fun Touching.shaped(v: List<Float>, round: Boolean, set: (List<Float>) -> Unit): PhotoTool {
    val long = maxOf(w, h).toFloat()
    val turn = if (round) Math.toRadians(v[4].toDouble()) else 0.0
    fun edge(a: Double, r: Float) = Spot(v[0] + (cos(a) * r * long / w).toFloat(), v[1] + (sin(a) * r * long / h).toFloat())
    // the arrow lies outside of the edge, however close the photo is
    fun handles(zoom: Float): List<Pair<String, Spot>> = if (round) listOf(
        "wide" to edge(turn, v[2]), "wide" to edge(turn + PI, v[2]), "high" to edge(turn + PI / 2, v[3]), "high" to edge(turn - PI / 2, v[3]),
        "turn" to edge(turn + PI / 4, maxOf(v[2], v[3]) + 0.08f / zoom), "all" to Spot(v[0], v[1]),
    ) else listOf("from" to Spot(v[0], v[1]), "to" to Spot(v[2], v[3]), "all" to Spot((v[0] + v[2]) / 2, (v[1] + v[3]) / 2))
    fun shifted(dx: Float, dy: Float) = v.mapIndexed { i, old -> if (i > 1 && round || i > 3) old else (old + if (i % 2 == 0) dx else dy).coerceIn(-1f, 2f) }
    // as it is seen, however the photo is turned
    fun moved(dx: Float, dy: Float): List<Float> {
        val middle = handles(1f).last().second
        val to = original(view(middle) + Offset(dx, dy))
        return shifted(to.x - middle.x, to.y - middle.y)
    }
    fun larger(by: Float) = if (round) v.mapIndexed { i, old -> if (i == 2 || i == 3) (old * by).coerceIn(0.01f, 2f) else old }
    else ((v[0] + v[2]) / 2 to (v[1] + v[3]) / 2).let { (x, y) -> v.mapIndexed { i, old -> (if (i % 2 == 0) x else y).let { it + (old - it) * by } } }
    fun turned(): List<Float> = if (round) v.mapIndexed { i, old -> if (i == 4) (old + 15f) % 360f else old } else {
        val cx = (v[0] + v[2]) / 2 * w
        val cy = (v[1] + v[3]) / 2 * h
        val a = Math.toRadians(15.0)
        listOf(0, 2).flatMap { i -> val x = v[i] * w - cx; val y = v[i + 1] * h - cy; listOf(((cx + x * cos(a) - y * sin(a)) / w).toFloat(), ((cy + x * sin(a) + y * cos(a)) / h).toFloat()) }
    }
    fun over() { t.grab = null; t.finger = false; act.done() }
    fun step(name: String, to: () -> List<Float>) = name to { act.done(); set(to()); act.done() }
    return PhotoTool(
        { at, zoom, near ->
            // 8 of the 30 dp that a finger can be off. One that only rests moves nothing. The tool is made anew with each picture, the grip is not
            val (what, place) = handles(zoom).minBy { view(it.second).away(at, shape) }
            // anywhere else on the photo takes hold of the whole shape
            t.grab = Grab(if (view(place).away(at, shape) > near) "all" else what, at, v, rest = near * 8 / 30)
            t.finger = true
            true
        },
        { at ->
            t.grab?.let { g ->
                if (g.at.away(at, shape) < g.rest && v == g.v) return@let
                val from = original(g.at)
                val to = original(at)
                val dx = to.x - from.x
                val dy = to.y - from.y
                val o = g.v.toMutableList()
                fun angle(p: Spot) = atan2((p.y - g.v[1]) * h, (p.x - g.v[0]) * w).toDouble()
                when (g.what) {
                    "all" -> { o[0] += dx; o[1] += dy; if (!round) { o[2] += dx; o[3] += dy } }
                    "from" -> { o[0] += dx; o[1] += dy }
                    "to" -> { o[2] += dx; o[3] += dy }
                    "turn" -> o[4] = ((g.v[4] + Math.toDegrees(angle(to) - angle(from)).toFloat()) % 360f + 360f) % 360f
                    else -> {
                        val x = (to.x - g.v[0]) * w / long
                        val y = (to.y - g.v[1]) * h / long
                        val a = Math.toRadians(g.v[4].toDouble())
                        // only along its own direction, so it never turns by accident
                        val i = if (g.what == "wide") 2 else 3
                        o[i] = abs(if (i == 2) x * cos(a) + y * sin(a) else y * cos(a) - x * sin(a)).toFloat().coerceIn(0.01f, 2f)
                    }
                }
                if (!round && hypot(o[2] - o[0], o[3] - o[1]) < 0.02f) return@let
                for (i in if (round) 0..1 else 0..3) o[i] = o[i].coerceIn(-1f, 2f)
                set(o)
            }
        },
        ::over, { t.grab?.let { set(it.v) }; over() },
        listOf(
            step("Move it left") { moved(-0.05f, 0f) }, step("Move it right") { moved(0.05f, 0f) }, step("Move it up") { moved(0f, -0.05f) }, step("Move it down") { moved(0f, 0.05f) },
            step("Make it larger") { larger(1.2f) }, step("Make it smaller") { larger(1 / 1.2f) }, step("Turn it") { turned() },
        ),
    ) { seen ->
        fun at(s: Spot) = seen.at(view(s))
        val dots = handles(seen.zoom)
        if (round) for (r in listOf(1f, 1f - v[5])) {
            val ring = Path().apply {
                for (k in 0..72) {
                    val a = k * 2 * PI / 72
                    val x = cos(a) * v[2] * r
                    val y = sin(a) * v[3] * r
                    at(Spot(v[0] + ((x * cos(turn) - y * sin(turn)) * long / w).toFloat(), v[1] + ((x * sin(turn) + y * cos(turn)) * long / h).toFloat())).let { if (k == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) }
                }
            }
            val dash = if (r < 1f) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())) else null
            drawPath(ring, Color.Black.copy(alpha = 0.45f), style = Line(4.dp.toPx(), pathEffect = dash))
            drawPath(ring, Bright, style = Line(2.dp.toPx(), pathEffect = dash))
        } else {
            val a = at(dots[0].second)
            val b = at(dots[1].second)
            val d = (b - a).let { val l = maxOf(1f, it.getDistance()); Offset(-it.y / l, it.x / l) } * seen.long
            edged(a - d, a + d)
            edged((a + b) / 2f - d, (a + b) / 2f + d, dashed = true)
            edged(b - d, b + d)
        }
        for ((what, s) in dots) {
            knob(at(s), if (what == "all") Accent else Bright, if (what == "turn") 11f else 8f)
            if (what == "turn") translate(at(s).x - 8.dp.toPx(), at(s).y - 8.dp.toPx()) { turnArrow(16.dp.toPx()) }
        }
    }
}

private fun DrawScope.turnArrow(side: Float) {
    val line = Line(side / 9, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawArc(Ink, -50f, 280f, false, Offset(side * 0.2f, side * 0.2f), Size(side * 0.6f, side * 0.6f), style = line)
    drawPath(Path().apply { moveTo(side * 0.7f, side * 0.08f); lineTo(side * 0.72f, side * 0.3f); lineTo(side * 0.5f, side * 0.33f) }, Ink, style = line)
}

private fun DrawScope.outline(points: List<Offset>, color: Color, wide: Float, alpha: Float) {
    if (points.isEmpty()) return
    val path = Path().apply {
        points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
        if (points.size == 1) lineTo(points[0].x + 0.1f, points[0].y)
    }
    drawPath(path, color.copy(alpha = alpha), style = Line(wide, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
