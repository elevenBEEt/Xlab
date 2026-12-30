package com.xlab.camera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.geometry.Rect
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Preset
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Curves
import com.xlab.core.edit.Mix
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Points
import com.xlab.core.edit.Slider
import com.xlab.core.edit.families
import com.xlab.core.edit.moved
import com.xlab.core.edit.shown
import com.xlab.core.edit.withPoint
import com.xlab.core.edit.without
import com.xlab.core.look.Look
import com.xlab.core.look.curveThrough
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/** With the largest letters a name, its slider and its number no longer fit side by side. */
@Composable
private fun lettersAreLarge() = LocalDensity.current.fontScale > 1.5f

/**
 * A slider with its name and number in one line. It only moves by dragging, wherever the finger starts, so scrolling past it or a
 * tap changes nothing. Two taps set it back to [usual].
 */
@Composable
fun AdjustRow(
    name: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, usual: Float = 0f, onDone: () -> Unit = {}, onChange: (Float) -> Unit,
) {
    val now by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val span = range.endInclusive - range.start
    fun reset() {
        done()
        change(usual)
        done()
    }
    val label = @Composable { modifier: Modifier -> Text(name, modifier, style = MaterialTheme.typography.bodyMedium, color = Bright.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    val number = @Composable { modifier: Modifier -> Text(shown, modifier, textAlign = TextAlign.End, style = MaterialTheme.typography.labelLarge.steady, color = if (value == usual) Bright else Accent, maxLines = 1) }
    val line = @Composable { modifier: Modifier ->
        Canvas(
            modifier.height(40.dp).pointerInput(range.start, range.endInclusive) {
                var at = 0f
                detectHorizontalDragGestures(onDragStart = { at = now }, onDragEnd = { done() }, onDragCancel = { done() }) { touch, dx ->
                    touch.consume()
                    at = (at + dx / (size.width - 18.dp.toPx()) * span).coerceIn(range.start, range.endInclusive)
                    // the start holds on a little, so it is easy to find again
                    change(if (abs(at - usual) < span * 0.008f) usual else at)
                }
            },
        ) {
            val inset = 9.dp.toPx()
            val y = size.height / 2
            fun x(v: Float) = inset + (v - range.start) / span * (size.width - 2 * inset)
            drawLine(Track, Offset(inset, y), Offset(size.width - inset, y), 3.dp.toPx(), StrokeCap.Round)
            val from = if (range.start < 0f) 0f else range.start
            if (value != from) drawLine(Accent, Offset(x(from), y), Offset(x(value), y), 3.dp.toPx(), StrokeCap.Round)
            if (range.start < 0f) drawLine(Quiet, Offset(x(0f), y - 5.dp.toPx()), Offset(x(0f), y + 5.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
            drawCircle(Bright, inset, Offset(x(value), y))
        }
    }
    val whole = Modifier.fillMaxWidth().padding(horizontal = 18.dp).pointerInput(Unit) { detectTapGestures(onDoubleTap = { reset() }) }
        .semantics(mergeDescendants = true) {
            contentDescription = name
            stateDescription = shown
            progressBarRangeInfo = ProgressBarRangeInfo(value, range)
            setProgress { change(it.coerceIn(range.start, range.endInclusive)); done(); true }
            customActions = listOf(CustomAccessibilityAction("Set back") { reset(); true })
        }
    if (lettersAreLarge()) Column(whole.padding(top = 6.dp)) {
        Row(Modifier.fillMaxWidth()) {
            label(Modifier.weight(1f))
            number(Modifier)
        }
        line(Modifier.fillMaxWidth())
    } else {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(whole, verticalAlignment = Alignment.CenterVertically) {
            label(Modifier.width((82 * scale).dp))
            line(Modifier.weight(1f))
            number(Modifier.width((44 * scale).dp))
        }
    }
}

/** From -1 to 1 as people count it, from -100 to 100. */
private fun hundred(v: Float) = Math.round(v * 100).let { if (it > 0) "+$it" else "$it" }

@Composable
fun SlidersPanel(sliders: Map<String, Slider>, adjust: Adjust, change: (Adjust, String) -> Unit, done: () -> Unit) =
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        for ((key, s) in sliders) {
            val v = s.get(adjust)
            val shown = if (key == "exposure") String.format(Locale.US, if (v > 0f) "+%.2f" else "%.2f", v) else hundred(v)
            AdjustRow(s.label, v, s.range, shown, onDone = done) { change(s.set(adjust, it), key) }
        }
    }

private class Channel(val name: String, val color: Color, val get: (Curves) -> Points, val set: (Curves, Points) -> Curves)

private val channels = listOf(
    Channel("All", Bright, { it.all }) { c, p -> c.copy(all = p) },
    Channel("Red", Color(0xFFFF5A4E), { it.red }) { c, p -> c.copy(red = p) },
    Channel("Green", Color(0xFF4FC36B), { it.green }) { c, p -> c.copy(green = p) },
    Channel("Blue", Color(0xFF4D8DFF), { it.blue }) { c, p -> c.copy(blue = p) },
)

/** Which curve is bent, in one row that leaves the photo as much room as it can get. */
@Composable
fun CurvePanel(curves: Curves, chosen: String, choose: (String) -> Unit, change: (Curves, String) -> Unit, done: () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            for (c in channels) {
                val on = c.name == chosen
                Box {
                    Row(
                        Modifier.clip(CircleShape).background(if (on) Bright else Raised).selectable(on, role = Role.RadioButton) { choose(c.name) }
                            .heightIn(min = 40.dp).padding(horizontal = 11.dp),
                        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
                    ) {
                        if (c.name != "All") Box(Modifier.size(9.dp).clip(CircleShape).background(c.color))
                        Text(c.name, style = MaterialTheme.typography.labelLarge, color = if (on) Ink else Bright, maxLines = 1)
                    }
                    // so a bent color is not forgotten behind another one
                    if (c.get(curves).isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).semantics { contentDescription = "${c.name} is changed" }.size(9.dp).clip(CircleShape).background(PanelSurface).padding(1.5.dp).clip(CircleShape).background(Accent))
                }
            }
        }
        val channel = channels.first { it.name == chosen }
        TextAction("Reset", enabled = channel.get(curves).isNotEmpty(), tone = Color.Transparent) {
            change(channel.set(curves, emptyList()), "curve.reset")
            done()
        }
    }

/** The curve on top of the photo, as large as there is room for, and a button that takes it away to compare. */
@Composable
fun CurveOverPhoto(
    curves: Curves, chosen: String, histogram: List<Float>, comparing: Boolean, compare: (Boolean) -> Unit, change: (Curves, String) -> Unit, done: () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val channel = channels.first { it.name == chosen }
    val button = 48.dp
    val side = minOf(maxWidth - 24.dp, maxHeight - button)
    if (!comparing) Box(Modifier.align(Alignment.TopCenter).offset(y = minOf((maxHeight - side) / 2, maxHeight - button - side)).size(side)) {
        CurveField(channel, channel.get(curves), histogram, { change(channel.set(curves, it), "curve." + channel.name) }, done)
    }
    val hold by rememberUpdatedState(compare)
    val now by rememberUpdatedState(comparing)
    Box(
        Modifier.align(Alignment.BottomEnd).padding(end = 10.dp).sizeIn(minWidth = 48.dp, minHeight = button).pointerInput(Unit) {
            detectTapGestures(onPress = {
                hold(true)
                // also when another finger leaves this tool meanwhile
                try { tryAwaitRelease() } finally { hold(false) }
            })
        }.semantics(mergeDescendants = true) {
            role = Role.Button
            onClick(if (now) "Show it as it will be" else "Show it as it was") { hold(!now); true }
        },
        Alignment.Center,
    ) {
        Text(
            "Compare", Modifier.clip(CircleShape).background(if (comparing) Bright else Raised.copy(alpha = 0.85f)).padding(horizontal = 14.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelLarge, color = if (comparing) Ink else Bright, maxLines = 1,
        )
    }
}

@Composable
private fun CurveField(channel: Channel, points: Points, histogram: List<Float>, change: (Points) -> Unit, done: () -> Unit) {
    val now by rememberUpdatedState(points)
    val set by rememberUpdatedState(change)
    val finished by rememberUpdatedState(done)
    val inset = 14.dp
    Canvas(
        Modifier.fillMaxSize().endsFreeOfBackSwipes().semantics { contentDescription = "Curve of ${channel.name.lowercase()}, ${points.shown().size} points" }.pointerInput(channel.name) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                // only now, as the field can have changed its size while it waited
                val edge = inset.toPx()
                val side = size.width - 2 * edge
                fun x(at: Offset) = (at.x - edge) / side
                fun y(at: Offset) = 1f - (at.y - edge) / side
                val before = now.shown()
                val near = before.indices.minBy { hypot(before[it].first - x(down.position), before[it].second - y(down.position)) }
                val close = hypot(before[near].first - x(down.position), before[near].second - y(down.position)) * side < 28.dp.toPx()
                val place = x(down.position).coerceIn(0f, 1f)
                // a new point starts on the line, so nothing jumps
                val added = if (close) null else before.withPoint(place, curveThrough(before)(place))
                val (start, k) = added ?: (before to near)
                val at = start.shown()[k]
                if (added != null) set(start)
                while (true) {
                    val touch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!touch.pressed) break
                    val p = touch.position
                    val away = 28.dp.toPx()
                    val off = p.x < -away || p.y < -away || p.x > size.width + away || p.y > size.height + away
                    val dx = x(p) - x(down.position)
                    val dy = y(p) - y(down.position)
                    if (off && k > 0 && k < start.shown().size - 1) set(start.without(k)) else if (dx != 0f || dy != 0f) set(start.moved(k, at.first + dx, at.second + dy))
                    touch.consume()
                }
                finished()
            }
        },
    ) {
        val edge = inset.toPx()
        val side = size.width - 2 * edge
        fun place(x: Float, y: Float) = Offset(edge + x * side, edge + (1f - y) * side)
        // one shape, as see-through bars side by side show their seams
        if (histogram.isNotEmpty()) drawPath(Path().apply {
            place(0f, 0f).let { moveTo(it.x, it.y) }
            histogram.forEachIndexed { i, v ->
                for (x in listOf(i, i + 1)) place(x / histogram.size.toFloat(), v * 0.9f).let { lineTo(it.x, it.y) }
            }
            place(1f, 0f).let { lineTo(it.x, it.y) }
            close()
        }, Color.White.copy(alpha = 0.18f))
        val thin = Color.White.copy(alpha = 0.28f)
        for (k in 0..4) {
            drawLine(thin, place(k / 4f, 0f), place(k / 4f, 1f), 1.dp.toPx())
            drawLine(thin, place(0f, k / 4f), place(1f, k / 4f), 1.dp.toPx())
        }
        drawLine(Color.White.copy(alpha = 0.5f), place(0f, 0f), place(1f, 1f), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())))
        val curve = curveThrough(points.shown())
        val line = Path().apply { for (i in 0..100) place(i / 100f, curve(i / 100f)).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
        // a dark edge keeps the line clear on a bright sky
        drawPath(line, Color.Black.copy(alpha = 0.4f), style = Stroke(5.5.dp.toPx(), cap = StrokeCap.Round))
        drawPath(line, channel.color, style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round))
        for ((x, y) in points.shown()) {
            drawCircle(Color.Black.copy(alpha = 0.4f), 11.dp.toPx(), place(x, y))
            drawCircle(Bright, 9.5.dp.toPx(), place(x, y))
            drawCircle(Accent, 7.5.dp.toPx(), place(x, y))
        }
    }
}

