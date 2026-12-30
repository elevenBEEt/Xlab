package com.xlab.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Blur
import com.xlab.core.edit.Bokeh
import com.xlab.core.edit.Join
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PatchKind
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.edit.Shade
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.effectSliders
import com.xlab.core.edit.geometrySliders
import com.xlab.core.edit.hueSlider
import com.xlab.core.edit.lightSliders
import com.xlab.core.edit.maskSliders
import com.xlab.core.edit.shapes
import com.xlab.core.edit.sourceFor
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Upright
import com.xlab.core.render.guidesIn
import com.xlab.core.render.straightened
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
internal fun Hint(text: String) = Text(text, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium)

/** More about one thing, behind three dots. */
@Composable
internal fun MoreMenu(description: String, items: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        GlyphAction(Glyph.MORE, description) { open = true }
        DropdownMenu(open, { open = false }, containerColor = Raised) {
            for ((name, does) in items) DropdownMenuItem({ Text(name, style = MaterialTheme.typography.bodyLarge) }, onClick = { open = false; does() })
        }
    }
}

@Composable
fun CropPanel(edit: PhotoEdit, t: EditTools, source: PackedImage?, act: EditActions) = Panel {
    val cut = edit.cut
    val scope = rememberCoroutineScope()
    var nothing by remember { mutableStateOf(false) }
    // finding lines takes a moment, and what was changed meanwhile must stay
    val latest by rememberUpdatedState(edit)
    val does by rememberUpdatedState(act)
    PanelRow {
        TextAction("Turn", glyph = Glyph.TURN) { act.once(edit.copy(cut = cut.copy(quarter = (cut.quarter + 1) % 4)), "Turn") }
        for ((shape, label) in shapes) ChoicePill(label, cut.shape == shape) { act.once(edit.copy(cut = cut.copy(shape = shape)), "Shape") }
    }
    AdjustRow("Straighten", cut.angle, -15f..15f, String.format(Locale.US, "%.1f°", cut.angle), onDone = act.done, unit = 1f) { act.change(edit.copy(cut = cut.copy(angle = it)), "angle") }
    PanelRow {
        ChoicePill("Draw a line", t.crop == CropTouch.LINE) { t.crop = if (t.crop == CropTouch.LINE) CropTouch.FRAME else CropTouch.LINE }
        for (how in Upright.entries) TextAction(how.label, enabled = source != null) {
            t.crop = CropTouch.FRAME
            scope.launch {
                val lines = withContext(Dispatchers.Default) { guidesIn(source!!) }
                nothing = lines.isEmpty()
                if (!nothing) {
                    val made = withContext(Dispatchers.Default) { straightened(latest.cut, lines, how, source!!.width, source.height) }
                    does.once(latest.copy(cut = made), "Upright")
                }
            }
        }
        ChoicePill("Guided", t.crop == CropTouch.GUIDES) {
            t.guides = emptyList()
            t.crop = if (t.crop == CropTouch.GUIDES) CropTouch.FRAME else CropTouch.GUIDES
        }
        TextAction("Reset", enabled = cut != Edit(shape = cut.shape)) { t.guides = emptyList(); act.once(edit.copy(cut = Edit(shape = cut.shape)), "Reset crop") }
    }
    Hint(when {
        nothing -> "There is no straight line to go by. Draw one instead."
        t.crop == CropTouch.LINE -> "Draw along something that should be level or upright."
        t.crop == CropTouch.GUIDES -> "Draw 2 to 4 lines along walls or the horizon."
        else -> "Drag or pinch the photo to frame it."
    })
    Dials(geometrySliders, cut, { c, key -> act.change(edit.copy(cut = c), key) }, act.done)
    PanelRow { ChoicePill("Cut empty corners", cut.fill) { act.once(edit.copy(cut = cut.copy(fill = !cut.fill)), "Corners") } }
}

