package com.xlab.camera.ui.edit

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
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.TextAction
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
    // a free shape is something someone made, and goes with the rest
    val plain = Edit(shape = if (cut.shape == "free") taken else cut.shape)
    val names = listOf("Shape", "Perspective")
    Pages(names, names[t.cropPage], listOfNotNull(names[0].takeIf { flat != Edit(shape = taken) }, names[1].takeIf { flat != cut })) {
        t.crop = CropTouch.FRAME
        t.cropPage = it
    }
    Panel {
        if (t.cropPage == 0) {
            PanelRow {
                TextAction("Turn", glyph = Glyph.TURN) { act.once(edit.copy(cut = cut.quarterTurned())) }
                for ((shape, label) in shapes) ChoicePill(label, cut.shape == shape) { source?.let { act.once(edit.copy(cut = turnedSize(it.width, it.height, cut).let { (w, h) -> cut.shaped(shape, w, h) })) } }
            }
            AdjustRow("Straighten", cut.angle, -15f..15f, String.format(Locale.US, "%.1f°", cut.angle), onDone = act.done, unit = 1f) { act.change(edit.copy(cut = cut.copy(angle = it)), "angle") }
            PanelRow {
                ChoicePill("Draw a line", t.crop == CropTouch.LINE) { t.crop = if (t.crop == CropTouch.LINE) CropTouch.FRAME else CropTouch.LINE }
                TextAction("Reset", enabled = cut != plain) { t.guides = emptyList(); act.once(edit.copy(cut = plain)) }
            }
        } else {
            PanelRow {
                for (how in Upright.entries) TextAction(how.label, enabled = source != null) {
                    t.crop = CropTouch.FRAME
                    scope.launch {
                        val lines = withContext(Dispatchers.Default) { guidesIn(source!!) }
                        nothing = lines.isEmpty()
                        if (!nothing) {
                            val made = withContext(Dispatchers.Default) { straightened(latest.cut, lines, how, source!!.width, source.height) }
                            does.once(latest.copy(cut = made))
                        }
                    }
                }
                ChoicePill("Guided", t.crop == CropTouch.GUIDES) {
                    t.guides = emptyList()
                    t.crop = if (t.crop == CropTouch.GUIDES) CropTouch.FRAME else CropTouch.GUIDES
                }
                TextAction("Reset", enabled = cut != plain) { t.guides = emptyList(); act.once(edit.copy(cut = plain)) }
            }
        }
        Hint(when {
            nothing -> "There is no straight line to go by. Draw one instead."
            t.crop == CropTouch.LINE -> "Draw along something that should be level or upright."
            t.crop == CropTouch.GUIDES -> "Draw 2 to 4 lines along walls or the horizon."
            cut.shape == "free" -> "Pull the corners or sides. Drag inside to move the frame."
            else -> "Pull the corners or sides. A side makes the shape free."
        })
        if (t.cropPage == 1) {
            Dials(geometrySliders, cut, { c, key -> act.change(edit.copy(cut = c), key) }, act.done)
            PanelRow { ChoicePill("Cut empty corners", cut.fill) { act.once(edit.copy(cut = cut.copy(fill = !cut.fill))) } }
        }
    }
}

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
