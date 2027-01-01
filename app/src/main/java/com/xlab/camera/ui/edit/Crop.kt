package com.xlab.camera.ui.edit

import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import com.xlab.camera.ui.steady
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.GlyphIcon
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Glyph
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.geometrySliders
import com.xlab.core.edit.shapes
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Guide
import com.xlab.core.render.Upright
import com.xlab.core.render.guidesIn
import com.xlab.core.render.straightened
import com.xlab.core.render.turnedSize
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a finger on the photo does while it is cut: frame it, or draw lines that should be level or upright. */
enum class CropTouch { FRAME, LINE, GUIDES }

@Composable
internal fun CropPanel(edit: PhotoEdit, taken: String, t: EditTools, source: PackedImage?, act: EditActions) = Column {
    val cut = edit.cut
    val scope = rememberCoroutineScope()
    var nothing by remember { mutableStateOf(false) }
    // finding lines takes a moment, and what was changed meanwhile must stay
    val latest by rememberUpdatedState(edit)
    val does by rememberUpdatedState(act)
    val flat = geometrySliders.values.fold(cut) { c, s -> s.set(c, s.usual) }.copy(fill = true)
    val names = listOf("Shape", "Perspective")
    Pages(names, names[t.cropPage], listOfNotNull(names[0].takeIf { flat != Edit(shape = taken) }, names[1].takeIf { flat != cut })) {
        t.crop = CropTouch.FRAME
        t.cropPage = it
    }
    Panel {
        if (t.cropPage == 0) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(Glyph.TURN, "Turn") { act.once(edit.copy(cut = cut.quarterTurned())) }
                Straighten(cut.angle, Modifier.weight(1f), act.done) { act.change(edit.copy(cut = cut.copy(angle = it)), "angle") }
                RoundButton(Glyph.LEVEL, "Draw a line", t.crop == CropTouch.LINE) { t.crop = if (t.crop == CropTouch.LINE) CropTouch.FRAME else CropTouch.LINE }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), Arrangement.spacedBy(4.dp)) {
                for ((shape, label) in shapes) ShapeTile(shape, label, cut.shape == shape, source) { source?.let { act.once(edit.copy(cut = turnedSize(it.width, it.height, cut).let { (w, h) -> cut.shaped(shape, w, h) })) } }
            }
        } else {
            PanelRow {
                for (how in Upright.entries) PanelButton(how.label, enabled = source != null) {
                    t.crop = CropTouch.FRAME
                    if (source != null) scope.launch {
                        val lines = withContext(Dispatchers.Default) { guidesIn(source) }
                        nothing = lines.isEmpty()
                        if (!nothing) {
                            val made = withContext(Dispatchers.Default) { straightened(latest.cut, lines, how, source.width, source.height) }
                            does.once(latest.copy(cut = made))
                        }
                    }
                }
                PanelButton("Guided", on = t.crop == CropTouch.GUIDES) {
                    t.guides = emptyList()
                    t.crop = if (t.crop == CropTouch.GUIDES) CropTouch.FRAME else CropTouch.GUIDES
                }
            }
        }
        // nothing is said where the frame speaks for itself
        when {
            nothing -> "There is no straight line to go by. Draw one instead."
            t.crop == CropTouch.LINE -> "Draw along something that should be level or upright."
            t.crop == CropTouch.GUIDES -> "Draw 2 to 4 lines along walls or the horizon."
            else -> null
        }?.let { Hint(it) }
        if (t.cropPage == 1) {
            Dials(geometrySliders, cut, { c, key -> act.change(edit.copy(cut = c), key) }, act.done)
            PanelRow { PanelButton("Cut empty corners", on = cut.fill) { act.once(edit.copy(cut = cut.copy(fill = !cut.fill))) } }
        }
    }
}

/** As it came, in the shape that was chosen. A free one is something someone made, and goes with the rest. */
internal fun Edit.plain(taken: String) = Edit(shape = if (shape == "free") taken else shape)

