package com.xlab.camera.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Photo
import com.xlab.core.look.Look
import com.xlab.core.save.labelOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads pictures off the main thread. Null while loading or when the file is gone. */
class PictureSource(val small: (Uri) -> Bitmap?, val large: (uri: Uri, longSide: Int) -> Bitmap?)

private const val FIT = 2200

@Composable
private fun load(key: Any, read: () -> Bitmap?): Bitmap? =
    produceState<Bitmap?>(null, key) { value = withContext(Dispatchers.IO) { read() } }.value

/** A small label on the photo itself, readable on bright and dark pictures alike. */
@Composable
private fun PhotoLabel(text: String, modifier: Modifier) = Text(
    text, modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp),
    color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1,
)

private fun savingNote(saving: Int) = if (saving == 1) "1 photo is still being finished" else "$saving photos are still being finished"

/** Every photo, newest first. */
@Composable
fun PhotoGrid(photos: List<Photo>, saving: Int, source: PictureSource, back: () -> Unit, open: (Int) -> Unit) = Column(Modifier.fillMaxSize()) {
    ScreenTitle("Photos", back)
    if (saving > 0) Text(savingNote(saving), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium)
    if (photos.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text("No photos yet", style = MaterialTheme.typography.titleMedium)
            Text("Photos you take with Xlab appear here.", Modifier.padding(top = 6.dp), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        }
        return@Column
    }
    LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        itemsIndexed(photos, key = { _, p -> p.uri.toString() }) { i, p ->
            val picture = load(p.uri) { source.small(p.uri) }
            Box(Modifier.aspectRatio(1f).background(Raised).clickable(role = Role.Button) { open(i) }.semantics { contentDescription = "Photo ${i + 1}" }) {
                if (picture != null) Image(picture.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                labelOf(p.name)?.let { (kind) -> PhotoLabel(kind, Modifier.align(Alignment.BottomStart).padding(6.dp)) }
            }
        }
    }
}

class ViewerActions(
    val back: () -> Unit = {},
    val all: () -> Unit = {},
    val moved: (Int) -> Unit = {},
    val share: (Photo) -> Unit = {},
    val film: (Photo) -> Unit = {},
    val delete: (Photo) -> Unit = {},
)

/** One photo at a time. Swipe for older and newer, pinch or double tap to look closer. */
@Composable
fun PhotoViewer(photos: List<Photo>, at: Int, saving: Int, source: PictureSource, act: ViewerActions) = Column(Modifier.fillMaxSize()) {
    val pager = rememberPagerState(at.coerceIn(0, photos.size - 1)) { photos.size }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect(act.moved) }
    val photo = photos[pager.currentPage.coerceIn(0, photos.size - 1)]
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction("Back", onClick = act.back)
        Spacer(Modifier.weight(1f))
        TextAction("All photos", onClick = act.all)
    }
    if (saving > 0) Text(savingNote(saving), Modifier.fillMaxWidth(), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { photos[it].uri.toString() }, pageSpacing = 16.dp) { page ->
        ZoomPicture(photos[page], "Photo ${page + 1} of ${photos.size}", source)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        TextAction("Share") { act.share(photo) }
        FilledAction("Change film", enabled = photo.original != null) { act.film(photo) }
        TextAction("Delete") { asking = true }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Raised,
        title = { Text("Delete this photo?") },
        text = { Text("It is removed from your phone for good, with its original.", color = Quiet) },
        confirmButton = { TextAction("Delete photo") { asking = false; act.delete(photo) } },
        dismissButton = { TextAction("Keep") { asking = false } },
    )
}

@Composable
private fun ZoomPicture(photo: Photo, name: String, source: PictureSource) {
    val uri = photo.uri
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val fit = load(uri) { source.large(uri, FIT) }
    // every pixel, but only once someone looks closely
    val close = scale > 1.5f
    val full = load(uri to close) { if (close) source.large(uri, Int.MAX_VALUE) else null }
    fun move(newScale: Float, pan: Offset, size: IntSize) {
        scale = newScale.coerceIn(1f, 8f)
        val reach = Offset(size.width * (scale - 1f) / 2f, size.height * (scale - 1f) / 2f)
        offset = Offset((offset.x + pan.x).coerceIn(-reach.x, reach.x), (offset.y + pan.y).coerceIn(-reach.y, reach.y))
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().pointerInput(uri) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                do {
                    val event = awaitPointerEvent()
                    // with one finger on an unzoomed photo, the swipe belongs to the pager
                    if (event.changes.count { it.pressed } > 1 || scale > 1f) {
                        move(scale * event.calculateZoom(), event.calculatePan(), size)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                } while (event.changes.any { it.pressed })
            }
        }.pointerInput(uri) {
            detectTapGestures(onDoubleTap = { tap ->
                if (scale > 1f) move(1f, Offset.Zero, size)
                else move(3f, Offset(size.width / 2f - tap.x, size.height / 2f - tap.y) * 2f, size)
            })
        },
        Alignment.Center,
    ) {
        (full ?: fit)?.let {
            Box(Modifier.aspectRatio(it.width.toFloat() / it.height)) {
                Image(it.asImageBitmap(), name, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
                // out of the way while looking closely
                if (scale == 1f) labelOf(photo.name)?.let { (kind, look) -> PhotoLabel("$kind · $look", Modifier.align(Alignment.BottomStart).padding(12.dp)) }
            }
        }
    }
}

class FilmActions(val cancel: () -> Unit = {}, val look: (String) -> Unit = {}, val save: () -> Unit = {})

/** Gives a photo another film, from its original. */
@Composable
fun ChangeFilm(picture: Bitmap?, looks: List<Look>, lookId: String, samples: Map<String, Bitmap>, problem: String?, working: Boolean, act: FilmActions) = Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextAction("Cancel", enabled = !working, onClick = act.cancel)
        Text(looks.find { it.id == lookId }?.fullName.orEmpty(), Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        FilledAction(if (working) "Saving" else "Save", enabled = !working && picture != null, onClick = act.save)
    }
    Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
        if (picture != null) Image(picture.asImageBitmap(), "The photo with the chosen film", Modifier.fillMaxSize())
        else Text(problem ?: "Opening the photo", color = Quiet)
    }
    if (problem != null && picture != null) Text(problem, Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center)
    LookStrip(looks, lookId, samples, act.look)
    Text("Saves a new photo. This one stays as it is.", Modifier.fillMaxWidth().padding(12.dp), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}
