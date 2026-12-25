package com.xlab.camera.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// No tint anywhere in the interface: a colored frame changes how the eye reads the picture.
val Ink = Color.Black
val Raised = Color(0xFF1F1F1F)
val Track = Color(0xFF4A4A4A)
val Quiet = Color(0xFFA6A6A6)
val Bright = Color.White

/** Groups of rows lie on this, one small step above the frame. */
val CardSurface = Color(0xFF141414)

/** The thinnest line that still separates. */
val Hairline = Color.White.copy(alpha = 0.08f)

/** Only ever means "straight", "focused" or "hot". */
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

/** The few icons of the app, drawn as lines so they stay crisp at any size. */
enum class Glyph { FLASH_ON, FLASH_OFF, TIMER, SETTINGS, BACK, SEARCH, CHECK, STAR, LOCK }

@Composable
fun GlyphIcon(glyph: Glyph, modifier: Modifier = Modifier, color: Color = Bright) = Canvas(modifier.size(18.dp)) {
    // everything is laid out on a square of 24
    val unit = size.minDimension / 24f
    fun at(x: Float, y: Float) = Offset(x * unit, y * unit)
    fun path(vararg points: Float, close: Boolean = false) = Path().apply {
        for (i in points.indices step 2) at(points[i], points[i + 1]).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) }
        if (close) close()
    }
    val line = Stroke(1.8f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val bolt = path(13.5f, 2.5f, 5f, 13.5f, 11.2f, 13.5f, 10.2f, 21.5f, 19f, 10f, 12.6f, 10f, close = true)
    when (glyph) {
        Glyph.FLASH_ON -> drawPath(bolt, color)
        Glyph.FLASH_OFF -> {
            drawPath(bolt, color, style = line)
            drawPath(path(4f, 4f, 20f, 20f), color, style = line)
        }
        Glyph.TIMER -> {
            drawCircle(color, 8f * unit, at(12f, 13.5f), style = line)
            drawPath(path(12f, 13.5f, 12f, 9f), color, style = line)
            drawPath(path(9.5f, 2.5f, 14.5f, 2.5f), color, style = line)
        }
        Glyph.SETTINGS -> {
            val teeth = FloatArray(8 * 4 * 2)
            for (tooth in 0 until 8) listOf(-0.27f to 7.3f, -0.17f to 9.8f, 0.17f to 9.8f, 0.27f to 7.3f).forEachIndexed { k, (turn, reach) ->
                val angle = tooth * PI.toFloat() / 4f + turn
                teeth[(tooth * 4 + k) * 2] = 12f + reach * sin(angle)
                teeth[(tooth * 4 + k) * 2 + 1] = 12f - reach * cos(angle)
            }
            drawPath(path(*teeth, close = true), color, style = line)
            drawCircle(color, 3f * unit, at(12f, 12f), style = line)
        }
        Glyph.BACK -> drawPath(path(15f, 5f, 8f, 12f, 15f, 19f), color, style = line)
        Glyph.SEARCH -> {
            drawCircle(color, 6.5f * unit, at(10.5f, 10.5f), style = line)
            drawPath(path(15.3f, 15.3f, 20.5f, 20.5f), color, style = line)
        }
        Glyph.STAR -> drawPath(path(*FloatArray(20) {
            val angle = it / 2 * PI.toFloat() / 5f
            val reach = if (it / 2 % 2 == 0) 10f else 4.4f
            if (it % 2 == 0) 12f + reach * sin(angle) else 12.6f - reach * cos(angle)
        }, close = true), color)
        Glyph.LOCK -> {
            drawPath(path(5.5f, 11f, 18.5f, 11f, 18.5f, 20f, 5.5f, 20f, close = true), color, style = line)
            drawPath(path(8f, 11f, 8f, 7f, 10f, 4.2f, 14f, 4.2f, 16f, 7f, 16f, 11f), color, style = line)
        }
        Glyph.CHECK -> drawPath(path(5f, 12.5f, 10f, 17.5f, 19f, 7f), color, style = Stroke(2.6f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** The pill you see is 36 dp tall, the area a thumb can hit at least 48. */
@Composable
private fun Pill(tone: Color, ink: Color, text: String?, glyph: Glyph?, modifier: Modifier, enabled: Boolean, inset: Dp, onClick: () -> Unit) = Box(
    modifier.clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
    contentAlignment = Alignment.Center,
) {
    Row(
        Modifier.clip(CircleShape).background(tone).heightIn(min = 36.dp).padding(horizontal = inset),
        Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (glyph != null) GlyphIcon(glyph, color = ink)
        if (text != null) Text(text, style = MaterialTheme.typography.labelLarge, color = ink, maxLines = 1)
    }
}

/** A quiet button. On a surface of its own [tone] it is plain text. */
@Composable
fun TextAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, glyph: Glyph? = null, tone: Color = Raised, onClick: () -> Unit) =
    Pill(tone, if (enabled) Bright else Track, text, glyph, modifier, enabled, 14.dp, onClick)

/** The one button on a page that matters most. */
@Composable
fun FilledAction(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Pill(if (enabled) Bright else Track, Ink, text, null, modifier, enabled, 20.dp, onClick)

/** Shows a state and changes it. White while [active]. [description] says in words what icon and text show. */
@Composable
fun StatusPill(text: String?, description: String, modifier: Modifier = Modifier, glyph: Glyph? = null, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    Pill(
        if (active && enabled) Bright else Raised, if (!enabled) Track else if (active) Ink else Bright, text, glyph,
        modifier.semantics { contentDescription = description }, enabled, if (text == null) 9.dp else 12.dp, onClick,
    )

/** One of several choices in a row that can be scrolled. */
@Composable
fun ChoicePill(text: String, chosen: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.clip(CircleShape).background(if (chosen) Bright else Raised).selectable(chosen, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 38.dp).padding(horizontal = 14.dp),
    Alignment.Center,
) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (chosen) Ink else Bright, maxLines = 1) }

@Composable
fun ScreenTitle(title: String, onBack: () -> Unit, end: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction("Back", glyph = Glyph.BACK, tone = Color.Transparent, onClick = onBack)
        Text(title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        end()
    }

/** Rows that belong together. */
@Composable
fun CardGroup(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardSurface), content = content)

/** Between two rows of a [CardGroup]. */
@Composable
fun RowLine(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(Hairline))

/** The name above a [CardGroup]. */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) = Text(
    text.uppercase(Locale.US), modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
    color = Quiet, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, letterSpacing = 1.sp,
)

/** A row of a [CardGroup] that does something. */
@Composable
fun ActionRow(title: String, help: String = "", enabled: Boolean = true, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
    Arrangement.Center,
) {
    Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Bright else Track)
    if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
}

/** With [tick] a small mark shows where zero is, on sliders that go both ways. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, onDone: () -> Unit = {},
    tick: Boolean = range.start < 0f && range.endInclusive > 0f, onChange: (Float) -> Unit,
) {
    val state = remember(range.start, range.endInclusive) { SliderState(value, trackRange = range) }
    state.value = value
    fun part(v: Float) = ((v - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    Slider(
        state, onValueChange = onChange, onValueChangeFinished = onDone, modifier = modifier.semantics { contentDescription = label },
        thumb = { Box(Modifier.size(18.dp).clip(CircleShape).background(Bright)) },
        track = {
            Box(
                Modifier.fillMaxWidth().height(3.dp).drawBehind {
                    if (!tick) return@drawBehind
                    val x = size.width * part(0f)
                    val reach = 6.dp.toPx()
                    drawLine(Quiet, Offset(x, size.height / 2 - reach), Offset(x, size.height / 2 + reach), 1.5.dp.toPx(), StrokeCap.Round)
                }.clip(CircleShape).background(Track),
            ) {
                Box(Modifier.fillMaxWidth(part(value)).fillMaxHeight().background(Bright))
            }
        },
    )
}

@Composable
fun SliderRow(title: String, help: String, value: Float, range: ClosedFloatingPointRange<Float>, whole: Boolean = false, onDone: (Float) -> Unit) {
    var now by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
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
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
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
        is Kind.Choice -> Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(spec.title, style = MaterialTheme.typography.bodyLarge)
            Text(spec.help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
            Segments(kind.options, value, Modifier.padding(top = 10.dp), onChoose = onChange)
        }
        Kind.Hidden -> Unit
    }
}