/** A round button beside the ruler. Blue while it is [on]. */
@Composable
private fun RoundButton(glyph: Glyph, name: String, on: Boolean? = null, click: () -> Unit) = Box(
    Modifier.size(48.dp).clip(CircleShape).then(if (on != null) Modifier.selectable(on, role = Role.RadioButton, onClick = click) else Modifier.clickable(role = Role.Button, onClick = click)).semantics { contentDescription = name }
        .padding(3.dp).clip(CircleShape).background(if (on == true) Accent else Raised),
    Alignment.Center,
) { GlyphIcon(glyph, Modifier.size(20.dp)) }

/** The shape itself, and its name below. It lies or stands as the photo does. */
@Composable
private fun ShapeTile(shape: String, label: String, on: Boolean, source: PackedImage?, choose: () -> Unit) = Column(
    Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Raised else Color.Transparent).selectable(on, role = Role.RadioButton, onClick = choose).widthIn(min = 56.dp).padding(horizontal = 6.dp, vertical = 8.dp),
    Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
) {
    val color = if (on) Bright else Quiet
    val wide = shape.split(":").takeIf { it.size == 2 }?.let { (a, b) -> a.toFloat() / b.toFloat() } ?: if (source != null) maxOf(source.width, source.height).toFloat() / minOf(source.width, source.height) else 4f / 3
    val stands = source != null && source.height > source.width
    Canvas(Modifier.size(26.dp)) {
        val long = size.width - 2.dp.toPx()
        val box = (long to long / wide).let { (a, b) -> if (stands) Size(b, a) else Size(a, b) }
        val dash = if (shape == "free") PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())) else null
        drawRect(color, Offset((size.width - box.width) / 2, (size.height - box.height) / 2), box, style = Stroke(1.5.dp.toPx(), pathEffect = dash))
    }
    Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
}

/** A ruler that is pulled under a mark. Two taps set it back, and a tap on the number asks for another one. */
@Composable
private fun Straighten(angle: Float, modifier: Modifier, onDone: () -> Unit, onChange: (Float) -> Unit) {
    val now by rememberUpdatedState(angle)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val touching = LocalHapticFeedback.current
    var typing by remember { mutableStateOf(false) }
    val shown = String.format(Locale.US, "%.1f°", angle)
    fun put(to: Float) { done(); change(to.coerceIn(-15f, 15f)); done() }
    Column(
        modifier.pointerInput(Unit) { detectTapGestures(onDoubleTap = { put(0f) }) }.pointerInput(Unit) {
            // a tap beside the mark is one small step to that side, as on every slider
            awaitEachGesture {
                val down = awaitFirstDown()
                val off = down.position.x - size.width / 2f
                if (abs(off) <= 24.dp.toPx()) return@awaitEachGesture
                down.consume()
                withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }?.let {
                    it.consume()
                    put((Math.round(now * 10) + if (off > 0) 1 else -1) / 10f)
                }
            }
        }.pointerInput(Unit) {
            var at = 0f
            detectHorizontalDragGestures(onDragStart = { at = now }, onDragEnd = { done() }, onDragCancel = { done() }) { touch, dx ->
                touch.consume()
                at = (at + dx / DEGREE.toPx()).coerceIn(-15f, 15f)
                // level holds on a little, so it is easy to find again
                val to = if (abs(at) < 0.25f) 0f else at
                if (to == 0f && now != 0f) touching.performHapticFeedback(HapticFeedbackType.SegmentTick)
                change(to)
            }
        }.semantics(mergeDescendants = true) {
            contentDescription = "Straighten"
            stateDescription = shown
            progressBarRangeInfo = ProgressBarRangeInfo(angle, -15f..15f)
            setProgress { put(it); true }
            customActions = listOf(CustomAccessibilityAction("Set back") { put(0f); true }, CustomAccessibilityAction("Type a number") { typing = true; true })
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(shown, Modifier.pointerInput(Unit) { detectTapGestures { typing = true } }.padding(horizontal = 14.dp, vertical = 3.dp), style = MaterialTheme.typography.bodyMedium.steady, color = if (angle == 0f) Quiet else Accent, maxLines = 1)
        Canvas(Modifier.fillMaxWidth().height(34.dp).clipToBounds()) {
            for (k in -15..15) {
                val x = center.x + (angle - k) * DEGREE.toPx()
                // fading toward the sides, as on a wheel
                val seen = (1f - abs(x - center.x) / center.x).coerceIn(0f, 1f)
                drawLine(Bright.copy(alpha = 0.75f * seen), Offset(x, 10.dp.toPx()), Offset(x, (if (k % 5 == 0) 24 else 18).dp.toPx()), 1.dp.toPx())
            }
            drawLine(Bright, Offset(center.x, 4.dp.toPx()), Offset(center.x, 28.dp.toPx()), 2.dp.toPx(), StrokeCap.Round)
        }
    }
    if (typing) NumberDialog("Straighten", angle, -15f..15f, 1f, { typing = false }) { put(it) }
}

