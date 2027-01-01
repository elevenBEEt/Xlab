package com.xlab.camera.ui.edit

import com.xlab.camera.ui.steady
import com.xlab.camera.ui.PanelSurface
import com.xlab.camera.ui.GlyphAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.Canvas
import androidx.activity.compose.BackHandler
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.geometry.isFinite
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.MOST_NOTES
import com.xlab.camera.save.coverOf
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.GlyphIcon
import com.xlab.camera.ui.Ink
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.camera.ui.Track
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
import kotlin.math.roundToInt
import com.xlab.core.render.Placing
import com.xlab.core.edit.isPlain
import com.xlab.core.edit.maskSeen
import com.xlab.core.edit.Looks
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

/** Where a mask is, with nothing open below the photo. */
internal const val SHAPE = "Shape"

/** What can be opened for a mask. They change the photo as those of the whole photo do. */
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

internal fun Adjust.without(section: String) = without(maskSlidersOf(section)).let { if (section == "Color") it.copy(grading = Grading()) else it }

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

/** What a finger does with the chosen part. */
private fun hintFor(p: Piece, t: EditTools) = when (p.kind) {
    PieceKind.BRUSH -> if (t.erase) "Paint over what should not be in it." else "Paint over the photo. Two fingers look closer."
    PieceKind.LINEAR -> "Drag its ends, or the middle to move it."
    PieceKind.RADIAL -> "Drag its edges, the middle to move it, or the arrow to turn it."
    PieceKind.LIGHT -> "Tap something as bright as what you want."
    PieceKind.COLOR -> if (p.v.size < 4) "Tap a color in the photo." else "Tap more colors to add them, up to five."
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
}

/** Changes which masks there are, and chooses the one it is about. What would never fit into the saved photo is not begun. */
internal class MaskChoice(private val edit: PhotoEdit, private val t: EditTools, private val act: EditActions, private val touch: Touching?) {
    val ready get() = touch != null

    fun choose(i: Int?, part: Int = 0, masks: List<Mask> = edit.masks) {
        t.leave()
        act.done()
        t.choose(i, part, masks)
    }

    fun put(i: Int?, masks: List<Mask>, part: Int = 0) {
        choose(i, part, masks)
        act.once(edit.copy(masks = masks))
    }

    fun add(i: Int, masks: List<Mask>, part: Int = 0) {
        t.maskSection = SHAPE
        t.asks = null
        if (edit.copy(masks = masks).textWithin(MOST_STROKES) == null) t.full = true else put(i, masks, part)
    }

    fun new(kind: PieceKind) {
        // the next number that is free
        val n = generateSequence(1) { it + 1 }.first { k -> edit.masks.none { it.name == "Mask $k" } }
        add(edit.masks.size, edit.masks + Mask("Mask $n", listOf((touch ?: return).newPiece(kind, Join.ADD))))
    }

    /** One more part of the chosen mask. */
    fun part(join: Join, kind: PieceKind) {
        val m = t.maskOf(edit) ?: return
        add(t.mask!!, edit.withMask(t.mask, m.copy(pieces = m.pieces + (touch ?: return).newPiece(kind, join))).masks, m.pieces.size)
    }

    fun delete() = put(null, edit.masks.filterIndexed { i, _ -> i != t.mask })

    fun deletePart() {
        val m = t.maskOf(edit) ?: return
        val k = t.pieceOf(m)
        // the first one has nothing before it to take away from
        val left = m.pieces.filterIndexed { i, _ -> i != k }.mapIndexed { i, p -> if (i == 0) p.copy(join = Join.ADD) else p }
        put(t.mask, edit.withMask(t.mask, m.copy(pieces = left)).masks, maxOf(0, k - 1))
    }
}

/** One number of the shape, and what it does. */
private class Knob(val name: String, val short: String, val value: Float, val range: ClosedFloatingPointRange<Float>, val usual: Float, val set: (Float) -> Unit) {
    val shown get() = "${Math.round((if (short == "Size") 4 else 1) * value * 100)}"
}

/**
 * What lies over the photo while a mask is shaped, so it can stay as large as it is. At the right are the masks: a button for a new one, the
 * chosen one with its parts, and the others. At the left is what can be done with the chosen part. A number there opens an upright slider.
 */
