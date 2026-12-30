package com.xlab.camera.ui.edit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.GlyphAction
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.camera.ui.Track
import com.xlab.camera.ui.steady
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Dial
import com.xlab.core.edit.Slider
import com.xlab.core.edit.shown
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.withTimeoutOrNull

/** With the largest letters a name, its slider and its number no longer fit side by side. */
@Composable
internal fun lettersAreLarge() = LocalDensity.current.fontScale > 1.5f

/**
 * A slider with its name and number in one line. It moves by dragging, wherever the finger starts, so scrolling past it changes nothing.
 * A tap beside the knob is one small step, two taps on it or on the name set it back to [usual], and a tap on the number asks for another one.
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
    var typing by remember { mutableStateOf(false) }
    val span = range.endInclusive - range.start
    // the smallest one that shows in the number
    val step = if (unit == 100f) 0.01f else if (span > 100f) 1f else if (span > 20f) 0.1f else 0.05f
    val touching = LocalHapticFeedback.current
    fun reset() {
        done()
        change(usual)
        done()
    }
    val label = @Composable { modifier: Modifier -> Text(name, modifier, style = MaterialTheme.typography.bodyMedium, color = Bright.copy(alpha = 0.82f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    val number = @Composable { modifier: Modifier -> Text(shown, modifier.pointerInput(Unit) { detectTapGestures { typing = true } }.padding(vertical = if (above) 3.dp else if (lettersAreLarge()) 5.dp else 10.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelLarge.steady, color = if (value == usual) Bright else Accent, maxLines = 1) }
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
                // A tap beside the knob is one small step toward it, at once, so several can follow quickly. On the knob two taps set it back,
                // which the whole row sees to. A list that still moves takes the tap that stops it for itself, and a finger that rested to see
                // something is no tap. It can still drag.
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val knob = 9.dp.toPx() + (now - range.start) / span * (size.width - 18.dp.toPx())
                    if (abs(down.position.x - knob) <= 18.dp.toPx()) return@awaitEachGesture
                    down.consume()
                    withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }?.let {
                        it.consume()
                        done()
                        // counted from the start, so as many steps back lead exactly there
                        change((usual + Math.round((now - usual) / step + if (down.position.x > knob) 1 else -1) * step).coerceIn(range.start, range.endInclusive))
                        done()
                    }
                }
            }.pointerInput(range.start, range.endInclusive) {
                var at = 0f
                detectHorizontalDragGestures(onDragStart = { at = now }, onDragEnd = { done() }, onDragCancel = { done() }) { touch, dx ->
                    touch.consume()
                    at = (at + dx / (size.width - 18.dp.toPx()) * span).coerceIn(range.start, range.endInclusive)
                    // the start holds on a little, so it is easy to find again
                    val to = if (abs(at - usual) < span * 0.008f) usual else at
                    if (to == usual && now != usual) touching.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    change(to)
                }
            },
        ) {
            val inset = 9.dp.toPx()
            val y = size.height / 2
            fun x(v: Float) = inset + (v - range.start) / span * (size.width - 2 * inset)
            if (track != null) drawLine(Brush.horizontalGradient(track, inset, size.width - inset), Offset(inset, y), Offset(size.width - inset, y), 4.dp.toPx(), StrokeCap.Round)
            else drawLine(Track, Offset(inset, y), Offset(size.width - inset, y), 3.dp.toPx(), StrokeCap.Round)
            // the line starts where the slider changes nothing
            val from = if (range.start < 0f) 0f else usual
            if (value != from && track == null) drawLine(Accent, Offset(x(from), y), Offset(x(value), y), 3.dp.toPx(), StrokeCap.Round)
            if (from > range.start) drawLine(Quiet, Offset(x(from), y - 5.dp.toPx()), Offset(x(from), y + 5.dp.toPx()), 1.5.dp.toPx(), StrokeCap.Round)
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
        Row(Modifier.fillMaxWidth().then(if (above) Modifier.offset(y = 5.dp) else Modifier), verticalAlignment = Alignment.CenterVertically) {
            label(Modifier.weight(1f))
            number(Modifier.widthIn(min = 56.dp))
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
    if (typing) NumberDialog(name, value, range, unit, { typing = false }) { done(); change(it); done() }
}

/** Asks for a number, as it is shown for this [value]. */
@Composable
internal fun NumberDialog(name: String, value: Float, range: ClosedFloatingPointRange<Float>, unit: Float, close: () -> Unit, set: (Float) -> Unit) {
    val rounded = String.format(Locale.US, if (unit >= 100f) "%.0f" else "%.2f", value * unit)
    TypeDialog(name, rounded, KeyboardType.Text, "Set", close) { text ->
        close()
        // what is no number changes nothing, and neither does the one that was there, as it is rounded
        if (text != rounded) text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() }?.let { set((it / unit).coerceIn(range.start, range.endInclusive)) }
    }
}