private fun newPiece(kind: PieceKind, join: Join = Join.ADD) = Piece(
    kind, when (kind) {
        PieceKind.BRUSH -> emptyList()
        PieceKind.LINEAR -> listOf(0.5f, 0.2f, 0.5f, 0.55f)
        PieceKind.RADIAL -> listOf(0.5f, 0.5f, 0.2f, 0.2f, 0f, 0.5f)
        PieceKind.LIGHT -> listOf(0.5f, 0.7f, 1f, 1f)
        PieceKind.COLOR -> listOf(0.35f)
    }, join = join,
)

private fun kindHint(p: Piece) = when (p.kind) {
    PieceKind.BRUSH -> "Paint over the photo. Two fingers look closer."
    PieceKind.LINEAR -> "Drag the lines. It is full on one side and fades to the other."
    PieceKind.RADIAL -> "Drag the middle, or the points to make it larger or turn it."
    PieceKind.LIGHT -> "Tap something as bright as what you want, or set where it begins and ends."
    PieceKind.COLOR -> if (p.v.size < 4) "Tap a color in the photo." else "Tap more colors to add them, up to five."
}

@Composable
fun MaskPanel(edit: PhotoEdit, t: EditTools, act: EditActions) {
    val chosen = t.mask?.let { edit.masks.getOrNull(it) }
    if (chosen == null) return MaskList(edit, t, act)
    val at = t.mask!!
    fun with(m: Mask) = edit.copy(masks = edit.masks.mapIndexed { i, old -> if (i == at) m else old })
    fun adjust(a: Adjust, key: String) = act.change(with(chosen.copy(adjust = a)), "mask.$at.$key")
    Panel {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlyphAction(Glyph.BACK, "All masks") { t.mask = null }
            PanelRow { for (p in listOf("Shape", "Light", "Color", "Effects")) ChoicePill(p, t.page == p) { t.page = p } }
        }
        val sliders = when (t.page) { "Light" -> lightSliders; "Color" -> colorSliders + hueSlider; "Effects" -> effectSliders + maskSliders.filterKeys { it == "sharpness" || it == "noise" }; else -> null }
        if (sliders != null) {
            if (t.page == "Light") AdjustRow("Amount", chosen.amount, 0f..1f, "${Math.round(chosen.amount * 100)}", 1f, act.done) { act.change(with(chosen.copy(amount = it)), "mask.$at.amount") }
            Dials(sliders, chosen.adjust, ::adjust, act.done)
            if (t.page == "Color") {
                val s = chosen.adjust.grading.all
                fun shade(to: Shade) = adjust(chosen.adjust.copy(grading = chosen.adjust.grading.copy(all = to)), "tone")
                AdjustRow("Tone", s.hue, 0f..360f, "${Math.round(s.hue)}°", onDone = act.done, unit = 1f, track = List(7) { Color.hsv(it * 60f % 360f, 0.7f, 0.9f) }) { shade(s.copy(hue = it)) }
                AdjustRow("Tone amount", s.saturation, 0f..1f, "${Math.round(s.saturation * 100)}", onDone = act.done) { shade(s.copy(saturation = it)) }
            }
            PanelRow { TextAction("Reset", enabled = chosen.adjust != Adjust() || chosen.amount != 1f) { act.once(with(chosen.copy(adjust = Adjust(), amount = 1f)), "Reset mask") } }
            return@Panel
        }
        val k = t.piece.coerceIn(0, maxOf(0, chosen.pieces.size - 1))
        if (k != t.piece) t.piece = k
        PanelRow {
            chosen.pieces.forEachIndexed { i, p ->
                val sign = if (i == 0) "" else when (p.join) { Join.ADD -> "+ "; Join.SUBTRACT -> "− "; Join.INTERSECT -> "∩ " }
                ChoicePill(sign + p.kind.label, i == k) { t.piece = i }
            }
            for (join in Join.entries) PieceMenu(join.label) { kind ->
                t.piece = chosen.pieces.size
                act.once(with(chosen.copy(pieces = chosen.pieces + newPiece(kind, join))), join.label)
            }
        }
        val piece = chosen.pieces.getOrNull(k)
        if (piece != null) {
            fun put(p: Piece) = with(chosen.copy(pieces = chosen.pieces.mapIndexed { i, old -> if (i == k) p else old }))
            fun value(i: Int, v: Float) = put(piece.copy(v = piece.v.mapIndexed { n, old -> if (n == i) v else old }))
            Hint(kindHint(piece))
            when (piece.kind) {
                PieceKind.BRUSH -> {
                    BrushRows(t)
                    AdjustRow("Flow", t.flow, 0.05f..1f, "${Math.round(t.flow * 100)}", 1f) { t.flow = it }
                    AdjustRow("Density", t.density, 0.05f..1f, "${Math.round(t.density * 100)}", 1f) { t.density = it }
                    PanelRow {
                        ChoicePill("Erase", t.erase) { t.erase = !t.erase }
                        ChoicePill("Stay on one color", t.auto) { t.auto = !t.auto }
                    }
                }
                PieceKind.RADIAL -> AdjustRow("Feather", piece.v[5], 0f..1f, "${Math.round(piece.v[5] * 100)}", 0.5f, act.done) { act.change(value(5, it), "piece.feather") }
                PieceKind.LIGHT -> Ramp(piece.v, listOf("Begins", "Full from", "Full to", "Ends"), { act.change(put(piece.copy(v = it)), "piece.ramp") }, act.done)
                PieceKind.COLOR -> {
                    AdjustRow("Range", piece.v[0], 0f..1f, "${Math.round(piece.v[0] * 100)}", 0.35f, act.done) { act.change(value(0, it), "piece.range") }
                    if (piece.v.size > 3) Row(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        piece.v.drop(1).chunked(3).forEachIndexed { i, c ->
                            Box(Modifier.size(34.dp).clip(CircleShape).background(Color(c[0], c[1], c[2])).border(1.5.dp, Bright, CircleShape).clickable(role = Role.Button) {
                                act.once(put(piece.copy(v = piece.v.filterIndexed { n, _ -> n == 0 || (n - 1) / 3 != i })), "Color")
                            }.semantics { contentDescription = "Take color ${i + 1} away" })
                        }
                    }
                }
                PieceKind.LINEAR -> Unit
            }
            PanelRow {
                ChoicePill("Invert", piece.inverted) { act.once(put(piece.copy(inverted = !piece.inverted)), "Invert") }
                if (chosen.pieces.size > 1) TextAction("Delete part", glyph = Glyph.DELETE) { act.once(with(chosen.copy(pieces = chosen.pieces.filterIndexed { i, _ -> i != k })), "Delete part") }
            }
        }
        PanelRow {
            ChoicePill("Show mask", t.cover) { t.cover = !t.cover }
            coverColors.forEachIndexed { i, c ->
                Box(Modifier.size(38.dp).border(2.dp, if (i == t.coverColor) Bright else Color.Transparent, CircleShape).padding(5.dp).clip(CircleShape).background(c).clickable(role = Role.RadioButton) { t.coverColor = i }
                    .semantics { contentDescription = listOf("Red", "Green", "Blue", "White")[i] + " cover" })
            }
        }
        if (t.cover) AdjustRow("Cover", t.coverMost, 0.1f..1f, "${Math.round(t.coverMost * 100)}", 0.5f) { t.coverMost = it }
    }
}

