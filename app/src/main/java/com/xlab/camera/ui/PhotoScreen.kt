package com.xlab.camera.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.renderBitmap
import com.xlab.camera.save.saveJpeg
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import com.xlab.core.render.argbToPacked
import com.xlab.core.render.frameFor
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings

/** Reads a kept original, already turned upright, no larger than [longSide]. */
fun Context.loadOriginal(uri: Uri, longSide: Int = Int.MAX_VALUE): PackedImage {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = longSide.toFloat() / maxOf(info.size.width, info.size.height)
        if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
    }
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return argbToPacked(bitmap.width, bitmap.height, pixels).also { bitmap.recycle() }
}

fun showWith(picture: PackedImage, look: Look, lut: CubeLut): Bitmap =
    renderBitmap(picture, lut, look, Frame(0, 0, picture.width, picture.height), 0f, 1)

/** Saves a new photo from a kept original, with today's look. */
fun Context.saveAgain(uri: Uri, look: Look, lut: CubeLut, settings: Settings): Uri {
    val picture = loadOriginal(uri)
    val taken = contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_TAKEN), null, null, null)
        ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null } ?: System.currentTimeMillis()
    val frame = frameFor(picture.width, picture.height, settings.text(Keys.ASPECT))
    val bitmap = renderBitmap(picture, lut, look, frame, settings.number(Keys.SHARPEN), taken.toInt())
    try {
        return saveJpeg(bitmap, ShotMeta(taken, 0, note = look.name), settings.number(Keys.QUALITY).toInt(), suffix = "_" + look.id.take(20))
    } finally {
        bitmap.recycle()
    }
}

class PhotoActions(
    val back: () -> Unit = {},
    val older: () -> Unit = {},
    val newer: () -> Unit = {},
    val look: (String) -> Unit = {},
    val save: () -> Unit = {},
    val share: () -> Unit = {},
    val gallery: () -> Unit = {},
)

@Composable
fun PhotoScreen(
    picture: Bitmap?, position: Int, count: Int, looks: List<Look>, lookId: String, message: String?, working: Boolean, canShare: Boolean, act: PhotoActions,
) = Column(Modifier.fillMaxSize()) {
    ScreenTitle(if (count == 0) "Photos" else "Photo ${position + 1} of $count", act.back)
    if (count == 0) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text(
                "Photos you take appear here with their original, so you can try another look. This needs “Keep the original” in Settings.",
                color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge,
            )
            TextAction("Open the gallery", Modifier.padding(top = 12.dp), onClick = act.gallery)
        }
        return@Column
    }
    Box(
        Modifier.weight(1f).fillMaxWidth().pointerInput(count) { detectTapGestures { if (it.x < size.width / 3) act.newer() else if (it.x > size.width * 2 / 3) act.older() } },
        Alignment.Center,
    ) {
        if (picture != null) Image(picture.asImageBitmap(), "The photo with the chosen look", Modifier.fillMaxSize())
        else Text("Opening the photo", color = Quiet)
    }
    if (message != null) Text(message, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), Arrangement.SpaceBetween) {
        TextAction("Newer", enabled = position > 0, onClick = act.newer)
        TextAction("Open the gallery", onClick = act.gallery)
        TextAction("Older", enabled = position < count - 1, onClick = act.older)
    }
    LookStrip(looks, lookId, act.look)
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
        FilledAction(if (working) "Saving" else "Save a copy", Modifier.weight(1f), enabled = !working && picture != null, onClick = act.save)
        TextAction("Share the copy", enabled = canShare && !working, onClick = act.share)
    }
}
