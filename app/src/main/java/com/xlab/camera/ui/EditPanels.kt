package com.xlab.camera.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import com.xlab.core.edit.Dial
import com.xlab.core.edit.Regions
import com.xlab.core.edit.regionCurve
import com.xlab.core.edit.regionSliders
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
internal fun lettersAreLarge() = LocalDensity.current.fontScale > 1.5f

/**
 * A slider with its name and number in one line. It only moves by dragging, wherever the finger starts, so scrolling past it or a
 * tap changes nothing. Two taps set it back to [usual], and a tap on the number asks for another one.
 */
@Composable
fun AdjustRow(
    name: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, usual: Float = 0f, onDone: () -> Unit = {},
    /** What the number shows for a value of 1. */
    unit: Float = 100f,
    /** Colors of the line from its left to its right end, where the slider changes a color. */
    track: List<Color>? = null,
    /** The name above the line, where there is little room beside it. */
    above: Boolean = false,
    /** Called while a finger rests on it. */
    onHold: ((Boolean) -> Unit)? = null,
    onChange: (Float) -> Unit,
) {
    val now by rememberUpdatedState(value)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val hold by rememberUpdatedState(onHold)
    val touch = LocalHapticFeedback.current
    var typing by remember { mutableStateOf(false) }
    val span = range.endInclusive - range.start
    fun reset() {
        done()
        change(usual)
        done()
    }
    val label = @Composable { modifier: Modifier -> Text(name, modifier, style = MaterialTheme.typography.bodyMedium, color = Bright.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    val number = @Composable { modifier: Modifier ->
        Text(
            shown, modifier.pointerInput(Unit) { detectTapGestures { typing = true } }.padding(vertical = if (above) 3.dp else 10.dp),
            textAlign = TextAlign.End, style = MaterialTheme.typography.labelLarge.steady, color = if (value == usual) Bright else Accent, maxLines = 1,
        )
    }
    val line = @Composable { modifier: Modifier ->
        Canvas(
            modifier.height(40.dp).then(if (onHold == null) Modifier else Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    // a finger that only passes by asks for nothing
                    if (withTimeoutOrNull(250) { while (currentEvent.changes.any { it.pressed }) awaitPointerEvent(PointerEventPass.Final) } != null) return@awaitEachGesture
                    hold?.invoke(true)
                    try { while (currentEvent.changes.any { it.pressed }) awaitPointerEvent(PointerEventPass.Final) } finally { hold?.invoke(false) }
                }
            }).pointerInput(range.start, range.endInclusive) {
                var at = 0f
                detectHorizontalDragGestures(onDragStart = { at = now }, onDragEnd = { done() }, onDragCancel = { done() }) { change0, dx ->
                    change0.consume()
                    at = (at + dx / (size.width - 18.dp.toPx()) * span).coerceIn(range.start, range.endInclusive)
                    // the start holds on a little, so it is easy to find again
                    val to = if (abs(at - usual) < span * 0.008f) usual else at
                    if (to == usual && now != usual) touch.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    change(to)
                }
            },
        ) {
            val inset = 9.dp.toPx()
            val y = size.height / 2
            fun x(v: Float) = inset + (v - range.start) / span * (size.width - 2 * inset)
            if (track != null) drawLine(Brush.horizontalGradient(track, inset, size.width - inset), Offset(inset, y), Offset(size.width - inset, y), 4.dp.toPx(), StrokeCap.Round) else {
                drawLine(Track, Offset(inset, y), Offset(size.width - inset, y), 3.dp.toPx(), StrokeCap.Round)
                val from = if (range.start < 0f) 0f else if (usual > range.start) usual else range.start
                if (value != from) drawLine(Accent, Offset(x(from), y), Offset(x(value), y), 3.dp.toPx(), StrokeCap.Round)
            }
            if (range.start < 0f || usual > range.start) (if (range.start < 0f) 0f else usual).let { drawLine(Quiet, Offset(x(it), y - 5.dp.toPx()), Offset(x(it), y + 5.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round) }
            // a dark edge keeps it clear on a bright color
            if (track != null) drawCircle(Color.Black.copy(alpha = 0.5f), inset + 1.dp.toPx(), Offset(x(value), y))
            drawCircle(Bright, inset, Offset(x(value), y))
        }
    }
    val whole = Modifier.fillMaxWidth().padding(horizontal = 18.dp).pointerInput(Unit) { detectTapGestures(onDoubleTap = { reset() }) }
        .semantics(mergeDescendants = true) {
            contentDescription = name
            stateDescription = shown
            progressBarRangeInfo = ProgressBarRangeInfo(value, range)
            setProgress { change(it.coerceIn(range.start, range.endInclusive)); done(); true }
            customActions = listOf(CustomAccessibilityAction("Set back") { reset(); true }, CustomAccessibilityAction("Type a number") { typing = true; true })
        }
    if (above || lettersAreLarge()) Column(whole.padding(top = 2.dp)) {
        Row(Modifier.fillMaxWidth().offset(y = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            label(Modifier.weight(1f))
            number(Modifier)
        }
        line(Modifier.fillMaxWidth().then(if (above) Modifier.height(30.dp) else Modifier))
    } else {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        Row(whole, verticalAlignment = Alignment.CenterVertically) {
            label(Modifier.width((82 * scale).dp))
            line(Modifier.weight(1f))
            number(Modifier.width((44 * scale).dp))
        }
    }
    if (typing) TypeDialog(name, String.format(Locale.US, if (unit == 100f) "%.0f" else "%.2f", value * unit), KeyboardType.Text, "Set", { typing = false }) { text ->
        typing = false
        // what is no number changes nothing
        text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }?.let {
            done()
            change((it / unit).coerceIn(range.start, range.endInclusive))
            done()
        }
    }
}

/** Asks for one line of text. */
@Composable
internal fun TypeDialog(title: String, start: String, keys: KeyboardType, action: String, close: () -> Unit, more: @Composable () -> Unit = {}, use: (String) -> Unit) {
    val text = rememberTextFieldState(start)
    LaunchedEffect(Unit) { text.edit { selection = TextRange(0, length) } }
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    text, Modifier.fillMaxWidth(), inputTransformation = InputTransformation.maxLength(30), lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(keyboardType = keys), shape = RoundedCornerShape(16.dp),
                )
                more()
            }
        },
        confirmButton = { TextAction(action, enabled = text.text.isNotBlank()) { use(text.text.toString()) } },
        dismissButton = { TextAction("Cancel", tone = Color.Transparent, onClick = close) },
    )
}