@Composable
private fun BrushRows(t: EditTools) {
    AdjustRow("Size", t.size, 0.005f..0.25f, "${Math.round(t.size * 400)}", 0.06f, unit = 400f) { t.size = it }
    AdjustRow("Feather", t.feather, 0f..1f, "${Math.round(t.feather * 100)}", 0.5f) { t.feather = it }
}

/** Four numbers that never pass each other. */
@Composable
private fun Ramp(v: List<Float>, names: List<String>, change: (List<Float>) -> Unit, done: () -> Unit) = names.forEachIndexed { i, name ->
    AdjustRow(name, v[i], 0f..1f, "${Math.round(v[i] * 100)}", v[i], done) { to ->
        change(v.mapIndexed { n, old -> if (n == i) to else if (n < i) minOf(old, to) else maxOf(old, to) })
    }
}

@Composable
private fun PieceMenu(name: String, choose: (PieceKind) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextAction(name) { open = true }
        DropdownMenu(open, { open = false }, containerColor = Raised) {
            for (kind in PieceKind.entries) DropdownMenuItem({ Text(kind.label, style = MaterialTheme.typography.bodyLarge) }, onClick = { open = false; choose(kind) })
        }
    }
}

@Composable
private fun MaskList(edit: PhotoEdit, t: EditTools, act: EditActions) = Panel {
    var naming by remember { mutableStateOf<Int?>(null) }
    fun put(masks: List<Mask>, what: String) = act.once(edit.copy(masks = masks), what)
    PanelRow {
        for (kind in PieceKind.entries) TextAction("+ ${kind.label}") {
            // the next number that is free
            val n = generateSequence(1) { it + 1 }.first { k -> edit.masks.none { it.name == "Mask $k" } }
            t.mask = edit.masks.size
            t.piece = 0
            t.page = "Shape"
            put(edit.masks + Mask("Mask $n", listOf(newPiece(kind))), "New mask")
        }
    }
    if (edit.masks.isEmpty()) Hint("A mask changes only a part of the photo: a face, the sky, a wall. Choose how to mark it.")
    edit.masks.forEachIndexed { i, m ->
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(Raised).clickable(role = Role.Button) { t.mask = i; t.piece = 0; t.page = if (m.adjust == Adjust()) "Shape" else "Light" }
                .heightIn(min = 48.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(m.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (m.shown) Bright else Quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
            GlyphAction(if (m.shown) Glyph.EYE else Glyph.HIDDEN, if (m.shown) "Hide ${m.name}" else "Show ${m.name}") { put(edit.masks.mapIndexed { k, old -> if (k == i) m.copy(shown = !m.shown) else old }, "Hide mask") }
            MoreMenu("More about ${m.name}", buildList {
                add("Rename" to { naming = i })
                add("Duplicate" to { put(edit.masks.take(i + 1) + m.copy(name = "${m.name} copy".take(30)) + edit.masks.drop(i + 1), "Duplicate mask") })
                add((if (m.inverted) "Invert back" else "Invert") to { put(edit.masks.mapIndexed { k, old -> if (k == i) m.copy(inverted = !m.inverted) else old }, "Invert mask") })
                if (i > 0) add("Move up" to { put(edit.masks.toMutableList().apply { add(i - 1, removeAt(i)) }, "Move mask") })
                if (i < edit.masks.size - 1) add("Move down" to { put(edit.masks.toMutableList().apply { add(i + 1, removeAt(i)) }, "Move mask") })
                add("Delete" to { put(edit.masks.filterIndexed { k, _ -> k != i }, "Delete mask") })
            })
        }
    }
    naming?.let { i ->
        val m = edit.masks.getOrNull(i) ?: return@let
        TypeDialog("Name of the mask", m.name, KeyboardType.Text, "Save", { naming = null }) { name ->
            naming = null
            put(edit.masks.mapIndexed { k, old -> if (k == i) m.copy(name = name.trim()) else old }, "Rename mask")
        }
    }
}

@Composable
fun RetouchPanel(edit: PhotoEdit, t: EditTools, source: PackedImage?, act: EditActions) = Panel {
    PanelRow { for (k in PatchKind.entries) ChoicePill(k.label, t.kind == k) { t.kind = k; t.patch = null } }
    Hint(when (t.kind) {
        PatchKind.HEAL -> "Paint over a spot. It is covered with a place nearby, in the light that is there."
        PatchKind.CLONE -> "Paint over a place. It is covered with an exact copy of another one."
        PatchKind.REMOVE -> "Paint over what should go. The gap is filled with what is around it."
    })
    val at = t.patch
    val p = at?.let { edit.patches.getOrNull(it) }
    AdjustRow("Size", t.patchSize, 0.004f..0.12f, "${Math.round(t.patchSize * 800)}", 0.025f, unit = 800f) { t.patchSize = it }
    if (p == null) AdjustRow("Feather", t.patchFeather, 0f..1f, "${Math.round(t.patchFeather * 100)}", 0.4f) { t.patchFeather = it } else {
        fun with(to: com.xlab.core.edit.Patch) = edit.copy(patches = edit.patches.mapIndexed { i, old -> if (i == at) to else old })
        AdjustRow("Feather", p.stroke.feather, 0f..1f, "${Math.round(p.stroke.feather * 100)}", 0.4f, act.done) { act.change(with(p.copy(stroke = p.stroke.copy(feather = it))), "patch.feather") }
        AdjustRow("Opacity", p.opacity, 0f..1f, "${Math.round(p.opacity * 100)}", 1f, act.done) { act.change(with(p.copy(opacity = it)), "patch.opacity") }
        PanelRow {
            if (p.kind != PatchKind.REMOVE) TextAction("Find another source", enabled = source != null) {
                val (dx, dy) = sourceFor(p.stroke, source!!, p.kind)
                // the same as before means nothing fits better: try the other side
                act.once(with(if (dx == p.dx && dy == p.dy) p.copy(dx = -dx, dy = -dy) else p.copy(dx = dx, dy = dy)), "Source")
            }
            TextAction("Delete", glyph = Glyph.DELETE) { t.patch = null; act.once(edit.copy(patches = edit.patches.filterIndexed { i, _ -> i != at }), "Delete spot") }
        }
    }
    if (edit.patches.isNotEmpty()) PanelRow { TextAction("Delete all") { t.patch = null; act.once(edit.copy(patches = emptyList()), "Delete spots") } }
}

@Composable
fun BlurPanel(edit: PhotoEdit, t: EditTools, act: EditActions) = Panel {
    val b = edit.blur
    fun change(to: Blur, key: String) = act.change(edit.copy(blur = to), key)
    AdjustRow("Blur", b.amount, 0f..1f, "${Math.round(b.amount * 100)}", onDone = act.done) { change(b.copy(amount = it), "blur") }
    if (b.amount == 0f) return@Panel Hint("Blurs the background like a large lens. You mark what stays sharp.")
    PanelRow {
        ChoicePill("Round", b.round) { t.focusBrush = null; if (!b.round) act.once(edit.copy(blur = b.copy(round = true, v = Blur.ROUND, ramp = Blur.RAMP)), "Focus") }
        ChoicePill("Near to far", !b.round) { t.focusBrush = null; if (b.round) act.once(edit.copy(blur = b.copy(round = false, v = Blur.LINE, ramp = listOf(0f, 0.15f, 0.35f, 0.9f))), "Focus") }
        ChoicePill("Keep sharp", t.focusBrush == "sharp") { t.focusBrush = if (t.focusBrush == "sharp") null else "sharp" }
        ChoicePill("Blur more", t.focusBrush == "more") { t.focusBrush = if (t.focusBrush == "more") null else "more" }
        ChoicePill("Show focus", t.focusCover) { t.focusCover = !t.focusCover }
    }
    if (t.focusBrush != null) {
        BrushRows(t)
        PanelRow { TextAction("Clear", enabled = b.sharp.isNotEmpty() || b.more.isNotEmpty()) { act.once(edit.copy(blur = b.copy(sharp = emptyList(), more = emptyList())), "Clear") } }
    }
    PanelRow { for (k in Bokeh.entries) ChoicePill(k.label, b.bokeh == k) { act.once(edit.copy(blur = b.copy(bokeh = k)), "Bokeh") } }
    AdjustRow("Lights", b.lights, 0f..1f, "${Math.round(b.lights * 100)}", 0.5f, act.done) { change(b.copy(lights = it), "blur.lights") }
    if (b.round) AdjustRow("Falloff", b.ramp[3], 0.1f..1f, "${Math.round(b.ramp[3] * 100)}", Blur.RAMP[3], act.done) { change(b.copy(ramp = listOf(0f, 0f, minOf(b.ramp[2], it), it)), "blur.falloff") }
    else Ramp(b.ramp, listOf("Near blur", "Sharp from", "Sharp to", "Far blur"), { change(b.copy(ramp = it), "blur.ramp") }, act.done)
}