/** Black starts at the left edge of the screen and white ends at the right one, where a swipe would otherwise leave the editor. */
private fun Modifier.endsFreeOfBackSwipes() =
    systemGestureExclusion { Rect(0f, it.size.height / 2f, it.size.width / 4f, it.size.height.toFloat()) }
        .systemGestureExclusion { Rect(it.size.width * 0.75f, 0f, it.size.width.toFloat(), it.size.height / 2f) }

/** In the order of [families]. */
private val familyColors = listOf(0xFFE5443B, 0xFFEF8A34, 0xFFECC83D, 0xFF58B256, 0xFF45B8B0, 0xFF3F7FE0, 0xFF8458D6, 0xFFD64FA8).map { Color(it) }

fun familyColor(k: Int) = familyColors[k]

@Composable
fun MixerPanel(mixer: List<Mix>, family: Int, choose: (Int) -> Unit, change: (List<Mix>, String) -> Unit, done: () -> Unit) =
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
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
        fun set(to: Mix, what: String) = change(mixer.mapIndexed { k, old -> if (k == family) to else old }, "mixer.$family.$what")
        AdjustRow("Hue", m.hue, -1f..1f, hundred(m.hue), onDone = done) { set(m.copy(hue = it), "hue") }
        AdjustRow("Saturation", m.saturation, -1f..1f, hundred(m.saturation), onDone = done) { set(m.copy(saturation = it), "saturation") }
        AdjustRow("Lightness", m.lightness, -1f..1f, hundred(m.lightness), onDone = done) { set(m.copy(lightness = it), "lightness") }
        Text("Or touch a color in the photo to pick it.", Modifier.padding(horizontal = 18.dp, vertical = 6.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium)
    }