/** From -1 to 1 as people count it, from -100 to 100. */
internal fun hundred(v: Float) = Math.round(v * 100).let { if (it > 0) "+$it" else "$it" }

/** The number beside a slider, as people count it. */
internal fun <T> Dial<T>.shown(v: Float): String = when {
    range.endInclusive > 1.6f -> String.format(Locale.US, if (range.start < 0f && v > 0f) "+%.2f" else "%.2f", v)
    range.start < 0f -> hundred(v)
    else -> "${Math.round(v * 100)}"
}

private val rainbow = listOf(0xFF8A8A8A, 0xFF9C6B66, 0xFFA8874B, 0xFF7E9A4A, 0xFF3FA394, 0xFF3E78D8, 0xFFA045D0, 0xFFE8387C).map { Color(it) }
private val tracks = mapOf(
    "temperature" to listOf(Color(0xFF3F7FE0), Color(0xFF8A8A8A), Color(0xFFECC83D)), "tint" to listOf(Color(0xFF4FAF52), Color(0xFF8A8A8A), Color(0xFFD04FB8)),
    "vibrance" to rainbow, "saturation" to rainbow,
    "hue" to listOf(180, 240, 300, 0, 60, 120, 180).map { Color.hsv(it.toFloat(), 0.7f, 0.85f) },
)

