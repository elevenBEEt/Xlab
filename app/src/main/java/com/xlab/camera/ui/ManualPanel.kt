package com.xlab.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.xlab.core.camera.Limits
import com.xlab.core.camera.Manual
import com.xlab.core.camera.isoSteps
import com.xlab.core.camera.shutterSteps
import com.xlab.core.camera.shutterText
import com.xlab.core.night.Shot
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ln

/** What this camera lets someone set by hand. */
data class ManualReach(
    val limits: Limits = Limits(50, 6400, 100_000L, 30_000_000_000L),
    /** Android's numbers for the presets it has. */
    val whiteBalances: List<Int> = listOf(1, 2, 3, 5, 6, 8),
    /** In diopters, 0 when the lens cannot be set by hand. */
    val nearest: Float = 10f,
    val knowsDistance: Boolean = true,
    /** The exposure of the live picture, where a slider starts. */
    val reading: () -> Shot? = { null },
)

/** Android's numbers, from warm lamps to blue shade. */
private val balances = listOf(2 to "Lamp", 4 to "Warm tube", 3 to "Tube", 5 to "Sun", 6 to "Cloudy", 8 to "Shade", 7 to "Dusk")

fun focusText(diopters: Float, reach: ManualReach): String = when {
    diopters < 0.05f -> "Far"
    !reach.knowsDistance -> "${Math.round(100 * diopters / reach.nearest)} % near"
    diopters > 1f -> "${Math.round(100 / diopters)} cm"
    else -> String.format(Locale.US, "%.1f m", 1 / diopters)
}

private fun <T : Number> nearestTo(steps: List<T>, value: Double) = steps.indices.minBy { abs(ln(steps[it].toDouble() / value)) }

/** What can be set by hand. Tapping one opens its slider or its choices, and Auto gives it back to the camera. */
@Composable
fun ManualPanel(m: Manual, reach: ManualReach, onChange: (Manual) -> Unit) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val soft = Modifier.clip(RoundedCornerShape(18.dp)).background(Ink.copy(alpha = 0.6f))
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        val start = remember(open) { reach.reading() }
        when (open) {
            "Shutter" -> {
                val steps = remember(reach.limits) { shutterSteps(reach.limits) }
                val at = nearestTo(steps, (m.exposureNs ?: start?.exposureNs ?: 16_666_667L).toDouble())
                Steps("Shutter time", soft, at, steps.size, m.exposureNs == null, { onChange(m.copy(exposureNs = null)) }) { onChange(m.copy(exposureNs = steps[it])) }
            }
            "ISO" -> {
                val steps = remember(reach.limits) { isoSteps(reach.limits) }
                val at = nearestTo(steps, (m.iso ?: start?.iso ?: 100).toDouble())
                Steps("ISO", soft, at, steps.size, m.iso == null, { onChange(m.copy(iso = null)) }) { onChange(m.copy(iso = steps[it])) }
            }
            "Light" -> Row(soft.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp), Arrangement.spacedBy(6.dp)) {
                ChoicePill("Auto", m.whiteBalance == null) { onChange(m.copy(whiteBalance = null)) }
                balances.filter { it.first in reach.whiteBalances }.forEach { (mode, name) -> ChoicePill(name, m.whiteBalance == mode) { onChange(m.copy(whiteBalance = mode)) } }
            }
            "Focus" -> Row(soft.fillMaxWidth().padding(start = 18.dp, end = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                ThinSlider("Focus distance", m.focus ?: 0f, 0f..reach.nearest, Modifier.weight(1f), color = Signal) { onChange(m.copy(focus = it)) }
                ChoicePill("Auto", m.focus == null) { onChange(m.copy(focus = null)) }
            }
        }
        if (open == "Frames") Row(soft.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(6.dp), Arrangement.spacedBy(6.dp)) {
            ChoicePill("Auto", !m.oneFrame) { onChange(m.copy(oneFrame = false)) }
            ChoicePill("One frame", m.oneFrame) { onChange(m.copy(oneFrame = true)) }
        }
        // the largest letters need more room than five columns have
        val wide = LocalDensity.current.fontScale > 1.3f
        Row(if (wide) soft.fillMaxWidth().horizontalScroll(rememberScrollState()) else soft.fillMaxWidth()) {
            @Composable fun part(name: String, value: String?) = Column(
                (if (wide) Modifier.widthIn(min = 72.dp).padding(horizontal = 8.dp) else Modifier.weight(1f)).selectable(open == name, role = Role.Tab) { open = if (open == name) null else name }.heightIn(min = 50.dp).padding(vertical = 7.dp),
                Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Text(name, style = MaterialTheme.typography.labelMedium, color = if (open == name) Bright else Quiet)
                Text(value ?: "Auto", style = MaterialTheme.typography.labelLarge, color = if (value != null) Signal else Bright, maxLines = 1)
            }
            part("Shutter", m.exposureNs?.let(::shutterText))
            part("ISO", m.iso?.toString())
            part("Light", balances.find { it.first == m.whiteBalance }?.second)
            if (reach.nearest > 0f) part("Focus", m.focus?.let { focusText(it, reach) })
            part("Frames", if (m.oneFrame) "One" else null)
        }
    }
}

@Composable
private fun Steps(name: String, modifier: Modifier, at: Int, count: Int, automatic: Boolean, onAuto: () -> Unit, onChange: (Int) -> Unit) =
    Row(modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { ThinSlider(name, at.toFloat(), 0f..count - 1f, color = Signal) { onChange(Math.round(it)) } }
        ChoicePill("Auto", automatic, onClick = onAuto)
    }
