package com.xlab.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xlab.core.look.Correction
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import com.xlab.core.settings.Kind
import com.xlab.core.settings.Spec
import com.xlab.core.settings.specs
import java.util.Locale

// No tint anywhere in the interface: a colored frame changes how the eye reads the picture.
val Ink = Color.Black
val Raised = Color(0xFF1F1F1F)
val Track = Color(0xFF4A4A4A)
val Quiet = Color(0xFFA6A6A6)
val Bright = Color.White
/** Only ever means "straight" or "focused". */
val Signal = Color(0xFFFFD34E)

@Composable
fun XlabTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Bright, onPrimary = Ink, background = Ink, surface = Ink, onSurface = Bright, onBackground = Bright, onSurfaceVariant = Quiet,
    ),
    typography = Typography(
        headlineMedium = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.5).sp),
        titleMedium = TextStyle(fontSize = 19.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.sp),
        bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 19.sp),
        labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
        labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
    ),
    content = content,
)

/** Skin, leaf, sky, red, grey: what a look does is easiest to see on these. */
private val patches = listOf(
    floatArrayOf(0.80f, 0.59f, 0.47f), floatArrayOf(0.36f, 0.48f, 0.20f), floatArrayOf(0.36f, 0.56f, 0.80f),
    floatArrayOf(0.76f, 0.20f, 0.17f), floatArrayOf(0.62f, 0.62f, 0.62f),
)

/** Finds the color table of a look that has one. */
val LocalTables = staticCompositionLocalOf<(Look) -> CubeLut?> { { null } }

@Composable
fun rememberPatches(look: Look): List<Color> {
    val tables = LocalTables.current
    return remember(look) { patchColors(bakeLook(look, Correction(), tables(look), 9)) }
}

private fun patchColors(lut: CubeLut): List<Color> {
    return patches.map { p -> FloatArray(3).also { lut.sample(p[0], p[1], p[2], it) }.let { Color(it[0], it[1], it[2]) } }
}

@Composable
fun PatchStrip(look: Look, modifier: Modifier = Modifier) = Row(modifier) {
    rememberPatches(look).forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) }
}

/** Plain text that acts. At least 48 dp tall for thumbs. */
@Composable
fun TextAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 12.dp),
    contentAlignment = Alignment.Center,
) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) Bright else Track) }

@Composable
fun FilledAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.clip(RoundedCornerShape(24.dp)).background(if (enabled) Bright else Track)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 22.dp),
    contentAlignment = Alignment.Center,
) { Text(text, style = MaterialTheme.typography.labelLarge, color = Ink) }

@Composable
fun ScreenTitle(title: String, onBack: () -> Unit) = Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    TextAction("Back", onClick = onBack)
    Text(title, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, onDone: () -> Unit = {}, onChange: (Float) -> Unit) {
    val state = remember(range.start, range.endInclusive) { SliderState(value, trackRange = range) }
    state.value = value
    Slider(
        state, onValueChange = onChange, onValueChangeFinished = onDone, modifier = modifier.semantics { contentDescription = label },
        thumb = { Box(Modifier.size(18.dp).clip(CircleShape).background(Bright)) },
        track = {
            val part = ((value - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
            Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(Track)) {
                Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(Bright))
            }
        },
    )
}

@Composable
fun SliderRow(title: String, help: String, value: Float, range: ClosedFloatingPointRange<Float>, whole: Boolean = false, onDone: (Float) -> Unit) {
    var now by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(if (whole) Math.round(now).toString() else String.format(Locale.US, "%.2f", now), style = MaterialTheme.typography.bodyLarge)
        }
        if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
        ThinSlider(title, now, range, onDone = { onDone(if (whole) Math.round(now).toFloat() else now) }) { now = it }
    }
}

@Composable
fun ToggleRow(title: String, help: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
    }
    Switch(on, onCheckedChange = null, colors = SwitchDefaults.colors(
        checkedThumbColor = Ink, checkedTrackColor = Bright, uncheckedThumbColor = Quiet, uncheckedTrackColor = Raised, uncheckedBorderColor = Track,
    ))
}

@Composable
fun Segments(options: List<Pair<String, String>>, chosen: String, modifier: Modifier = Modifier, enabled: (String) -> Boolean = { true }, onChoose: (String) -> Unit) = Row(
    modifier.clip(RoundedCornerShape(20.dp)).background(Raised).padding(3.dp),
) {
    options.forEach { (value, label) ->
        val on = value == chosen
        Box(
            Modifier.clip(RoundedCornerShape(17.dp)).background(if (on) Bright else Color.Transparent)
                .selectable(on, enabled = enabled(value), role = Role.RadioButton) { onChoose(value) }.heightIn(min = 38.dp).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = MaterialTheme.typography.labelLarge, color = if (on) Ink else if (enabled(value)) Bright else Track) }
    }
}

fun optionsOf(key: String): List<Pair<String, String>> = (specs.first { it.key == key }.kind as Kind.Choice).options

@Composable
fun SettingRow(spec: Spec, value: String, onChange: (String) -> Unit) {
    when (val kind = spec.kind) {
        Kind.Toggle -> ToggleRow(spec.title, spec.help, value == "true") { onChange(it.toString()) }
        is Kind.Slider -> SliderRow(spec.title, spec.help, value.toFloat(), kind.from..kind.to, kind.whole) {
            onChange(if (kind.whole) it.toInt().toString() else it.toString())
        }
        is Kind.Choice -> Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Text(spec.title, style = MaterialTheme.typography.bodyLarge)
            Text(spec.help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
            Segments(kind.options, value, Modifier.padding(top = 10.dp), onChoose = onChange)
        }
        Kind.Hidden -> Unit
    }
}