/** Every slider that has something to do now. */
@Composable
fun <T> Dials(dials: Map<String, Dial<T>>, now: T, change: (T, String) -> Unit, done: () -> Unit, hold: ((String, Boolean) -> Unit)? = null) {
    for ((key, d) in dials) if (d.needed(now)) key(key) {
        val v = d.get(now)
        AdjustRow(
            d.label, v, d.range, d.shown(v), d.usual, done, if (d.range.endInclusive > 1.6f) 1f else 100f, tracks[key],
            onHold = if (hold == null) null else { on -> hold(key, on) },
        ) { change(d.set(now, it), key) }
    }
}

/** Panels that need more room than there is scroll. */
@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content)

/** Buttons and choices above the sliders, as many as there are. */
@Composable
internal fun PanelRow(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 3.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically, content)

private class Channel(val name: String, val color: Color, val get: (Curves) -> Points, val set: (Curves, Points) -> Curves)

private val channels = listOf(
    Channel("All", Bright, { it.all }) { c, p -> c.copy(all = p) },
    Channel("Red", Color(0xFFFF5A4E), { it.red }) { c, p -> c.copy(red = p) },
    Channel("Green", Color(0xFF4FC36B), { it.green }) { c, p -> c.copy(green = p) },
    Channel("Blue", Color(0xFF4D8DFF), { it.blue }) { c, p -> c.copy(blue = p) },
)

/** Which curve is bent, in one row that leaves the photo as much room as it can get. "Regions" bends it by its four parts. */
@Composable
fun CurvePanel(adjust: Adjust, chosen: String, choose: (String) -> Unit, change: (Adjust, String) -> Unit, done: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    val curves = adjust.curves
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            @Composable
            fun Choice(name: String, color: Color?, changed: Boolean) {
                val on = name == chosen
                Box {
                    Row(
                        Modifier.clip(CircleShape).background(if (on) Bright else Raised).selectable(on, role = Role.RadioButton) { choose(name) }
                            .heightIn(min = 40.dp).padding(horizontal = 11.dp),
                        Arrangement.spacedBy(7.dp), Alignment.CenterVertically,
                    ) {
                        if (color != null) Box(Modifier.size(9.dp).clip(CircleShape).background(color))
                        Text(name, style = MaterialTheme.typography.labelLarge, color = if (on) Ink else Bright, maxLines = 1)
                    }
                    // so a bent color is not forgotten behind another one
                    if (changed) ChangedDot("$name is changed", Modifier.align(Alignment.TopEnd))
                }
            }
            for (c in channels) Choice(c.name, c.color.takeIf { c.name != "All" }, c.get(curves).isNotEmpty())
            Choice(REGIONS, null, adjust.regions != Regions())
        }
        val channel = channels.find { it.name == chosen }
        TextAction("Reset", enabled = if (channel == null) adjust.regions != Regions() else channel.get(curves).isNotEmpty(), tone = Color.Transparent) {
            change(if (channel == null) adjust.copy(regions = Regions()) else adjust.copy(curves = channel.set(curves, emptyList())), "curve.reset")
            done()
        }
    }
    if (chosen == REGIONS) Column(Modifier.heightIn(max = 176.dp).verticalScroll(rememberScrollState())) { Dials(regionSliders, adjust, change, done) }
}

internal const val REGIONS = "Regions"

/** A small blue mark: something here is not as it came. */
@Composable
internal fun ChangedDot(description: String, modifier: Modifier = Modifier) =
    Box(modifier.semantics { contentDescription = description }.size(9.dp).clip(CircleShape).background(PanelSurface).padding(1.5.dp).clip(CircleShape).background(Accent))

/** The curve on top of the photo, as large as there is room for, and a button that takes it away to compare. */
@Composable
fun CurveOverPhoto(
    adjust: Adjust, chosen: String, histogram: List<List<Float>>, comparing: Boolean, compare: (Boolean) -> Unit, change: (Adjust, String) -> Unit, done: () -> Unit,
) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val channel = channels.find { it.name == chosen }
    val curves = adjust.curves
    val button = 48.dp
    val side = minOf(maxWidth - 24.dp, maxHeight - button)
    if (!comparing) Box(Modifier.align(Alignment.TopCenter).offset(y = minOf((maxHeight - side) / 2, maxHeight - button - side)).size(side)) {
        if (channel == null) RegionField(adjust.regions, histogram.firstOrNull().orEmpty(), { change(adjust.copy(regions = it), "region.split") }, done)
        else CurveField(channel, channel.get(curves), histogram.getOrNull(channels.indexOf(channel)).orEmpty(), { change(adjust.copy(curves = channel.set(curves, it)), "curve." + channel.name) }, done)
    }
    CompareButton(comparing, compare, Modifier.align(Alignment.BottomEnd))
}

