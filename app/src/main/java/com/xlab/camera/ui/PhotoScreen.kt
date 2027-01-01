package com.xlab.camera.ui

import androidx.compose.ui.text.style.TextOverflow
import com.xlab.camera.save.timeOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Photo
import com.xlab.camera.ui.edit.lettersAreLarge
import com.xlab.core.look.Look
import com.xlab.core.save.labelOf
import kotlin.math.sign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Reads pictures off the main thread. Null while loading or when the file is gone. */
class PictureSource(val small: (Uri) -> Bitmap?, val large: (uri: Uri, longSide: Int) -> Bitmap?)

internal const val FIT = 2200

@Composable
internal fun load(key: Any, read: () -> Bitmap?): Bitmap? =
    produceState<Bitmap?>(null, key) { value = withContext(Dispatchers.IO) { read() } }.value

/** A small label on the photo itself, readable on bright and dark pictures alike. */
@Composable
internal fun PhotoLabel(text: String, modifier: Modifier) = Text(
    text, modifier.background(Color.Black.copy(alpha = 0.6f), CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1,
)

private fun savingNote(saving: Int) = if (saving == 1) "1 photo is still being finished" else "$saving photos are still being finished"

/** What is lost. A photo from elsewhere is never deleted, only its copy. */
internal fun deletes(foreign: Boolean, one: Boolean, edited: Boolean = false) = (if (one) "It is removed from your phone for good" else "They are removed from your phone for good") +
    (if (foreign) ". A photo you opened from elsewhere stays." else if (one) ", with its original." else ", with their originals.") +
    if (edited) " What you changed in the editor is deleted too." else ""

/** One finger going over the photos: where it began, what was chosen before, and whether it adds or takes away. */
private class Sweep(val from: Int, val before: Set<Uri>, val adding: Boolean, val start: Offset)

private val EDGE = 64.dp
private val BAR = 68.dp

/**
 * Every photo, newest first. Holding one starts choosing several, and moving on without letting go chooses all on the way.
 *
 * @param deleteSelected gets the chosen photos once the person has confirmed
 */
@Composable
fun PhotoGrid(
    photos: List<Photo>, saving: Int, source: PictureSource, back: () -> Unit, open: (Int) -> Unit, deleteSelected: (List<Photo>) -> Unit = {},
    /** Those with an edit that was kept. */
    edited: Set<Uri> = emptySet(),
    /** Below the photos, unless some are being chosen. */
    bottom: @Composable () -> Unit = {},
    grid: LazyGridState = rememberLazyGridState(),
) = Column(Modifier.fillMaxSize()) {
    val places = remember(photos) { photos.withIndex().associate { (i, p) -> p.uri.toString() to i } }
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val slop = LocalViewConfiguration.current.touchSlop
    var selecting by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(emptySet<Uri>()) }
    var asking by remember { mutableStateOf(false) }
    var sweep by remember { mutableStateOf<Sweep?>(null) }
    var finger by remember { mutableStateOf(Offset.Zero) }
    // pixels a second, below zero is up
    var speed by remember { mutableFloatStateOf(0f) }
    // a photo that was finished or deleted meanwhile changes the list, and a gesture on the old one ends
    LaunchedEffect(photos) {
        sweep = null
        speed = 0f
    }
    val chosen = photos.filter { it.uri in selection }
    val days = remember(photos) { daysOf(photos, System.currentTimeMillis()) { timeOf(it.name) } }
    fun leave() {
        selecting = false
        selection = emptySet()
        sweep = null
        speed = 0f
    }
    fun toggle(photo: Photo) {
        selection = if (photo.uri in selection) selection - photo.uri else selection + photo.uri
    }
    /** The photo under a point, or with [nearest] the closest one, as a finger also passes gaps and leaves the grid. */
    fun photoAt(point: Offset, nearest: Boolean): Int? {
        val info = grid.layoutInfo
        val y = point.y + info.viewportStartOffset
        fun away(item: LazyGridItemInfo): Float {
            val dx = maxOf(item.offset.x - point.x, point.x - item.offset.x - item.size.width, 0f)
            val dy = maxOf(item.offset.y - y, y - item.offset.y - item.size.height, 0f)
            return dx * dx + dy * dy
        }
        // the name of a day is no photo
        return info.visibleItemsInfo.filter { it.key in places }.minByOrNull(::away)?.takeIf { nearest || away(it) == 0f }?.let { places[it.key] }
    }
    fun reach(point: Offset) {
        val s = sweep ?: return
        val now = photoAt(point, nearest = true) ?: return
        val passed = (minOf(s.from, now)..maxOf(s.from, now)).mapNotNull { photos.getOrNull(it)?.uri }
        selection = if (s.adding) s.before + passed else s.before - passed.toSet()
    }
    /** Faster the closer to the edge. Nothing moves before the finger does, so holding a photo near the edge is safe. */
    fun speedAt(point: Offset): Float {
        val s = sweep ?: return 0f
        if ((point - s.start).getDistance() <= slop) return 0f
        val info = grid.layoutInfo
        val zone = with(density) { EDGE.toPx() }
        val bottom = info.viewportSize.height - info.afterContentPadding
        val part = when {
            point.y < zone -> -(zone - point.y) / zone
            point.y > bottom - zone -> (point.y - bottom + zone) / zone
            else -> 0f
        }
        return part.coerceIn(-1f, 1f) * zone * 16
    }
    val direction = sign(speed)
    LaunchedEffect(direction) {
        if (direction == 0f) return@LaunchedEffect
        var before = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val moved = grid.scrollBy(speed * ((now - before) / 1e9f).coerceAtMost(0.05f))
            before = now
            reach(finger)
            if (moved == 0f && !(if (direction > 0) grid.canScrollForward else grid.canScrollBackward)) break
        }
    }
    BackHandler(enabled = selecting) { leave() }

    if (selecting) Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val all = chosen.size == photos.size
        TextAction("Cancel", tone = Color.Transparent, onClick = ::leave)
        Text("${chosen.size} selected", Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        TextAction(if (all) "None" else "All", tone = Color.Transparent) { selection = if (all) emptySet() else photos.map { it.uri }.toSet() }
    } else ScreenTitle("Photos", back) {
        if (photos.isNotEmpty()) Text("${photos.size}", Modifier.padding(end = 12.dp), color = Quiet, style = MaterialTheme.typography.bodyLarge)
    }
    if (saving > 0) Text(savingNote(saving), Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium)
    if (photos.isEmpty()) {
        Column(Modifier.weight(1f).fillMaxWidth().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            GlyphIcon(Glyph.GRID, Modifier.padding(bottom = 14.dp).size(40.dp), Track)
            Text("No photos yet", style = MaterialTheme.typography.titleLarge)
            Text("Photos you take with Xlab appear here. All others on your phone are in Gallery.", Modifier.padding(top = 6.dp), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        }
        bottom()
        return@Column
    }
    Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyVerticalGrid(
            GridCells.Fixed(3),
            Modifier.fillMaxSize().pointerInput(photos) {
                fun finish() {
                    sweep = null
                    speed = 0f
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { point ->
                        val i = photoAt(point, nearest = false)
                        if (i != null && i in photos.indices) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            val before = if (selecting) selection else emptySet()
                            selecting = true
                            finger = point
                            sweep = Sweep(i, before, photos[i].uri !in before, point)
                            reach(point)
                        }
                    },
                    onDragEnd = ::finish, onDragCancel = ::finish,
                    onDrag = { change, _ ->
                        finger = change.position
                        reach(finger)
                        speed = speedAt(finger)
                    },
                )
            },
            grid,
            // the bar lies over the last row instead of pushing the photos away under the finger
            contentPadding = PaddingValues(bottom = if (selecting) BAR + 8.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            userScrollEnabled = sweep == null,
        ) {
            for (day in days) {
                if (day.title.isNotEmpty()) item("day ${day.photos.first().value.uri}", { GridItemSpan(maxLineSpan) }) { DayTitle(day.title) }
                items(day.photos, key = { it.value.uri.toString() }) { (i, p) ->
                    PhotoTile(p.uri, i, source, selecting, p.uri in selection, { selecting = true; selection = selection + p.uri }, labelOf(p.name)?.first) {
                        // letting go after holding also counts as a tap here, but it only ends the gesture
                        if (sweep != null) Unit else if (selecting) toggle(p) else open(i)
                    }
                }
            }
        }
        if (selecting) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(BAR).background(CardSurface).padding(start = 20.dp, end = 12.dp),
            Arrangement.End, Alignment.CenterVertically,
        ) {
            FilledAction("Delete (${chosen.size})", enabled = chosen.isNotEmpty()) { asking = true }
        }
    }
    if (!selecting) bottom()
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Raised,
        title = { Text(if (chosen.size == 1) "Delete 1 photo?" else "Delete ${chosen.size} photos?") },
        text = { Text(deletes(chosen.any { it.foreign }, one = chosen.size == 1, chosen.any { it.uri in edited }), color = Quiet) },
        confirmButton = {
            FilledAction("Delete") {
                asking = false
                deleteSelected(chosen)
                leave()
            }
        },
        dismissButton = { TextAction("Keep") { asking = false } },
    )
}