/** How far the ruler is pulled for one degree. */
private val DEGREE = 11.dp

internal fun Touching.cropTouch(): PhotoTool? = when (t.crop) {
    CropTouch.FRAME -> framing()
    CropTouch.LINE -> line { a, b ->
        val turn = Math.toDegrees(atan2((b.y - a.y) / shape, b.x - a.x).toDouble()).toFloat()
        // the nearest of level and upright is what was meant
        val off = ((turn + 45f + 360f) % 90f) - 45f
        t.crop = CropTouch.FRAME
        act.once(edit.copy(cut = edit.cut.copy(angle = (edit.cut.angle - off).coerceIn(-15f, 15f))))
    }
    CropTouch.GUIDES -> line({ seen -> for (g in t.guides) edged(seen.at(view(g.from)), seen.at(view(g.to)), Accent) }) { a, b ->
        val upright = abs(b.y - a.y) / shape > abs(b.x - a.x)
        // said for the original, where a quarter turn makes level lines upright
        t.guides = (t.guides + Guide(original(a), original(b), if (edit.cut.quarter % 2 == 0) upright else !upright)).takeLast(4)
        if (t.guides.size > 1) act.once(edit.copy(cut = straightened(edit.cut, t.guides, Upright.FULL, w, h)))
    }
}