/** Shows the photo as it was, as long as it is held. */
@Composable
internal fun CompareButton(comparing: Boolean, compare: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val button = 48.dp
    val hold by rememberUpdatedState(compare)
    val now by rememberUpdatedState(comparing)
    Box(
        modifier.padding(end = 10.dp).sizeIn(minWidth = 48.dp, minHeight = button).pointerInput(Unit) {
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
        curveGround(edge, histogram)
        val curve = curveThrough(points.shown())
        curveLine(edge, channel.color, curve)
        for ((x, y) in points.shown()) {
            drawCircle(Color.Black.copy(alpha = 0.4f), 11.dp.toPx(), place(x, y))
            drawCircle(Bright, 9.5.dp.toPx(), place(x, y))
            drawCircle(Accent, 7.5.dp.toPx(), place(x, y))
        }
    }
}

/** The four parts of a curve. The lines between them can be dragged. */
@Composable
private fun RegionField(regions: Regions, histogram: List<Float>, change: (Regions) -> Unit, done: () -> Unit) {
    val now by rememberUpdatedState(regions)
    val set by rememberUpdatedState(change)
    val finished by rememberUpdatedState(done)
    val inset = 14.dp
    Canvas(
        Modifier.fillMaxSize().endsFreeOfBackSwipes().semantics { contentDescription = "Curve by its regions" }.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val edge = inset.toPx()
                val side = size.width - 2 * edge
                val at = (down.position.x - edge) / side
                val k = listOf(now.low, now.middle, now.high).let { s -> s.indices.minBy { abs(s[it] - at) }.takeIf { abs(s[it] - at) * side < 36.dp.toPx() } }
                while (true) {
                    val touch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!touch.pressed) break
                    if (k != null) set(now.split(k, (touch.position.x - edge) / side))
                    touch.consume()
                }
                finished()
            }
        },
    ) {
        val edge = inset.toPx()
        val side = size.width - 2 * edge
        curveGround(edge, histogram)
        for (s in listOf(regions.low, regions.middle, regions.high)) {
            val x = edge + s * side
            drawLine(Bright.copy(alpha = 0.7f), Offset(x, edge), Offset(x, edge + side), 1.5.dp.toPx())
            drawCircle(Color.Black.copy(alpha = 0.4f), 10.dp.toPx(), Offset(x, edge + side))
            drawCircle(Bright, 8.5.dp.toPx(), Offset(x, edge + side))
        }
        curveLine(edge, Bright, regionCurve(regions))
    }
}

private fun DrawScope.curveGround(edge: Float, histogram: List<Float>) {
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
}

private fun DrawScope.curveLine(edge: Float, color: Color, curve: (Float) -> Float) {
    val side = size.width - 2 * edge
    val line = Path().apply { for (i in 0..100) Offset(edge + i / 100f * side, edge + (1f - curve(i / 100f)) * side).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
    // a dark edge keeps the line clear on a bright sky
    drawPath(line, Color.Black.copy(alpha = 0.4f), style = Stroke(5.5.dp.toPx(), cap = StrokeCap.Round))
    drawPath(line, color, style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round))
}

/** Black starts at the left edge of the screen and white ends at the right one, where a swipe would otherwise leave the editor. */
private fun Modifier.endsFreeOfBackSwipes() =
    systemGestureExclusion { Rect(0f, it.size.height / 2f, it.size.width / 4f, it.size.height.toFloat()) }
        .systemGestureExclusion { Rect(it.size.width * 0.75f, 0f, it.size.width.toFloat(), it.size.height / 2f) }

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

