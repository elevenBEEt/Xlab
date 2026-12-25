package com.xlab.camera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xlab.core.look.Look
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.settings.Keys
import java.util.Locale

class EditActions(
    val cancel: () -> Unit = {},
    val look: (String) -> Unit = {},
    val edit: (Edit) -> Unit = {},
    val extras: (Extras) -> Unit = {},
    /** Fingers moved over the picture, as parts of its width and height, and spread by a factor. */
    val move: (dx: Float, dy: Float, factor: Float) -> Unit = { _, _, _ -> },
    val save: () -> Unit = {},
)

private val tabs = listOf("Film", "Light", "Crop", "Extras").map { it to it }

/** Makes a new photo from the original of another one: film, brightness, cut and extras. */
@Composable
fun EditPhoto(
    picture: Bitmap?, looks: List<Look>, lookId: String, samples: Map<String, Bitmap>, edit: Edit, extras: Extras, problem: String?, working: Boolean, act: EditActions,
) = Column(Modifier.fillMaxSize()) {
    var tab by rememberSaveable { mutableStateOf("Film") }
    val look = looks.find { it.id == lookId }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction("Cancel", enabled = !working, onClick = act.cancel)
        Text(look?.fullName.orEmpty(), Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        FilledAction(if (working) "Saving" else "Save", enabled = !working && picture != null, onClick = act.save)
    }
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        if (picture != null) Shown(picture, tab == "Crop" && !working, act.move) else Text(problem ?: "Opening the photo", color = Quiet)
    }
    if (problem != null && picture != null) Text(problem, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)
    // one height for all, so the picture stays where it is
    Box(Modifier.fillMaxWidth().height(200.dp).padding(top = 8.dp), Alignment.Center) {
        when (tab) {
            "Film" -> LookStrip(looks, lookId, samples, onChoose = act.look)
            "Light" -> Amount("Brightness", edit.brightness, -0.4f..0.4f, Math.round(edit.brightness * 100).let { if (it > 0) "+$it" else "$it" }) { act.edit(edit.copy(brightness = it)) }
            "Crop" -> CropPanel(edit, act.edit)
            else -> ExtrasPanel(extras, (look?.glow ?: 0f) > 0f, act.extras)
        }
    }
    Segments(tabs, tab, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp)) { tab = it }
    Text("Saves a new photo. This one stays as it is.", Modifier.fillMaxWidth().padding(12.dp), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Shown(picture: Bitmap, cutting: Boolean, move: (Float, Float, Float) -> Unit) {
    val moved by rememberUpdatedState(move)
    Image(
        picture.asImageBitmap(), "The photo as it will be saved",
        Modifier.aspectRatio(picture.width.toFloat() / picture.height).drawWithContent {
            drawContent()
            if (cutting) for (k in 1..2) {
                val line = Color.White.copy(alpha = 0.5f)
                drawLine(line, Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height), 1.dp.toPx())
                drawLine(line, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1.dp.toPx())
            }
        }.pointerInput(cutting) {
            if (!cutting) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    val pan = event.calculatePan()
                    moved(pan.x / size.width, pan.y / size.height, event.calculateZoom())
                    event.changes.forEach { if (it.positionChanged()) it.consume() }
                } while (event.changes.any { it.pressed })
            }
        },
    )
}

@Composable
private fun Amount(name: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, change: (Float) -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        Text(shown, style = MaterialTheme.typography.bodyLarge)
    }
    ThinSlider(name, value, range, onChange = change)
}

@Composable
private fun CropPanel(edit: Edit, change: (Edit) -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        optionsOf(Keys.ASPECT).forEach { (shape, label) -> ChoicePill(label, edit.shape == shape) { change(edit.copy(shape = shape)) } }
        Spacer(Modifier.width(8.dp))
        TextAction("Turn") { change(edit.copy(quarter = (edit.quarter + 1) % 4)) }
    }
    Amount("Straighten", edit.angle, -15f..15f, String.format(Locale.US, "%.1f°", edit.angle)) { angle ->
        // the middle holds on a little, so straight is easy to find again
        change(edit.copy(angle = if (angle in -0.3f..0.3f) 0f else angle))
    }
    Text("Drag and pinch the picture to choose the part to keep.", Modifier.fillMaxWidth(), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun ExtrasPanel(extras: Extras, glows: Boolean, change: (Extras) -> Unit) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
    @Composable
    fun Line(name: String, content: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        content()
    }
    Line("Border") { Segments(optionsOf(Keys.BORDER), extras.border) { change(extras.copy(border = it)) } }
    Line("Light leak") { Segments(optionsOf(Keys.LEAK), extras.leak) { change(extras.copy(leak = it)) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        ChoicePill("Date", extras.date) { change(extras.copy(date = !extras.date)) }
        if (glows) {
            Text("Glow", style = MaterialTheme.typography.bodyLarge)
            ThinSlider("Film glow", extras.glow, 0f..1.5f, Modifier.weight(1f)) { change(extras.copy(glow = it)) }
        }
    }
}