@Composable
internal fun BoxScope.MaskStrips(edit: PhotoEdit, t: EditTools, act: EditActions, choice: MaskChoice, source: PackedImage?) {
    val m = t.maskOf(edit)
    val k = m?.let(t::pieceOf) ?: 0
    val p = m?.pieces?.getOrNull(k)
    // the red is there for as long as one of these moves
    val done = { t.finger = false; t.sizing = false; act.done() }
    val knobs = if (m == null || p == null) emptyList() else {
        fun put(to: Piece, key: String) { t.finger = true; act.change(edit.withMask(t.mask, m.withPiece(k, to)), key) }
        fun value(i: Int, v: Float) = put(p.copy(v = p.v.mapIndexed { n, old -> if (n == i) v else old }), "piece.$i")
        fun range(to: LightRange) = put(p.copy(v = to.numbers()), "piece.range")
        when (p.kind) {
            PieceKind.BRUSH -> listOf(
                Knob("Brush size", "Size", t.size, 0.005f..0.25f, 0.06f) { t.sizing = true; t.size = it },
                Knob("Feather", "Feather", t.feather, 0f..1f, 0.5f) { t.feather = it }, Knob("Strength", "Strength", t.flow, 0.05f..1f, 1f) { t.flow = it },
            )
            PieceKind.LINEAR -> emptyList()
            PieceKind.RADIAL -> listOf(Knob("Feather", "Feather", p.v[5], 0f..1f, 0.5f) { value(5, it) })
            PieceKind.LIGHT -> LightRange(p.v).let { r ->
                listOf(
                    Knob("Darkest", "Darkest", r.from, 0f..1f, 0.5f) { range(LightRange(it, maxOf(it, r.to), r.soft)) }, Knob("Brightest", "Brightest", r.to, 0f..1f, 1f) { range(LightRange(minOf(r.from, it), it, r.soft)) },
                    Knob("Feather", "Feather", r.soft, 0.01f..0.5f, 0.12f) { range(r.copy(soft = it)) },
                )
            }
            PieceKind.COLOR -> listOf(Knob("Spread", "Spread", p.v[0], 0f..1f, 0.35f) { value(0, it) })
        }
    }
    val open = knobs.find { it.name == t.knob }
    if (m != null && p != null) Strip(Modifier.align(Alignment.BottomStart), RoundedCornerShape(topEnd = 12.dp, bottomEnd = 12.dp)) {
        for (n in knobs) {
            val now by rememberUpdatedState(n)
            StripButton(n.name, n.short, open === n, Modifier.selectable(open === n, role = Role.Button) { t.knob = if (open === n) null else n.name }.semantics {
                stateDescription = n.shown
                progressBarRangeInfo = ProgressBarRangeInfo(n.value, n.range)
                setProgress { now.set(it.coerceIn(now.range)); done(); true }
            }) { Text(n.shown, style = MaterialTheme.typography.bodyLarge.steady, color = if (n.value == n.usual) Bright else Accent, maxLines = 1) }
        }
        if (p.kind == PieceKind.BRUSH) StripButton("Erase", "Erase", t.erase, Modifier.toggleable(t.erase, role = Role.Switch) { t.erase = it }) { GlyphIcon(Glyph.ERASER, Modifier.size(20.dp)) }
        StripButton("Everything else", "Invert", m.inverted, Modifier.toggleable(m.inverted, role = Role.Switch) { act.once(edit.withMask(t.mask, m.copy(inverted = it))) }) { GlyphIcon(Glyph.INVERT, Modifier.size(20.dp)) }
        val parts = m.pieces.size > 1
        StripButton(if (parts) "Delete part" else "Delete ${m.name}", "Delete", false, Modifier.clickable(role = Role.Button) { if (parts) choice.deletePart() else choice.delete() }) { GlyphIcon(Glyph.DELETE, Modifier.size(20.dp)) }
    }
    if (open != null) Upright(open, Modifier.align(Alignment.BottomStart).padding(start = STRIP + 8.dp, bottom = 8.dp), done)
    Strip(Modifier.align(Alignment.BottomEnd), RoundedCornerShape(topStart = 12.dp, bottomStart = 12.dp), {
        Box(Modifier.padding(horizontal = 5.dp, vertical = 2.dp).size(48.dp).clip(CircleShape).background(if (choice.ready) Accent else Raised).clickable(enabled = choice.ready, role = Role.Button) { t.asks = Asks.NEW }.semantics { contentDescription = "New mask" }, Alignment.Center) {
            GlyphIcon(Glyph.PLUS, Modifier.size(22.dp), if (choice.ready) Bright else Track)
        }
    }) {
        edit.masks.forEachIndexed { i, each ->
            val on = i == t.mask
            Column(if (on) Modifier.clip(RoundedCornerShape(10.dp)).background(Color.Black).padding(vertical = 4.dp) else Modifier, horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).selectable(on, enabled = choice.ready, role = Role.RadioButton) { if (!on) choice.choose(i) }.semantics { contentDescription = each.name; if (!each.shown) stateDescription = "Hidden" }
                        .padding(2.dp).border(1.5.dp, if (on) Bright else Track, RoundedCornerShape(7.dp)),
                    Alignment.Center,
                ) {
                    if (source != null) MaskPreview(each, edit, source, Modifier.fillMaxSize().padding(1.5.dp).clip(RoundedCornerShape(6.dp)).alpha(if (each.shown) 1f else 0.35f))
                    if (!each.shown) GlyphIcon(Glyph.CLOSE, Modifier.size(20.dp))
                }
                if (on && choice.ready) {
                    each.pieces.forEachIndexed { n, piece ->
                        Box(Modifier.size(48.dp, 44.dp).selectable(n == k, role = Role.RadioButton) { choice.choose(i, n) }.semantics { contentDescription = piece.words(n) }, Alignment.Center) {
                            Box(Modifier.size(38.dp).clip(RoundedCornerShape(7.dp)).background(Raised).border(2.dp, if (n == k) Accent else Color.Transparent, RoundedCornerShape(7.dp)), Alignment.Center) { GlyphIcon(piece.kind.glyph, Modifier.size(19.dp)) }
                            // what takes away says so
                            if (n > 0 && piece.join == Join.SUBTRACT) Box(Modifier.align(Alignment.TopEnd).padding(end = 1.dp).size(14.dp).clip(CircleShape).background(Bright), Alignment.Center) { Box(Modifier.size(7.dp, 1.5.dp).background(Ink)) }
                        }
                    }
                    var joining by remember { mutableStateOf(false) }
                    Box {
                        GlyphAction(Glyph.PLUS_MINUS, "Add or take away") { joining = true }
                        DropdownMenu(joining, { joining = false }, containerColor = Raised) {
                            for (a in listOf(Asks.ADD, Asks.TAKE)) DropdownMenuItem({ Text(a.title, style = MaterialTheme.typography.bodyLarge) }, { joining = false; t.asks = a })
                        }
                    }
                    MaskMenu(i, each, edit, t, act, choice)
                }
            }
        }
    }
    Words(edit, t, p, open)
}

