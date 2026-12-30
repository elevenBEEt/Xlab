package com.xlab.camera.ui.edit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Grading
import com.xlab.core.edit.Shade
import com.xlab.core.edit.gradingSliders
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private class Wheel(val name: String, val get: (Grading) -> Shade, val set: (Grading, Shade) -> Grading)

private val wheels = listOf(
    Wheel("Shadows", { it.shadows }) { g, s -> g.copy(shadows = s) }, Wheel("Midtones", { it.middle }) { g, s -> g.copy(middle = s) },
    Wheel("Highlights", { it.highlights }) { g, s -> g.copy(highlights = s) }, Wheel("Global", { it.all }) { g, s -> g.copy(all = s) },
)

/** Colors for the dark, the middle and the bright parts of a photo, and for all of it. */
@Composable
fun GradingPanel(adjust: Adjust, chosen: Int, choose: (Int) -> Unit, change: (Adjust, String) -> Unit, done: () -> Unit) = Panel {
    val g = adjust.grading
    PanelRow {
        wheels.forEachIndexed { k, w ->
            Box {
                ChoicePill(w.name, k == chosen) { choose(k) }
                if (!w.get(g).nothing) ChangedDot("${w.name} is changed", Modifier.align(Alignment.TopEnd))
            }
        }
        TextAction("Reset", enabled = g != Grading()) { done(); change(adjust.copy(grading = Grading()), "wheels.reset"); done() }
    }
    val w = wheels[chosen]
    val s = w.get(g)
    fun set(to: Shade, what: String) = change(adjust.copy(grading = w.set(g, to)), "wheel.$chosen.$what")
    val sliders = @Composable {
        AdjustRow("Luminance", s.light, -1f..1f, hundred(s.light), onDone = done, above = true, track = listOf(Color.Black, Color.White)) { set(s.copy(light = it), "light") }
        AdjustRow("Hue", s.hue, 0f..360f, "${Math.round(s.hue)}°", onDone = done, above = true, unit = 1f, track = List(7) { Color.hsv(it * 60f % 360f, 0.7f, 0.9f) }) { set(s.copy(hue = it), "color") }
        AdjustRow("Saturation", s.saturation, 0f..1f, "${Math.round(s.saturation * 100)}", onDone = done, above = true) { set(s.copy(saturation = it), "color") }
    }
    if (lettersAreLarge()) {
        Box(Modifier.fillMaxWidth().padding(8.dp), Alignment.Center) { ColorWheel(w.name, s, { set(it, "color") }, done) }
        sliders()
    } else Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.padding(start = 16.dp)) { ColorWheel(w.name, s, { set(it, "color") }, done) }
        Column(Modifier.weight(1f)) { sliders() }
    }
    Dials(gradingSliders, adjust, change, done)
}

/** The further from the middle, the more of the color. Two taps take it away. */
@Composable
private fun ColorWheel(name: String, shade: Shade, change: (Shade) -> Unit, done: () -> Unit) {
    val now by rememberUpdatedState(shade)
    val set by rememberUpdatedState(change)
    val finished by rememberUpdatedState(done)
    val ring = 10.dp
    Canvas(
        Modifier.size(132.dp).semantics {
            contentDescription = "$name color wheel"
            stateDescription = "Hue ${Math.round(shade.hue)}, saturation ${Math.round(shade.saturation * 100)}"
        }.pointerInput(name) {
            var last = 0L
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val twice = down.uptimeMillis - last < viewConfiguration.doubleTapTimeoutMillis
                last = down.uptimeMillis
                if (twice) {
                    finished()
                    set(now.copy(saturation = 0f))
                    finished()
                    return@awaitEachGesture
                }
                val start = now
                val r = size.width / 2f - ring.toPx()
                val from = Offset((start.saturation * cos(Math.toRadians(start.hue.toDouble()))).toFloat(), (-start.saturation * sin(Math.toRadians(start.hue.toDouble()))).toFloat())
                while (true) {
                    val touch = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    if (!touch.pressed) break
                    // the dot moves as the finger does, so it is not hidden under it
                    val d = touch.position - down.position
                    if (d.getDistance() > 1f) {
                        val x = from.x + d.x / r
                        val y = from.y + d.y / r
                        val far = hypot(x, y).coerceAtMost(1f)
                        set(now.copy(hue = ((Math.toDegrees(atan2(-y, x).toDouble()) + 360) % 360).toFloat(), saturation = if (far < 0.03f) 0f else far))
                    }
                    touch.consume()
                }
                finished()
            }
        },
    ) {
        val r = size.width / 2 - ring.toPx()
        // hues run against the clock, as on every wheel
        drawCircle(Brush.sweepGradient(List(13) { Color.hsv((360f - it * 30f) % 360f, 0.85f, 0.85f) }), r)
        drawCircle(Brush.radialGradient(listOf(Color(0xFF8C8C8C), Color(0x008C8C8C)), radius = r), r)
        val a = shade.hue / 180f * PI.toFloat()
        val at = center + Offset(cos(a), -sin(a)) * (r * shade.saturation)
        drawCircle(Color.Black.copy(alpha = 0.5f), 10.dp.toPx(), at)
        drawCircle(Bright, 8.5.dp.toPx(), at)
        drawCircle(if (shade.saturation == 0f) Quiet else Color.hsv(shade.hue % 360f, 0.85f, 0.85f), 6.dp.toPx(), at)
    }
}
