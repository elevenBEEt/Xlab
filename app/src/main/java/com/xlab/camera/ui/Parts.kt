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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xlab.camera.R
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

// Surfaces have no tint: a colored frame changes how the eye reads the picture. Color is only for small marks.
val Ink = Color.Black
val Raised = Color(0xFF2A2A2A)
val Track = Color(0xFF4A4A4A)
val Quiet = Color(0xFFA6A6A6)
val Bright = Color.White

/** Groups of rows lie on this, one small step above the frame. */
val CardSurface = Color(0xFF141414)

/** Where the editor keeps its tools. */
val PanelSurface = Color(0xFF1C1C1C)

/** The chosen part of [Segments]. */
private val Lifted = Color(0xFF505050)

/** The thinnest line that still separates. */
val Hairline = Color.White.copy(alpha = 0.08f)

/** The live camera: what it is set to, straight, focused or hot. */
val Signal = Color(0xFFFFD34E)

/** Something a person adjusted, chose or switched on, everywhere but on the live camera. */
val Accent = Color(0xFF2098F5)

/** Slightly narrow, like the engraving on a lens. */
private val Barlow = FontFamily(
    Font(R.font.barlow_regular, FontWeight.Normal), Font(R.font.barlow_medium, FontWeight.Medium), Font(R.font.barlow_semibold, FontWeight.SemiBold),
)

/** Digits of one width, so a number does not jump while a slider moves. */
val TextStyle.steady get() = copy(fontFeatureSettings = "tnum")

