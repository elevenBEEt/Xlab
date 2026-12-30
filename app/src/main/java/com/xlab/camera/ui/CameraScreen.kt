package com.xlab.camera.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xlab.core.camera.Manual
import com.xlab.core.look.Look
import com.xlab.core.render.aspectRatio
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.delay

data class CameraUi(
    val settings: Settings,
    val mode: String = "photo",
    val flash: String = "off",
    val timer: String = "0",
    val exposure: Float = 0f,
    val ready: Boolean = true,
    val hasRaw: Boolean = true,
    val busy: Boolean = false,
    val countdown: Int = 0,
    val saving: Int = 0,
    val message: String? = null,
    val problem: String? = null,
    /** Shown while the phone is really hot. */
    val heat: String? = null,
    val thumbnail: Bitmap? = null,
    val focusPoint: Pair<Float, Float>? = null,
    /** How far the phone leans from straight, in degrees, or null when lying flat. */
    val tilt: () -> Float? = { null },
    /** Which way up the phone is held, in degrees. */
    val turned: () -> Int = { 0 },
    val locked: Boolean = false,
    val zoom: Float = 1f,
    /** 1 when the camera cannot zoom. */
    val maxZoom: Float = 3f,
    val manual: Manual = Manual(),
    val reach: ManualReach = ManualReach(),
    /** Drawn only while test mode is on. Null means the overlay is not there at all. */
    val testing: TestingHud? = null,
)

/** How long the screen says that a photo is taken. */
private const val TAKEN_MS = 1_200L

/** An HDR or Night burst fills hundreds of megabytes, so it waits until earlier photos are done. */
fun savingLimit(mode: String) = if (mode == "photo" || mode == "raw" || mode == "manual") 3 else 1

class CameraActions(
    val shutter: () -> Unit = {},
    val mode: (String) -> Unit = {},
    val flash: () -> Unit = {},
    val timer: () -> Unit = {},
    val aspect: () -> Unit = {},
    val exposure: (Float) -> Unit = {},
    val focus: (Float, Float) -> Unit = { _, _ -> },
    val lock: (Float, Float) -> Unit = { _, _ -> },
    val zoom: (Float) -> Unit = {},
    /** By how much more, as a pinch sends many small steps between two pictures of the screen. */
    val pinch: (Float) -> Unit = {},
    val manual: (Manual) -> Unit = {},
    val photos: () -> Unit = {},
    val settings: () -> Unit = {},
    val retry: () -> Unit = {},
)