/** The corners and sides of the frame, and what is cut off in the dark. One finger pulls them, or moves the frame from inside. */
private fun Touching.framing(): PhotoTool {
    val (wide, high) = turnedSize(w, h, edit.cut)
    val box = edit.cut.box(wide, high)
    fun put(cut: Edit) = act.change(edit.copy(cut = cut), "frame")
    fun at(right: Int, down: Int) = Offset(if (right < 0) box.left else if (right > 0) box.right else box.x, if (down < 0) box.top else if (down > 0) box.bottom else box.y)
    fun over() { t.grab = null; act.done() }
    fun step(name: String, to: () -> Edit) = name to { act.done(); put(to()); act.done() }
    return PhotoTool(
        { p, _, near ->
            // how far a finger is from a corner, or from anywhere along a side
            fun off(right: Int, down: Int): Float {
                val c = at(right, down)
                val x = if (right == 0) p.x.coerceIn(box.left, box.right) else c.x
                val y = if (down == 0) p.y.coerceIn(box.top, box.bottom) else c.y
                return hypot(p.x - x, (p.y - y) / shape)
            }
            // in a small frame there is still a middle to move it by
            val reach = minOf(near, box.width / 3, box.height / shape / 3).coerceAtLeast(near / 2)
            val held = corners.filter { (a, b) -> off(a, b) <= reach }.minByOrNull { (a, b) -> off(a, b) } ?: sides.filter { (a, b) -> off(a, b) <= reach }.minByOrNull { (a, b) -> off(a, b) }
            val inside = p.x in box.left..box.right && p.y in box.top..box.bottom
            if (held == null && !inside) false else {
                val from = if (held == null) Offset(box.x, box.y) else at(held.first, held.second)
                val c = edit.cut
                // where it began, so a second finger finds the way back, and how far the finger is from what it holds
                t.framed = c
                t.grab = Grab(if (held == null) "all" else "${held.first} ${held.second}", from - p)
                true
            }
        },
        { p ->
            t.grab?.let { g ->
                val to = p + g.at
                if (g.what == "all") put(edit.cut.placed(to.x, to.y, wide, high))
                else g.what.split(" ").map { it.toInt() }.let { (a, b) -> put(edit.cut.pulled(a, b, to.x, to.y, wide, high)) }
            }
        },
        ::over, { t.framed?.let(::put); over() },
        buildList {
            for ((name, side) in listOf("left" to (-1 to 0), "right" to (1 to 0), "top" to (0 to -1), "bottom" to (0 to 1))) for ((word, by) in listOf("Cut more off the $name" to -0.05f, "Cut less off the $name" to 0.05f))
                add(step(word) { at(side.first, side.second).let { edit.cut.pulled(side.first, side.second, it.x + side.first * by, it.y + side.second * by, wide, high) } })
            for ((name, by) in listOf("left" to Offset(-0.05f, 0f), "right" to Offset(0.05f, 0f), "up" to Offset(0f, -0.05f), "down" to Offset(0f, 0.05f)))
                add(step("Move the frame $name") { edit.cut.placed(box.x + by.x, box.y + by.y, wide, high) })
        },
        beside = true,
    ) { seen ->
        val a = seen.at(Offset(box.left, box.top))
        val b = seen.at(Offset(box.right, box.bottom))
        val from = seen.at(Offset.Zero)
        val to = seen.at(Offset(1f, 1f))
        val dark = Color.Black.copy(alpha = 0.62f)
        drawRect(dark, from, Size(to.x - from.x, a.y - from.y))
        drawRect(dark, Offset(from.x, b.y), Size(to.x - from.x, to.y - b.y))
        drawRect(dark, Offset(from.x, a.y), Size(a.x - from.x, b.y - a.y))
        drawRect(dark, Offset(b.x, a.y), Size(to.x - b.x, b.y - a.y))
        for (k in 1..2) {
            val line = Color.White.copy(alpha = 0.4f)
            val x = a.x + (b.x - a.x) * k / 3
            val y = a.y + (b.y - a.y) * k / 3
            drawLine(line, Offset(x, a.y), Offset(x, b.y), 1.dp.toPx())
            drawLine(line, Offset(a.x, y), Offset(b.x, y), 1.dp.toPx())
        }
        drawRect(Bright, a, Size(b.x - a.x, b.y - a.y), style = Stroke(1.5.dp.toPx()))
        // thick where it can be held, just outside of what is kept
        val out = 2.dp.toPx()
        val long = minOf(20.dp.toPx(), (b.x - a.x) / 4, (b.y - a.y) / 4)
        val thick = 4.dp.toPx()
        for ((right, down) in corners) {
            val c = Offset(if (right < 0) a.x - out else b.x + out, if (down < 0) a.y - out else b.y + out)
            drawLine(Bright, c, c - Offset(right * long, 0f), thick, StrokeCap.Round)
            drawLine(Bright, c, c - Offset(0f, down * long), thick, StrokeCap.Round)
        }
        for ((right, down) in sides) {
            val c = Offset(if (right < 0) a.x - out else if (right > 0) b.x + out else (a.x + b.x) / 2, if (down < 0) a.y - out else if (down > 0) b.y + out else (a.y + b.y) / 2)
            val along = if (right == 0) Offset(long / 2, 0f) else Offset(0f, long / 2)
            drawLine(Bright, c - along, c + along, thick, StrokeCap.Round)
        }
    }
}

private val corners = listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1)
private val sides = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