/** Asks for one line of text. */
@Composable
internal fun TypeDialog(title: String, start: String, keys: KeyboardType, action: String, close: () -> Unit, use: (String) -> Unit) {
    val text = rememberTextFieldState(start)
    val cursor = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text(title) },
        text = {
            LaunchedEffect(Unit) {
                text.edit { selection = TextRange(0, length) }
                cursor.requestFocus()
            }
            OutlinedTextField(
                text, Modifier.fillMaxWidth().focusRequester(cursor), inputTransformation = InputTransformation.maxLength(30), lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(keyboardType = keys), shape = RoundedCornerShape(16.dp),
            )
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
)

/** Every slider that has something to do now. [hold] is told which one a finger rests on, for those in [holds]. */
@Composable
fun <T> Dials(dials: Map<String, Dial<T>>, now: T, change: (T, String) -> Unit, done: () -> Unit, holds: Set<String> = emptySet(), hold: (String?) -> Unit = {}) {
    for ((key, d) in dials) if (d.needed(now)) key(key) {
        val v = d.get(now)
        AdjustRow(d.label, v, d.range, d.shown(v), d.usual, done, if (d.range.endInclusive > 1.6f) 1f else 100f, tracks[key], onHold = if (key in holds) { on -> hold(key.takeIf { on }) } else null) { change(d.set(now, it), key) }
    }
}

/** A tool made of sliders, and [below] them whatever it still has to say. */
@Composable
fun SlidersPanel(sliders: Map<String, Slider>, adjust: Adjust, change: (Adjust, String) -> Unit, done: () -> Unit, holds: Set<String> = emptySet(), hold: (String?) -> Unit = {}, below: @Composable () -> Unit = {}) = Panel {
    Dials(sliders, adjust, change, done, holds, hold)
    below()
}

/** A tool that can need more room than there is scrolls. */
@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content)

/** Buttons and choices above the sliders, as many as there are. */
@Composable
internal fun PanelRow(content: @Composable RowScope.() -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    val back = LocalWayBack.current
    if (back != null) GlyphAction(Glyph.BACK, "Back to ${back.to}", Modifier.padding(start = 4.dp), onClick = back.go)
    Row(
        Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = if (back != null) 2.dp else 14.dp, end = 14.dp, top = 3.dp, bottom = 3.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically, content,
    )
}

/** Pages of a panel, side by side. The ones where something was changed have a dot. */
@Composable
internal fun Pages(names: List<String>, chosen: String, changed: List<String>, choose: (Int) -> Unit) = Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
    names.forEachIndexed { k, name ->
        val on = name == chosen
        Box(Modifier.clip(RoundedCornerShape(10.dp)).selectable(on, role = Role.RadioButton) { choose(k) }.heightIn(min = 44.dp).padding(horizontal = 12.dp), Alignment.Center) {
            Text(name, style = MaterialTheme.typography.labelLarge, color = if (on) Bright else Quiet, maxLines = 1)
            if (on) Box(Modifier.matchParentSize(), Alignment.BottomCenter) { Box(Modifier.size(26.dp, 2.dp).clip(CircleShape).background(Accent)) }
            if (name in changed) Box(Modifier.matchParentSize(), Alignment.TopEnd) { ChangedDot("$name is changed", Modifier.offset(x = 9.dp, y = 7.dp)) }
        }
    }
}

/** Where a tool was opened from, as the curve from the light. */
internal class WayBack(val to: String, val go: () -> Unit)
internal val LocalWayBack = compositionLocalOf<WayBack?> { null }

/** A line that says what can be done. */
@Composable
internal fun Hint(text: String) = Text(text, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), color = Quiet, style = MaterialTheme.typography.bodySmall)