/** How wide what lies at the sides of the photo is. */
internal val STRIP = 58.dp

/** Lies at a side of the photo, with [first] always in sight. It takes the touches there, so none of them moves the mask below it. */
@Composable
private fun Strip(modifier: Modifier, shape: RoundedCornerShape, first: @Composable () -> Unit = {}, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.padding(vertical = 8.dp).width(STRIP).clip(shape).background(PanelSurface.copy(alpha = 0.92f)).pointerInput(Unit) {}.padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        first()
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), Arrangement.spacedBy(2.dp), Alignment.CenterHorizontally, content)
    }

/** An icon or a number with a small word below it. */
@Composable
private fun StripButton(description: String, word: String, on: Boolean, modifier: Modifier, icon: @Composable () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(8.dp)).then(modifier).semantics { contentDescription = description }.width(STRIP - 6.dp).heightIn(min = 50.dp).background(if (on) Accent.copy(alpha = 0.35f) else Color.Transparent),
    Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    icon()
    // however large the letters are, the strip stays narrow
    Text(word, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelSmall, fontSize = with(LocalDensity.current) { 10.5.dp.toSp() }, color = Quiet, maxLines = 1)
}

/** A slider that stands beside the strip, so the photo keeps its room. Up is more, two taps set it back. */
@Composable
private fun Upright(knob: Knob, modifier: Modifier, onDone: () -> Unit) {
    val now by rememberUpdatedState(knob)
    val done by rememberUpdatedState(onDone)
    val touching = LocalHapticFeedback.current
    Canvas(
        modifier.size(44.dp, 220.dp).clip(RoundedCornerShape(12.dp)).background(PanelSurface.copy(alpha = 0.95f)).semantics { contentDescription = "${knob.name} slider" }
            .pointerInput(knob.name) { detectTapGestures(onDoubleTap = { now.set(now.usual); done() }) }
            .pointerInput(knob.name) {
                var at = 0f
                detectVerticalDragGestures(onDragStart = { at = now.value }, onDragEnd = { done() }, onDragCancel = { done() }) { touch, dy ->
                    touch.consume()
                    val span = now.range.endInclusive - now.range.start
                    at = (at - dy / (size.height - 40.dp.toPx()) * span).coerceIn(now.range)
                    // the usual one holds on a little, so it is easy to find again
                    val to = if (abs(at - now.usual) < span * 0.012f) now.usual else at
                    if (to == now.usual && now.value != now.usual) touching.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    now.set(to)
                }
            },
    ) {
        val rim = 20.dp.toPx()
        fun y(v: Float) = size.height - rim - (v - knob.range.start) / (knob.range.endInclusive - knob.range.start) * (size.height - 2 * rim)
        drawLine(LINE, Offset(center.x, rim), Offset(center.x, size.height - rim), 1.5.dp.toPx(), StrokeCap.Round)
        drawLine(LINE, Offset(center.x - 5.dp.toPx(), y(knob.usual)), Offset(center.x + 5.dp.toPx(), y(knob.usual)), 1.5.dp.toPx(), StrokeCap.Round)
        drawLine(Bright, Offset(center.x, size.height - rim), Offset(center.x, y(knob.value)), 2.dp.toPx(), StrokeCap.Round)
        drawCircle(PanelSurface, 10.dp.toPx(), Offset(center.x, y(knob.value)))
        drawCircle(Bright, 9.dp.toPx(), Offset(center.x, y(knob.value)), style = Line(2.dp.toPx()))
    }
}