@Composable
fun XlabTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Bright, onPrimary = Ink, background = Ink, surface = Ink, onSurface = Bright, onBackground = Bright, onSurfaceVariant = Quiet,
    ),
    typography = Typography().run {
        copy(
            headlineMedium = TextStyle(fontFamily = Barlow, fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold),
            headlineSmall = TextStyle(fontFamily = Barlow, fontSize = 23.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold),
            titleLarge = TextStyle(fontFamily = Barlow, fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
            titleMedium = TextStyle(fontFamily = Barlow, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
            bodyLarge = TextStyle(fontFamily = Barlow, fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium),
            bodyMedium = TextStyle(fontFamily = Barlow, fontSize = 15.sp, lineHeight = 20.sp),
            bodySmall = bodySmall.copy(fontFamily = Barlow),
            labelLarge = TextStyle(fontFamily = Barlow, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold),
            labelMedium = TextStyle(fontFamily = Barlow, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
            labelSmall = labelSmall.copy(fontFamily = Barlow),
        )
    },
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
enum class Glyph { FLASH_ON, FLASH_OFF, TIMER, SETTINGS, BACK, SEARCH, CHECK, STAR, LOCK, FILM, LIGHT, COLOR, CURVE, MIXER, CROP, EXTRAS, SHARE, EDIT, DELETE, GRID, TURN, UNDO, REDO, GRADING, MORE, CLOSE, AUTO, EFFECTS, DETAIL,
    MASKING, PLUS, PLUS_MINUS, BRUSH, LINEAR, RADIAL, ERASER, INVERT, SAVE, LEVEL, CAMERA, PICTURE, DOWN }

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
        Glyph.FILM -> {
            drawPath(path(3f, 5f, 21f, 5f, 21f, 19f, 3f, 19f, close = true), color, style = line)
            drawPath(path(7.5f, 5f, 7.5f, 19f), color, style = line)
            drawPath(path(16.5f, 5f, 16.5f, 19f), color, style = line)
            for (y in listOf(9.6f, 14.4f)) for (x in listOf(3f, 16.5f)) drawPath(path(x, y, x + 4.5f, y), color, style = line)
        }
        Glyph.LIGHT -> {
            drawCircle(color, 4f * unit, at(12f, 12f), style = line)
            for (ray in 0 until 8) {
                val angle = ray * PI.toFloat() / 4f
                drawPath(path(12f + 7f * sin(angle), 12f - 7f * cos(angle), 12f + 9.6f * sin(angle), 12f - 9.6f * cos(angle)), color, style = line)
            }
        }
        Glyph.COLOR -> drawPath(Path().apply {
            at(12f, 3f).let { moveTo(it.x, it.y) }
            cubicTo(16f * unit, 8f * unit, 18f * unit, 10.5f * unit, 18f * unit, 14f * unit)
            cubicTo(18f * unit, 22f * unit, 6f * unit, 22f * unit, 6f * unit, 14f * unit)
            cubicTo(6f * unit, 10.5f * unit, 8f * unit, 8f * unit, 12f * unit, 3f * unit)
            close()
        }, color, style = line)
        Glyph.CURVE -> {
            drawPath(path(3f, 3f, 3f, 21f, 21f, 21f), color, style = line)
            drawPath(Path().apply {
                at(4f, 20f).let { moveTo(it.x, it.y) }
                cubicTo(12f * unit, 19f * unit, 11f * unit, 6f * unit, 20.5f * unit, 5f * unit)
            }, color, style = line)
        }
        Glyph.MIXER -> for ((x, y) in listOf(12f to 8.5f, 8f to 15f, 16f to 15f)) drawCircle(color, 5.5f * unit, at(x, y), style = line)
        Glyph.CROP -> {
            drawPath(path(6.5f, 2.5f, 6.5f, 17.5f, 21.5f, 17.5f), color, style = line)
            drawPath(path(2.5f, 6.5f, 17.5f, 6.5f, 17.5f, 21.5f), color, style = line)
        }
        Glyph.EXTRAS -> for ((x, y, reach) in listOf(Triple(10f, 13.5f, 7.5f), Triple(18.5f, 5.5f, 3.8f))) drawPath(path(*FloatArray(16) {
            val angle = it / 2 * PI.toFloat() / 4f
            val far = if (it / 2 % 2 == 0) reach else reach * 0.36f
            if (it % 2 == 0) x + far * sin(angle) else y - far * cos(angle)
        }, close = true), color, style = line)
        Glyph.SHARE -> {
            drawPath(path(12f, 14.5f, 12f, 3f), color, style = line)
            drawPath(path(7.5f, 7.2f, 12f, 2.8f, 16.5f, 7.2f), color, style = line)
            drawPath(path(8f, 11f, 5f, 11f, 5f, 21f, 19f, 21f, 19f, 11f, 16f, 11f), color, style = line)
        }
        Glyph.EDIT -> for ((y, x) in listOf(6f to 15.5f, 12f to 8f, 18f to 14f)) {
            drawPath(path(3f, y, x - 2.4f, y), color, style = line)
            drawPath(path(x + 2.4f, y, 21f, y), color, style = line)
            drawCircle(color, 2.4f * unit, at(x, y), style = line)
        }
        Glyph.DELETE -> {
            drawPath(path(4f, 6.5f, 20f, 6.5f), color, style = line)
            drawPath(path(9f, 6.5f, 9.6f, 3.5f, 14.4f, 3.5f, 15f, 6.5f), color, style = line)
            drawPath(path(6f, 6.5f, 7f, 20.5f, 17f, 20.5f, 18f, 6.5f), color, style = line)
        }
        Glyph.DOWN -> drawPath(path(5f, 9f, 12f, 16f, 19f, 9f), color, style = line)
        Glyph.PICTURE -> {
            drawPath(path(3.5f, 4.5f, 20.5f, 4.5f, 20.5f, 19.5f, 3.5f, 19.5f, close = true), color, style = line)
            drawPath(path(4f, 17f, 9.5f, 11.5f, 14f, 16f, 16.5f, 13.5f, 20f, 17f), color, style = line)
            drawCircle(color, 1.5f * unit, at(15.5f, 8.8f), style = line)
        }
        Glyph.CAMERA -> {
            drawPath(path(3f, 7f, 7.6f, 7f, 9.2f, 4.5f, 14.8f, 4.5f, 16.4f, 7f, 21f, 7f, 21f, 19.5f, 3f, 19.5f, close = true), color, style = line)
            drawCircle(color, 3.7f * unit, at(12f, 13f), style = line)
        }
        Glyph.GRID -> for (y in listOf(4f, 13.5f)) for (x in listOf(4f, 13.5f)) drawPath(path(x, y, x + 6.5f, y, x + 6.5f, y + 6.5f, x, y + 6.5f, close = true), color, style = line)
        Glyph.TURN -> {
            drawArc(color, -60f, 300f, false, at(4.5f, 5f), Size(15f * unit, 15f * unit), style = line)
            drawPath(path(15.2f, 1.8f, 15.8f, 6f, 11.6f, 6.8f), color, style = line)
        }
        Glyph.UNDO, Glyph.REDO -> scale(if (glyph == Glyph.UNDO) 1f else -1f, 1f) {
            drawPath(path(8f, 5f, 4f, 9f, 8f, 13f), color, style = line)
            drawPath(Path().apply {
                at(4f, 9f).let { moveTo(it.x, it.y) }
                lineTo(13f * unit, 9f * unit)
                cubicTo(21f * unit, 9f * unit, 21f * unit, 20f * unit, 13f * unit, 20f * unit)
                lineTo(8f * unit, 20f * unit)
            }, color, style = line)
        }
        Glyph.GRADING -> {
            drawCircle(color, 9f * unit, at(12f, 12f), style = line)
            drawCircle(color, 2.2f * unit, at(15f, 9f))
            drawPath(path(12f, 3f, 12f, 6f), color, style = line)
            drawPath(path(4.2f, 16.5f, 6.8f, 15f), color, style = line)
            drawPath(path(19.8f, 16.5f, 17.2f, 15f), color, style = line)
        }
        Glyph.MORE -> for (y in listOf(5f, 12f, 19f)) drawCircle(color, 1.8f * unit, at(12f, y))
        Glyph.EFFECTS -> {
            drawPath(path(3f, 18f, 8f, 9f, 12f, 15f, 15.5f, 11f, 21f, 18f, close = true), color, style = line)
            for ((x, y) in listOf(4f to 5.5f, 9.5f to 4.5f, 15f to 5.5f, 20f to 4.5f)) drawCircle(color, 1.2f * unit, at(x, y))
        }
        Glyph.DETAIL -> {
            drawPath(path(12f, 3.5f, 21f, 20f, 3f, 20f, close = true), color, style = line)
            drawPath(path(12f, 9.5f, 12f, 20f), color, style = line)
        }
        Glyph.CLOSE -> {
            drawPath(path(6f, 6f, 18f, 18f), color, style = line)
            drawPath(path(18f, 6f, 6f, 18f), color, style = line)
        }
        // an A in a ring, as on the wheel of a camera
        Glyph.AUTO -> {
            drawCircle(color, 9.5f * unit, at(12f, 12f), style = line)
            drawPath(path(8.4f, 16.2f, 12f, 7.4f, 15.6f, 16.2f), color, style = line)
            drawPath(path(9.8f, 13.2f, 14.2f, 13.2f), color, style = line)
        }
        // a round place in a frame
        Glyph.MASKING -> {
            drawPath(path(3f, 4f, 21f, 4f, 21f, 20f, 3f, 20f, close = true), color, style = line)
            drawCircle(color, 4.6f * unit, at(12f, 12f))
        }
        Glyph.PLUS -> {
            drawPath(path(12f, 5f, 12f, 19f), color, style = line)
            drawPath(path(5f, 12f, 19f, 12f), color, style = line)
        }
        Glyph.PLUS_MINUS -> {
            drawPath(path(8f, 3.5f, 8f, 12.5f), color, style = line)
            drawPath(path(3.5f, 8f, 12.5f, 8f), color, style = line)
            drawPath(path(12.5f, 17.5f, 20.5f, 17.5f), color, style = line)
        }
        Glyph.BRUSH -> {
            drawPath(path(20f, 3.5f, 11f, 13.5f), color, style = Stroke(3f * unit, cap = StrokeCap.Round))
            drawPath(path(10f, 13f, 6.2f, 14.6f, 5.4f, 18f, 3.5f, 20f, 8.5f, 20f, 11.6f, 17.6f, 11.5f, 14.5f, close = true), color, style = line)
        }
        Glyph.LINEAR -> {
            drawPath(path(3f, 6f, 21f, 6f), color, style = Stroke(3.4f * unit, cap = StrokeCap.Round))
            drawPath(path(3f, 12f, 21f, 12f), color, style = Stroke(2f * unit, cap = StrokeCap.Round))
            drawPath(path(3f, 18f, 21f, 18f), color, style = Stroke(0.9f * unit, cap = StrokeCap.Round))
        }
        Glyph.RADIAL -> {
            drawCircle(color, 9f * unit, at(12f, 12f), style = line)
            drawCircle(color, 4f * unit, at(12f, 12f))
        }
        Glyph.ERASER -> {
            drawPath(path(14.5f, 4f, 20.5f, 10f, 11.5f, 19f, 8f, 19f, 3.5f, 14.5f, close = true), color, style = line)
            drawPath(path(9f, 9.5f, 15f, 15.5f), color, style = line)
            drawPath(path(8f, 20.5f, 20f, 20.5f), color, style = line)
        }
        Glyph.SAVE -> {
            drawPath(path(12f, 3.5f, 12f, 15f), color, style = line)
            drawPath(path(7f, 10.5f, 12f, 15.5f, 17f, 10.5f), color, style = line)
            drawPath(path(4.5f, 20.5f, 19.5f, 20.5f), color, style = line)
        }
        // a crooked line between two ends
        Glyph.LEVEL -> {
            drawPath(path(6.4f, 15.6f, 17.6f, 8.4f), color, style = line)
            for ((x, y) in listOf(4.5f to 17f, 19.5f to 7f)) drawCircle(color, 2.3f * unit, at(x, y), style = line)
        }
        Glyph.INVERT -> {
            drawCircle(color, 9f * unit, at(12f, 12f), style = line)
            drawArc(color, 90f, 180f, true, at(3f, 3f), Size(18f * unit, 18f * unit))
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

/** Shows a state of the camera and changes it. Yellow while [active]. [description] says in words what icon and text show. */
@Composable
fun StatusPill(text: String?, description: String, modifier: Modifier = Modifier, glyph: Glyph? = null, active: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    Pill(
        Color.Transparent, if (!enabled) Track else if (active) Signal else Bright, text, glyph,
        modifier.semantics { contentDescription = description }, enabled, 12.dp, onClick,
    )

/** Only an icon. [description] says what it does. */
@Composable
fun GlyphAction(glyph: Glyph, description: String, modifier: Modifier = Modifier, size: Dp = 22.dp, enabled: Boolean = true, onClick: () -> Unit) = Box(
    modifier.size(48.dp).clip(CircleShape).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = description }, Alignment.Center,
) { GlyphIcon(glyph, Modifier.size(size), if (enabled) Bright else Track) }

/** An icon with its name under it, for the bars at the bottom. */
@Composable
fun Tool(glyph: Glyph, name: String, modifier: Modifier = Modifier, color: Color = Bright) =
    Column(modifier.heightIn(min = 60.dp).padding(vertical = 8.dp), Arrangement.spacedBy(5.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        GlyphIcon(glyph, Modifier.size(22.dp), color)
        Text(name, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1)
    }

/** One of several choices in a row that can be scrolled. */
@Composable
fun ChoicePill(text: String, chosen: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) = Box(
    modifier.clip(CircleShape).background(if (chosen) Bright else Raised).selectable(chosen, role = Role.RadioButton, onClick = onClick)
        .heightIn(min = 38.dp).padding(horizontal = 14.dp),
    Alignment.Center,
) { Text(text, style = MaterialTheme.typography.labelLarge, color = if (chosen) Ink else Bright, maxLines = 1) }

@Composable
fun ScreenTitle(title: String, onBack: () -> Unit, end: @Composable () -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphAction(Glyph.BACK, "Back", onClick = onBack)
        Text(title, Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(start = 16.dp, bottom = 10.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)

/** A row of a [CardGroup] that does something. */
@Composable
fun ActionRow(title: String, help: String = "", enabled: Boolean = true, onClick: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
    Arrangement.Center,
) {
    Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) Bright else Track)
    if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
}

/** Lets a slider start and end where the text above it does, although its thumb reaches over the line. */
fun Modifier.sliderInLine() = layout { measurable, limits ->
    val more = 9.dp.roundToPx()
    val placed = measurable.measure(limits.copy(minWidth = limits.maxWidth + 2 * more, maxWidth = limits.maxWidth + 2 * more))
    layout(limits.maxWidth, placed.height) { placed.place(-more, 0) }
}

/** On sliders that go both ways the line grows out of zero, where a small mark is. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThinSlider(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, onDone: () -> Unit = {},
    color: Color = Accent, onChange: (Float) -> Unit,
) {
    val state = remember(range.start, range.endInclusive) { SliderState(value, trackRange = range) }
    state.value = value
    fun part(v: Float) = ((v - range.start) / (range.endInclusive - range.start)).coerceIn(0f, 1f)
    val bothWays = range.start < 0f && range.endInclusive > 0f
    Slider(
        state, onValueChange = onChange, onValueChangeFinished = onDone, modifier = modifier.semantics { contentDescription = label },
        thumb = { Box(Modifier.size(18.dp).clip(CircleShape).background(Bright)) },
        track = {
            Box(
                Modifier.fillMaxWidth().height(3.dp).drawBehind {
                    fun line(tone: Color, from: Float, to: Float) = drawLine(tone, Offset(size.width * from, size.height / 2), Offset(size.width * to, size.height / 2), size.height, StrokeCap.Round)
                    line(Track, 0f, 1f)
                    val from = if (bothWays) part(0f) else 0f
                    if (part(value) != from) line(color, from, part(value))
                    if (bothWays) {
                        val reach = 5.dp.toPx()
                        drawLine(Quiet, Offset(size.width * from, size.height / 2 - reach), Offset(size.width * from, size.height / 2 + reach), 1.5.dp.toPx(), StrokeCap.Round)
                    }
                },
            )
        },
    )
}

@Composable
fun SliderRow(
    title: String, help: String, value: Float, range: ClosedFloatingPointRange<Float>, whole: Boolean = false,
    shown: (Float) -> String = { if (whole) Math.round(it).toString() else String.format(Locale.US, "%.2f", it) }, onDone: (Float) -> Unit,
) {
    var now by remember(value) { mutableFloatStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Text(shown(now), style = MaterialTheme.typography.bodyLarge.steady)
        }
        if (help.isNotEmpty()) Text(help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
        ThinSlider(title, now, range, Modifier.sliderInLine(), onDone = { onDone(if (whole) Math.round(now).toFloat() else now) }) { now = it }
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
        checkedThumbColor = Bright, checkedTrackColor = Accent, uncheckedThumbColor = Quiet, uncheckedTrackColor = Raised, uncheckedBorderColor = Track,
    ))
}

@Composable
fun Segments(options: List<Pair<String, String>>, chosen: String, modifier: Modifier = Modifier, enabled: (String) -> Boolean = { true }, onChoose: (String) -> Unit) = Row(
    modifier.clip(RoundedCornerShape(20.dp)).background(Raised).padding(3.dp),
) {
    options.forEach { (value, label) ->
        val on = value == chosen
        Box(
            Modifier.clip(RoundedCornerShape(17.dp)).background(if (on) Lifted else Color.Transparent)
                .selectable(on, enabled = enabled(value), role = Role.RadioButton) { onChoose(value) }.heightIn(min = 38.dp).padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) { Text(label, style = MaterialTheme.typography.labelLarge, color = if (!enabled(value)) Track else if (on) Bright else Quiet) }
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