private val groups = listOf("Film", "Warm", "Cool", "B&W", "Mine")

private fun groupOf(look: Look) = when (look.group) {
    "warm" -> "Warm"
    "cool" -> "Cool"
    "mono" -> "B&W"
    else -> "Film"
}

private class Tile(val id: String, val name: String, val brand: String, val look: Look?, val chosen: Boolean, val choose: () -> Unit)

@Composable
fun PresetPanel(ui: EditUi, act: EditActions) {
    val edit = ui.edit
    val film = ui.looks.find { it.id == edit.film }
    val mine = ui.mine.find { edit.sameColorsAs(it.edit) }
    var group by rememberSaveable { mutableStateOf(film?.let(::groupOf) ?: "Film") }
    var naming by rememberSaveable { mutableStateOf(false) }
    val untouched = edit.sameColorsAs(PhotoEdit())
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            for (g in groups) ChoicePill(g, g == group) { group = g }
            TextAction("+ Save", enabled = !untouched && mine == null) { naming = true }
            TextAction("Reset", enabled = !untouched) { act.once(edit.withColorsOf(PhotoEdit())) }
        }
        val tiles = if (group == "Mine") ui.mine.map { p -> Tile(p.id, p.name, "", null, p.id == mine?.id) { act.once(edit.withColorsOf(p.edit)) } } else buildList {
            add(Tile("", "None", "No film", null, edit.film.isEmpty()) { act.once(edit.copy(film = "", strength = 1f)) })
            for (l in ui.looks) if (groupOf(l) == group || group == "B&W" && l.mono.isNotEmpty()) {
                add(Tile(l.id, l.name, l.brand, l, l.id == edit.film) { act.once(edit.copy(film = l.id, strength = 1f)) })
            }
        }
        if (tiles.isEmpty()) Text(
            "Change a photo until you like it, then tap Save. Its colors are kept here for your other photos.",
            Modifier.padding(horizontal = 18.dp, vertical = 24.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium,
        ) else TileStrip(group, tiles, ui.samples)
        if (group == "Mine") {
            if (mine != null) TextAction("Delete ${mine.name}", Modifier.padding(horizontal = 14.dp), glyph = Glyph.DELETE, tone = Color.Transparent) { act.deletePreset(mine) }
        } else if (film != null) AdjustRow("Strength", edit.strength, 0f..1f, "${Math.round(edit.strength * 100)}", 1f, act.done) { act.change(edit.copy(strength = it), "strength") }
    }
    if (naming) NamePreset({ naming = false }) {
        act.keepPreset(it)
        naming = false
        group = "Mine"
    }
}