@Composable
internal fun PhotoTile(photo: Uri, index: Int, source: PictureSource, selecting: Boolean = false, chosen: Boolean = false, choose: (() -> Unit)? = null, kind: String? = null, tap: () -> Unit) {
    val picture = load(photo) { source.small(photo) }
    Box(
        Modifier.aspectRatio(1f).background(Raised).clickable(role = if (selecting) Role.Checkbox else Role.Button, onClick = tap).semantics {
            contentDescription = "Photo ${index + 1}"
            if (selecting) selected = chosen
            // for screen readers, which cannot hold and drag
            else if (choose != null) onLongClick("Select") { choose(); true }
        },
    ) {
        if (picture != null) Image(picture.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        // most are normal photos, so only the others say what they are
        kind?.takeIf { it != "Photo" }?.let { PhotoLabel(it, Modifier.align(Alignment.BottomStart).padding(6.dp)) }
        if (selecting) {
            if (chosen) Box(Modifier.fillMaxSize().background(Ink.copy(alpha = 0.45f)).border(3.dp, Accent))
            Box(
                Modifier.align(Alignment.TopEnd).padding(7.dp).size(24.dp).clip(CircleShape)
                    .background(if (chosen) Accent else Ink.copy(alpha = 0.35f)).border(1.5.dp, if (chosen) Accent else Bright, CircleShape),
                Alignment.Center,
            ) { if (chosen) GlyphIcon(Glyph.CHECK, Modifier.size(16.dp), Bright) }
        }
    }
}

class ViewerActions(
    val back: () -> Unit = {},
    val all: () -> Unit = {},
    val moved: (Int) -> Unit = {},
    val share: (Photo) -> Unit = {},
    val edit: (Photo) -> Unit = {},
    /** Null where photos are only read. */
    val delete: ((Photo) -> Unit)? = {},
    val seeEdit: (Photo) -> Unit = {},
)

/** Such as 25 Dec 2026, 07:00. */
private fun takenAt(fileName: String): String? = timeOf(fileName)?.let(::dateAndTime)

internal fun dateAndTime(time: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.US).format(Date(time))

/** How a photo was made, such as HDR, Fuji Velvia. A normal photo only names its film. */
private fun madeAs(fileName: String): String? = labelOf(fileName)?.let { (kind, look) -> if (kind == "Photo") look else "$kind, $look" }

/** One photo at a time. Swipe for older and newer, pinch or double tap to look closer. */
@Composable
fun PhotoViewer(photos: List<Photo>, at: Int, saving: Int, source: PictureSource, act: ViewerActions, /** Those with an edit that was kept. */ edited: Set<Uri> = emptySet(), /** When one was taken, and how or where. */ about: (Photo) -> Pair<String?, String?> = { takenAt(it.name) to madeAs(it.name) }) = Column(Modifier.fillMaxSize()) {
    val pager = rememberPagerState(at.coerceIn(0, photos.size - 1)) { photos.size }
    var asking by remember { mutableStateOf(false) }
    LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect(act.moved) }
    val photo = photos[pager.currentPage.coerceIn(0, photos.size - 1)]
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphAction(Glyph.BACK, "Back", onClick = act.back)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            val (time, how) = about(photo)
            time?.let { Text(it, style = MaterialTheme.typography.titleMedium, maxLines = 1) }
            how?.let { Text(it, color = Quiet, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        GlyphAction(Glyph.GRID, "All photos", onClick = act.all)
    }
    if (saving > 0) Text(savingNote(saving), Modifier.fillMaxWidth(), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { photos[it].uri.toString() }, pageSpacing = 16.dp) { page ->
        val p = photos[page]
        Box {
            ZoomPicture(p.uri, "Photo ${page + 1} of ${photos.size}") { source.large(p.uri, it) }
            if (p.uri in edited) PicturePill("See your edit", Modifier.align(Alignment.BottomCenter)) { act.seeEdit(p) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        @Composable fun action(glyph: Glyph, name: String, enabled: Boolean = true, onClick: () -> Unit) =
            // a long name needs more room with large letters
            Tool(glyph, name, Modifier.weight(if (name.length > 8 && lettersAreLarge()) 1.8f else 1f).clip(RoundedCornerShape(14.dp)).clickable(enabled = enabled, role = Role.Button, onClick = onClick), if (enabled) Bright else Track)
        action(Glyph.SHARE, "Share") { act.share(photo) }
        action(Glyph.EDIT, if (photo.uri in edited) "Keep editing" else "Edit", photo.original != null) { act.edit(photo) }
        if (act.delete != null) action(Glyph.DELETE, "Delete") { asking = true }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Raised,
        title = { Text("Delete this photo?") },
        text = { Text(deletes(photo.foreign, one = true, photo.uri in edited), color = Quiet) },
        confirmButton = { TextAction("Delete photo") { asking = false; act.delete?.invoke(photo) } },
        dismissButton = { TextAction("Keep") { asking = false } },
    )
}

/** Something to do, or to know, on the picture itself. */
@Composable
internal fun PicturePill(text: String, modifier: Modifier, tap: (() -> Unit)? = null) = Box(
    modifier.padding(bottom = 16.dp).clip(CircleShape).background(Ink.copy(alpha = 0.75f)).then(if (tap == null) Modifier else Modifier.clickable(role = Role.Button, onClick = tap))
        .heightIn(min = if (tap == null) 32.dp else 48.dp).padding(horizontal = 16.dp),
    Alignment.Center,
) { Text(text, color = Bright, style = MaterialTheme.typography.labelLarge, maxLines = 1) }

@Composable
internal fun ZoomPicture(key: Any, name: String, /** Lies over it, also when zoomed. */ over: Bitmap? = null, held: (Boolean) -> Unit = {}, read: (longSide: Int) -> Bitmap?) {
    val hold by rememberUpdatedState(held)
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val fit = load(key) { read(FIT) }
    // every pixel, but only once someone looks closely
    val close = scale > 1.5f
    val full = load(key to close) { if (close) read(Int.MAX_VALUE) else null }
    fun move(newScale: Float, pan: Offset, size: IntSize) {
        scale = newScale.coerceIn(1f, 8f)
        val reach = Offset(size.width * (scale - 1f) / 2f, size.height * (scale - 1f) / 2f)
        offset = Offset((offset.x + pan.x).coerceIn(-reach.x, reach.x), (offset.y + pan.y).coerceIn(-reach.y, reach.y))
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().pointerInput(key) {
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
        }.pointerInput(key) {
            detectTapGestures(onPress = {
                try { awaitRelease() } finally { hold(false) }
            }, onLongPress = { hold(true) }, onDoubleTap = { tap ->
                if (scale > 1f) move(1f, Offset.Zero, size)
                else move(3f, Offset(size.width / 2f - tap.x, size.height / 2f - tap.y) * 2f, size)
            })
        },
        Alignment.Center,
    ) {
        (over ?: full ?: fit)?.let {
            Box(Modifier.aspectRatio(it.width.toFloat() / it.height)) {
                Image(it.asImageBitmap(), name, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
            }
        }
    }
}
