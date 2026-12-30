package com.xlab.camera.ui.edit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Ink
import com.xlab.camera.ui.PanelSurface
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.Curves
import com.xlab.core.edit.Points
import com.xlab.core.edit.moved
import com.xlab.core.edit.shown
import com.xlab.core.edit.withPoint
import com.xlab.core.edit.without
import com.xlab.core.look.curveThrough
import kotlin.math.hypot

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