@Composable
private fun NamePreset(close: () -> Unit, keep: (String) -> Unit) {
    val name = rememberTextFieldState()
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text("Name your preset") },
        text = { OutlinedTextField(name, Modifier.fillMaxWidth(), label = { Text("Name") }, inputTransformation = InputTransformation.maxLength(30), lineLimits = TextFieldLineLimits.SingleLine, shape = RoundedCornerShape(16.dp)) },
        confirmButton = { TextAction("Save", enabled = name.text.isNotBlank()) { keep(name.text.toString()) } },
        dismissButton = { TextAction("Cancel", tone = Color.Transparent, onClick = close) },
    )
}

@Composable
private fun TileStrip(group: String, tiles: List<Tile>, samples: Map<String, Bitmap>) {
    val list = rememberLazyListState()
    val chosen = tiles.indexOfFirst { it.chosen }
    LaunchedEffect(group, chosen) { if (chosen >= 0) list.animateScrollToItem(maxOf(0, chosen - 1)) }
    LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp), list, contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(tiles, key = { it.id }) { tile ->
            Column(Modifier.width(92.dp).selectable(tile.chosen, role = Role.RadioButton, onClick = tile.choose)) {
                Box(Modifier.fillMaxWidth().height(66.dp).border(2.dp, if (tile.chosen) Accent else Color.Transparent, RoundedCornerShape(10.dp)).padding(3.dp)) {
                    val inside = Modifier.fillMaxSize().clip(RoundedCornerShape(7.dp))
                    val sample = samples[tile.id]
                    if (sample != null) Image(sample.asImageBitmap(), null, inside, contentScale = ContentScale.Crop)
                    else if (tile.look != null) PatchStrip(tile.look, inside) else Box(inside.background(Raised))
                }
                val text = Modifier.padding(start = 4.dp)
                Text(tile.name, text, color = if (tile.chosen) Bright else Quiet, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tile.brand, text, color = Quiet, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}