@Composable
fun CameraScreen(ui: CameraUi, act: CameraActions, viewfinder: @Composable (Modifier) -> Unit) {
    val s = ui.settings
    // whatever a tall screen has left goes around the controls, not under them
    Column(Modifier.fillMaxSize(), Arrangement.SpaceBetween) {
    Column(Modifier.weight(1f, fill = false)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
            val flash = label(Keys.FLASH, ui.flash)
            if (s.on(Keys.SHOW_FLASH)) StatusPill(
                flash, "Flash ${flash.lowercase()}", glyph = if (ui.flash == "off") Glyph.FLASH_OFF else Glyph.FLASH_ON,
                active = ui.flash != "off", enabled = ui.mode == "photo" || ui.mode == "raw", onClick = act.flash,
            )
            val timer = label(Keys.TIMER, ui.timer)
            if (s.on(Keys.SHOW_TIMER)) StatusPill(timer, "Timer ${timer.lowercase()}", glyph = Glyph.TIMER, active = ui.timer != "0", onClick = act.timer)
            if (s.on(Keys.SHOW_ASPECT)) StatusPill(s.text(Keys.ASPECT), "Shape ${s.text(Keys.ASPECT)}", onClick = act.aspect)
        }
        Box(Modifier.weight(1f, fill = false).aspectRatio(3f / 4f).align(Alignment.CenterHorizontally)) {
            viewfinder(Modifier.fillMaxSize())
            Overlay(ui, act)
            if (ui.problem != null) Column(
                Modifier.fillMaxSize().background(Ink).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Text(ui.problem, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                FilledAction("Try again", Modifier.padding(top = 20.dp), onClick = act.retry)
            }
            var taken by remember { mutableStateOf(false) }
            var wasBusy by remember { mutableStateOf(false) }
            LaunchedEffect(ui.busy) {
                taken = wasBusy && !ui.busy && ui.message == null
                wasBusy = ui.busy
                delay(TAKEN_MS)
                taken = false
            }
            if (ui.problem == null) Column(Modifier.align(Alignment.TopCenter).padding(12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                if (ui.busy && ui.message == null) Sign("Hold still", big = true) else if (taken) Sign("Done, you can move", big = true)
                ui.heat?.let { Sign(it) }
                if (ui.locked) Sign("Focus and brightness locked", Glyph.LOCK)
            }
            ui.testing?.takeIf { s.on(Keys.TEST_MODE) }?.let { hud ->
                Column(
                    Modifier.align(Alignment.TopStart).padding(10.dp).clip(RoundedCornerShape(10.dp)).background(Ink.copy(alpha = 0.7f))
                        .padding(horizontal = 10.dp, vertical = 6.dp).semantics { contentDescription = "Testing overlay" },
                ) {
                    testingLines(hud).forEach { Text(it, color = Bright, style = MaterialTheme.typography.labelSmall) }
                }
            }
            if (ui.countdown > 0) Text("${ui.countdown}", Modifier.align(Alignment.Center), fontSize = 120.sp, fontWeight = FontWeight.Light)
            val note = ui.message
            val byHand = ui.mode == "manual"
            if (ui.problem == null) Column(Modifier.align(Alignment.BottomCenter).padding(12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            if (s.on(Keys.SHOW_ZOOM) && ui.maxZoom >= 2f) ZoomButtons(ui.zoom, act.zoom)
            if (byHand && note == null) ManualPanel(ui.manual, ui.reach, act.manual)
            // with both time and ISO set there is nothing left for it to change
            val slides = !(byHand && ui.manual.exposureNs != null && ui.manual.iso != null)
            if (s.on(Keys.SHOW_EXPOSURE) && slides && note == null && (ui.focusPoint != null || ui.exposure != 0f)) Row(
                Modifier.fillMaxWidth().clip(CircleShape).background(Ink.copy(alpha = 0.6f)).padding(start = 18.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ThinSlider("Exposure", ui.exposure, -2f..2f, Modifier.weight(1f), color = Signal) { act.exposure(if (abs(it) < 0.12f) 0f else it) }
                Box(Modifier.size(52.dp, 48.dp).clip(CircleShape).clickable(onClickLabel = "Reset exposure", role = Role.Button) { act.exposure(0f) }, Alignment.Center) {
                    Text(String.format(Locale.US, "%+.1f", ui.exposure).let { if (ui.exposure == 0f) "0.0" else it }, style = MaterialTheme.typography.labelLarge.steady)
                }
            }
            if (note != null) Text(
                note, Modifier.clip(RoundedCornerShape(18.dp)).background(Ink.copy(alpha = 0.75f)).padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            )
            }
        }
    }
        if (s.on(Keys.SHOW_MODES)) Choices(ui, act.mode)
        ShutterRow(ui, act)
        Spacer(Modifier)
    }
}

/** A short message over the live picture. */
@Composable
private fun Sign(text: String, glyph: Glyph? = null, big: Boolean = false) = Row(
    Modifier.clip(CircleShape).background(Ink.copy(alpha = 0.75f)).padding(horizontal = 14.dp, vertical = 7.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    if (glyph != null) GlyphIcon(glyph, Modifier.size(15.dp), Signal)
    Text(text, style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.labelLarge, color = Signal)
}

/** One step is chosen, and shows how far a pinch has moved away from it. */
@Composable
private fun ZoomButtons(zoom: Float, onZoom: (Float) -> Unit) = Row(Modifier.clip(CircleShape).background(Ink.copy(alpha = 0.45f)).padding(horizontal = 2.dp)) {
    for (step in listOf(1f, 2f)) {
        val on = (zoom >= 1.95f) == (step == 2f)
        val text = (if (on) String.format(Locale.US, "%.1f", zoom) else "$step").removeSuffix(".0") + "x"
        Box(
            Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button) { onZoom(step) }.semantics { contentDescription = "Zoom ${step.toInt()}x"; selected = on }, Alignment.Center,
        ) {
            Box(Modifier.size(38.dp).clip(CircleShape).background(if (on) Raised else Color.Transparent), Alignment.Center) {
                Text(text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, color = if (on) Signal else Bright, maxLines = 1)
            }
        }
    }
}

private fun label(key: String, value: String) = optionsOf(key).first { it.first == value }.second

/** What each choice saves, so nobody has to guess before pressing the shutter. */
private fun gives(mode: String) = when (mode) {
    "raw" -> "12 MP sensor file, with a normal photo beside it"
    "hdr" -> "12 MP from several frames, for bright and dark together"
    "night" -> "Several frames for the dark. Hold still"
    "manual" -> "12 MP with your own time, ISO and focus"
    else -> "Your phone's own 8 MP photo"
}

/** The kind of photo the shutter takes, above it. With large text the row slides instead of cutting a name off. */
@Composable
private fun Choices(ui: CameraUi, choose: (String) -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Text(
        gives(ui.mode), Modifier.padding(horizontal = 24.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
    )
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp)) {
        for ((value, name) in optionsOf(Keys.MODE)) {
            val on = value == ui.mode
            val enabled = !ui.busy && (value == "photo" || ui.hasRaw)
            Column(
                Modifier.clip(RoundedCornerShape(14.dp)).selectable(on, enabled = enabled, role = Role.RadioButton) { choose(value) }.heightIn(min = 48.dp).widthIn(min = 62.dp).padding(horizontal = 8.dp),
                Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Text(name, style = MaterialTheme.typography.titleMedium, color = if (on) Signal else if (enabled) Bright else Track, maxLines = 1)
                Box(Modifier.padding(top = 4.dp).size(18.dp, 2.dp).clip(CircleShape).background(if (on) Signal else Color.Transparent))
            }
        }
    }
}

@Composable
fun LookStrip(looks: List<Look>, chosen: String, samples: Map<String, Bitmap>, onChoose: (String) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(chosen, looks.size) {
        val i = looks.indexOfFirst { it.id == chosen }
        if (i >= 0) list.animateScrollToItem(maxOf(0, i - 1))
    }
    LazyRow(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp), list,
        contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(looks, key = { it.id }) { look ->
            val on = look.id == chosen
            Column(Modifier.width(92.dp).selectable(on, role = Role.RadioButton) { onChoose(look.id) }) {
                Box(Modifier.fillMaxWidth().height(62.dp).border(2.dp, if (on) Accent else Color.Transparent, RoundedCornerShape(10.dp)).padding(3.dp)) {
                    val inside = Modifier.fillMaxSize().clip(RoundedCornerShape(7.dp))
                    val sample = samples[look.id]
                    if (sample != null) Image(sample.asImageBitmap(), null, inside, contentScale = ContentScale.Crop) else PatchStrip(look, inside)
                }
                val text = Modifier.padding(start = 4.dp)
                Text(look.name, text, color = if (on) Bright else Quiet, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(look.brand, text, color = Quiet, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1)
            }
        }
    }
}

@Composable
private fun ShutterRow(ui: CameraUi, act: CameraActions) {
    val photos = @Composable {
        Box(Modifier.width(96.dp), Alignment.Center) {
            Box(
                Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(Raised).border(1.dp, Hairline, RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = act.photos).semantics { contentDescription = "Your photos" }, Alignment.Center,
            ) {
                ui.thumbnail?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                if (ui.saving > 0) {
                    Box(Modifier.fillMaxSize().background(Ink.copy(alpha = 0.5f)))
                    CircularProgressIndicator(Modifier.size(26.dp).semantics { contentDescription = "Saving" }, color = Bright, strokeWidth = 2.dp)
                }
            }
        }
    }
    val shutter = @Composable {
        val enabled = ui.ready && !ui.busy && ui.saving < savingLimit(ui.mode)
        val touch = remember { MutableInteractionSource() }
        val pressed by touch.collectIsPressedAsState()
        // gives way under the finger, like a real one
        val give by animateFloatAsState(if (pressed) 0.88f else 1f, label = "shutter")
        Box(
            Modifier.size(80.dp).clip(CircleShape).border(3.dp, if (enabled) Bright else Track, CircleShape)
                .clickable(touch, null, enabled = enabled || ui.countdown > 0, role = Role.Button, onClick = act.shutter)
                .semantics { contentDescription = if (ui.countdown > 0) "Stop the timer" else "Take photo" },
            Alignment.Center,
        ) {
            val shape = if (ui.countdown > 0) RoundedCornerShape(6.dp) else CircleShape
            Box(Modifier.size(if (ui.countdown > 0) 28.dp else 66.dp).graphicsLayer { scaleX = give; scaleY = give }.clip(shape).background(if (enabled || ui.countdown > 0) Bright else Track))
            if (ui.busy) CircularProgressIndicator(Modifier.size(80.dp), color = Signal, strokeWidth = 4.dp)
        }
    }
    val settings = @Composable {
        Box(Modifier.width(96.dp), Alignment.Center) { GlyphAction(Glyph.SETTINGS, "Settings", Modifier.size(56.dp), 28.dp, act.settings) }
    }
    val order = when (ui.settings.text(Keys.HAND)) {
        "left" -> listOf(shutter, photos, settings)
        "right" -> listOf(settings, photos, shutter)
        else -> listOf(photos, shutter, settings)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) { order.forEach { it() } }
}

/** Crop shading, grid, level and focus mark over the live picture. */
@Composable
private fun Overlay(ui: CameraUi, act: CameraActions) {
    val s = ui.settings
    val now by rememberUpdatedState(act)
    Canvas(
        Modifier.fillMaxSize().pointerInput(Unit) { detectTransformGestures { _, _, change, _ -> if (change != 1f) now.pinch(change) } }.pointerInput(Unit) {
            detectTapGestures(onLongPress = { now.lock(it.x / size.width, it.y / size.height) }) { now.focus(it.x / size.width, it.y / size.height) }
        },
    ) {
        val ratio = aspectRatio(s.text(Keys.ASPECT))
        var w = size.width
        var h = w * ratio
        if (h > size.height) {
            h = size.height
            w = h / ratio
        }
        val left = (size.width - w) / 2
        val top = (size.height - h) / 2
        val shade = Ink.copy(alpha = 0.7f)
        if (left > 0.5f) for (x in listOf(0f, size.width - left)) drawRect(shade, Offset(x, 0f), Size(left, size.height))
        if (top > 0.5f) for (y in listOf(0f, size.height - top)) drawRect(shade, Offset(0f, y), Size(size.width, top))
        if (s.on(Keys.GRID)) for (i in 1..2) {
            val line = Bright.copy(alpha = 0.35f)
            drawLine(line, Offset(left + w * i / 3, top), Offset(left + w * i / 3, top + h), 1.dp.toPx())
            drawLine(line, Offset(left, top + h * i / 3), Offset(left + w, top + h * i / 3), 1.dp.toPx())
        }
        // read here and nowhere earlier: a moving phone then only redraws this line, not the whole screen
        val tilt = if (s.on(Keys.LEVEL)) ui.tilt() else null
        if (tilt != null) {
            val straight = abs(tilt) < 0.7f
            rotate(-tilt - ui.turned()) {
                drawLine(
                    if (straight) Signal else Bright.copy(alpha = 0.6f), center - Offset(44.dp.toPx(), 0f), center + Offset(44.dp.toPx(), 0f), 1.5.dp.toPx(),
                )
            }
        }
        ui.focusPoint?.let { (x, y) -> drawCircle(Signal, 32.dp.toPx(), Offset(x * size.width, y * size.height), style = Stroke(1.5.dp.toPx())) }
        if (s.on(Keys.TEST_MODE)) ui.testing?.faces?.forEach { face ->
            val l = face.left * size.width
            val t = face.top * size.height
            drawRect(Signal, Offset(l, t), Size((face.right - face.left) * size.width, (face.bottom - face.top) * size.height), style = Stroke(1.5.dp.toPx()))
        }
    }
}