/** What an open slider is at, or what a finger can do now. It goes away by itself. */
@Composable
private fun BoxScope.Words(edit: PhotoEdit, t: EditTools, p: Piece?, open: Knob?) {
    var lasting by remember { mutableStateOf(false) }
    LaunchedEffect(t.mask, t.piece, p?.kind, t.erase) {
        lasting = true
        delay(4_000)
        lasting = false
    }
    // a color says nothing until one was tapped
    val waits = p == null || p.kind == PieceKind.COLOR && p.v.size < 4
    val text = when {
        t.full -> "This photo has no room for more brush strokes or masks."
        open != null -> "${open.name} ${open.shown}"
        t.finger || !lasting && !waits -> null
        p != null -> hintFor(p, t)
        edit.masks.isEmpty() -> "Tap + to choose a part of the photo."
        else -> "Tap a mask to change it."
    } ?: return
    Text(
        text, Modifier.align(Alignment.TopCenter).padding(horizontal = STRIP + 6.dp, vertical = 8.dp).clip(RoundedCornerShape(18.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 7.dp),
        style = MaterialTheme.typography.bodyMedium.steady, textAlign = TextAlign.Center,
    )
}

/** Asks what the new mask or the new part should be. It lies over everything until one is chosen. */
@Composable
internal fun BoxScope.KindSheet(t: EditTools, choice: MaskChoice) {
    val asks = t.asks ?: return
    BackHandler { t.asks = null }
    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.5f)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Choose nothing") { t.asks = null })
    Column(
        Modifier.align(Alignment.BottomCenter).drawBehind { drawRect(PanelSurface, size = size.copy(height = size.height + 80.dp.toPx())) }.fillMaxWidth().pointerInput(Unit) {}.verticalScroll(rememberScrollState()).padding(horizontal = EDGE, vertical = 16.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        Text(asks.title, Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.titleMedium)
        for (kind in PieceKind.entries) Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(Raised).clickable(role = Role.Button) { asks.join.let { if (it == null) choice.new(kind) else choice.part(it, kind) } }.heightIn(min = 52.dp).padding(horizontal = 16.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
        ) {
            GlyphIcon(kind.glyph, Modifier.size(21.dp))
            Text(kind.label.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A part as one would say it: "Gradient", "without Circle". */
private fun Piece.words(at: Int): String {
    val name = if (inverted) "all but ${kind.label}" else kind.label
    return if (at == 0) name.replaceFirstChar { it.uppercase() } else when (join) { Join.ADD -> "and $name"; Join.SUBTRACT -> "without $name"; Join.INTERSECT -> "only in $name" }
}

/** Everything else that can be done with a mask. */
@Composable
private fun MaskMenu(i: Int, m: Mask, edit: PhotoEdit, t: EditTools, act: EditActions, choice: MaskChoice) {
    var naming by remember { mutableStateOf(false) }
    var thick by remember { mutableStateOf(false) }
    fun copied(inverted: Boolean) {
        val name = (generateSequence(2) { it + 1 }.map { " copy $it" }.let { sequenceOf(" copy") + it }).map { m.name.take(30 - it.length) + it }.first { n -> edit.masks.none { it.name == n } }
        choice.add(i + 1, edit.masks.take(i + 1) + m.copy(name = name, inverted = inverted) + edit.masks.drop(i + 1))
    }
    fun moved(to: Int) {
        choice.put(to, edit.masks.toMutableList().apply { add(to, removeAt(i)) })
    }
    val k = t.pieceOf(m)
    MoreMenu("More about ${m.name}", buildList {
        if (m.pieces.getOrNull(k)?.kind == PieceKind.BRUSH) {
            add((if (t.auto) "Paint on every color" else "Stay on one color") to { t.auto = !t.auto })
            add("Most the brush paints" to { thick = true })
        }
        add(Asks.ONLY.title to { t.asks = Asks.ONLY })
        // with one part it is the same as the button that inverts the mask
        if (m.pieces.size > 1) add((if (m.pieces[k].inverted) "This part as it was" else "Everything but this part") to { act.once(edit.withMask(i, m.withPiece(k, m.pieces[k].copy(inverted = !m.pieces[k].inverted)))) })
        add((if (t.cover) "Show the red only while shaping" else "Always show it in red") to { t.cover = !t.cover })
        add("Rename" to { naming = true })
        add("Duplicate" to { copied(m.inverted) })
        add("Duplicate for everything else" to { copied(!m.inverted) })
        add((if (m.shown) "Hide" else "Show again") to { act.once(edit.withMask(i, m.copy(shown = !m.shown))) })
        if (i > 0) add("Move forward" to { moved(i - 1) })
        if (i < edit.masks.size - 1) add("Move back" to { moved(i + 1) })
        add("Delete the mask" to { choice.delete() })
    })
    if (naming) TypeDialog("Name of the mask", m.name, KeyboardType.Text, "Save", { naming = false }) { name ->
        naming = false
        if (name.isNotBlank()) act.once(edit.withMask(i, m.copy(name = name.trim())))
    }
    if (thick) NumberDialog("Most the brush paints", t.density, 0.05f..1f, 100f, { thick = false }) { t.density = it }
}

/** Brightness that is full [from] here [to] there, and how far it fades beyond. What is saved are the four places where that begins and ends. */
internal data class LightRange(val from: Float, val to: Float, val soft: Float) {
    constructor(v: List<Float>) : this(v[1], v[2], maxOf(v[1] - v[0], v[3] - v[2]))
    fun numbers() = listOf(from - soft, from, to, to + soft)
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

/** The red that shows what a mask covers: while it is shaped and a moment after, or until the mask changes something. */
@Composable
internal fun maskCover(ui: EditUi, t: EditTools): Cover? {
    val m = t.maskOf(ui.edit)
    var lingers by remember { mutableStateOf(false) }
    // also after a button changed where it is, and when another one is chosen
    LaunchedEffect(t.finger, t.mask, m?.pieces, m?.inverted) {
        lingers = true
        if (t.finger) return@LaunchedEffect
        delay(900)
        lingers = false
    }
    val wanted = m != null && t.maskSection == SHAPE && !ui.comparing && (t.cover || t.finger || lingers || m.adjust == Adjust())
    val asked by rememberUpdatedState(if (wanted) Asked(m, listOf(t.mask, ui.edit.masks.size), ui.edit.cut, ui.edit.extras) else null)
    var made by remember { mutableStateOf<Pair<Asked, Cover>?>(null) }
    val source = ui.source
    val timer = ui.timer
    // at once, as the red may be made before an effect would run
    if (timer != null) remember(timer, asked) { asked?.also { timer.wanted(Layer.RED, it, ui.edit) } }
    val covers = remember(source) { Covers() }
    // one after the other, and only the newest, as a finger is faster than this
    LaunchedEffect(source, timer) {
        if (source == null) return@LaunchedEffect
        snapshotFlow { asked }.conflate().collect { a ->
            // the small one moves with the handles, and this one comes once the finger rests
            if (a != null && a.mask.isPlain) {
                delay(RESTS)
                if (asked != a) return@collect
            }
            made = if (a == null) null else a to withContext(Dispatchers.Default) {
                val covered = timer.part("the red, what it covers") { maskPicture(a.mask, source.picture, covers) }
                Cover(timer.part("the red, its picture") { coverOf(covered, source.picture.width, source.picture.height, PhotoEdit(cut = a.cut, extras = a.extras), RED, MOST_RED) }).also { timer?.made(Layer.RED, it, a) }
            }
        }
    }
    val now = asked
    val fine = made?.takeIf { it.first == now }
    // circles and gradients need nothing of the photo but its shape, and so few places that they are there in the same frame as their handles
    val plain = now?.takeIf { it.mask.isPlain }
    val looks = remember(source, plain?.cut, plain?.extras?.border) { if (source == null || plain == null) null else looksFor(plain.cut, plain.extras.border, source.picture) }
    val quick = remember(now, looks, timer) {
        if (plain == null || looks == null || fine != null) null else timer.part("the red, a small one") { smallRed(plain.mask, looks) }.also { timer?.made(Layer.RED, it, plain) }
    }
    if (fine != null) return fine.second
    if (quick != null) return quick
    // the last one stays while the next is made, but never that of another mask
    return made?.takeIf { wanted && it.first.at == listOf(t.mask, ui.edit.masks.size) }?.second
}

internal fun looksFor(cut: Edit, border: String, source: PackedImage): Looks {
    val placing = Placing(cut, source.width, source.height, border)
    val (w, h) = placing.size
    val less = SMALL_RED / maxOf(w, h)
    return Looks(placing, source.width, source.height, maxOf(2, (w * less).roundToInt()), maxOf(2, (h * less).roundToInt()))
}

internal fun smallRed(mask: Mask, at: Looks): Cover {
    val covered = maskSeen(mask, at)
    return Cover(Bitmap.createBitmap(IntArray(covered.size) { ((covered[it].toInt() and 255) * MOST_RED).toInt() shl 24 or RED }, at.across, at.down, Bitmap.Config.ARGB_8888))
}

private const val RED = 0xff3b30
private const val MOST_RED = 0.5f

/** The longer side of the red that is made while a finger moves. */
private const val SMALL_RED = 240f

/** How long a finger has to rest until the fine one is made. */
private const val RESTS = 120L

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
    val m = t.maskOf(edit)?.takeIf { t.maskSection == SHAPE } ?: return null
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
        if (t.sizing) drawCircle(Bright, t.size * placing.scale * seen.long / seen.zoom, center, style = Line(2.dp.toPx()))
    }
}

private const val FARTHEST = 20f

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
            val far = view(place).away(at, shape) > near
            // anywhere else on the photo takes hold of the whole shape, and beside the photo nothing does by accident
            if (far && (at.x !in 0f..1f || at.y !in 0f..1f)) false else {
                t.grab = Grab(if (far) "all" else what, at, v, rest = near * 8 / 30)
                t.finger = true
                true
            }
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
        // A strong perspective can put a place nowhere, or endlessly far away. How far is that is told in the size of the whole photo, as
        // on a small part of it an honest one lies many parts away
        holds = { zoom -> handles(zoom).map { view(it.second) }.filter { it.isFinite && it.away(Offset(0.5f, 0.5f), shape) * minOf(1f, shape) < FARTHEST * placing.scale } },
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
