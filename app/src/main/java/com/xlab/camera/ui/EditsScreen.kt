package com.xlab.camera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.KeptEdit
import com.xlab.camera.ui.edit.lettersAreLarge
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Reads what an edit looks like, and the same photo without it, off the main thread. */
class EditPictures(val edited: (KeptEdit, longSide: Int) -> Bitmap?, val untouched: (KeptEdit) -> Bitmap?)

/** The lists of photos, in the order of their tabs. */
internal enum class PhotoTab(val title: String, val glyph: Glyph) { XLAB("Xlab", Glyph.CAMERA), GALLERY("Gallery", Glyph.PICTURE), EDITS("Edits", Glyph.EDIT) }

@Composable
internal fun PhotoTabs(open: PhotoTab, choose: (PhotoTab) -> Unit) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).clip(RoundedCornerShape(18.dp)).background(PanelSurface).padding(4.dp).selectableGroup(),
) {
    for (tab in PhotoTab.entries) {
        val on = tab == open
        Tool(
            tab.glyph, tab.title,
            Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (on) Accent else Color.Transparent).selectable(on, role = Role.Tab) { choose(tab) },
            if (on) Bright else Quiet,
        )
    }
}

/** Such as "5 min ago", "Yesterday" or "29 Dec". */
internal fun ago(then: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val day = Instant.ofEpochMilli(then).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val minutes = (now - then) / 60_000
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        day == today -> "${minutes / 60} h ago"
        day == today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMM" else "d MMM yyyy", Locale.US))
    }
}

/** Photos of one day, each with its place in the whole list. */
internal class Day<T>(val title: String, val photos: List<IndexedValue<T>>)

/** Such as "Today", "Yesterday" or "28 December". [photos] are in order already, and those without a time stay with the ones before. */
internal fun <T> daysOf(photos: List<T>, now: Long, zone: ZoneId = ZoneId.systemDefault(), time: (T) -> Long?): List<Day<T>> {
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = mutableListOf<Pair<LocalDate?, MutableList<IndexedValue<T>>>>()
    for (each in photos.withIndex()) {
        val day = time(each.value)?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        if (days.isEmpty() || day != null && day != days.last().first) days += day to mutableListOf()
        days.last().second += each
    }
    return days.map { (day, all) ->
        Day(when (day) {
            null -> ""
            today -> "Today"
            today.minusDays(1) -> "Yesterday"
            else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMMM" else "d MMMM yyyy", Locale.US))
        }, all)
    }
}

@Composable
internal fun DayTitle(title: String) = Text(title, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium, maxLines = 1)

/** Every kept edit as it looks now, the one changed last first. */
@Composable
internal fun EditsGrid(edits: List<KeptEdit>, pictures: EditPictures, back: () -> Unit, open: (KeptEdit) -> Unit, grid: LazyGridState = rememberLazyGridState(), bottom: @Composable () -> Unit = {}) = Column(Modifier.fillMaxSize()) {
    ScreenTitle("Photos", back) { if (edits.isNotEmpty() && !lettersAreLarge()) Text("${edits.size}", color = Quiet, style = MaterialTheme.typography.bodyLarge) }
    if (edits.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        GlyphIcon(Glyph.EDIT, Modifier.padding(bottom = 14.dp).size(40.dp), Track)
        Text("No edits yet", style = MaterialTheme.typography.titleLarge)
        Text("A photo you change in the editor appears here. It is kept by itself.", Modifier.padding(top = 6.dp), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
    } else LazyVerticalGrid(
        GridCells.Fixed(2), Modifier.weight(1f).fillMaxWidth(), grid, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(edits, key = { it.id }) { kept ->
            val picture = load(kept.id to kept.changed) { pictures.edited(kept, TILE) }
            val time = ago(kept.changed, System.currentTimeMillis())
            Column(Modifier.clickable(role = Role.Button) { open(kept) }.semantics { contentDescription = "Edit, $time" }) {
                Box(Modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(12.dp)).background(Raised)) {
                    if (picture != null) Image(picture.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Text(time, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        }
    }
    bottom()
}

/** Enough for half the width of the screen. */
private const val TILE = 800

internal class EditViewerActions(
    val back: () -> Unit = {},
    val all: () -> Unit = {},
    val moved: (KeptEdit) -> Unit = {},
    val goOn: (KeptEdit) -> Unit = {},
    val delete: (KeptEdit) -> Unit = {},
)

/** One edit at a time. Holding it shows the photo as it was. */
@Composable
internal fun EditViewer(edits: List<KeptEdit>, at: Int, pictures: EditPictures, act: EditViewerActions) = Column(Modifier.fillMaxSize()) {
    val pager = rememberPagerState(at.coerceIn(0, edits.size - 1)) { edits.size }
    var asking by remember { mutableStateOf(false) }
    val kept = edits[pager.currentPage.coerceIn(0, edits.size - 1)]
    LaunchedEffect(pager, edits) { snapshotFlow { pager.settledPage }.collect { page -> edits.getOrNull(page)?.let(act.moved) } }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        GlyphAction(Glyph.BACK, "Back", onClick = act.back)
        Text("Edited " + ago(kept.changed, System.currentTimeMillis()).replaceFirstChar { if (it in "JY") it.lowercaseChar() else it }, Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        GlyphAction(Glyph.GRID, "All edits", onClick = act.all)
    }
    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { edits[it].id }, pageSpacing = 16.dp) { page ->
        val each = edits[page]
        val key = each.id to each.changed
        var held by remember(key) { mutableStateOf(false) }
        // stays once it was asked for
        var wanted by remember(key) { mutableStateOf(false) }
        val before = load(key to wanted) { if (wanted) pictures.untouched(each) else null }
        Box {
            ZoomPicture(key, "Edit ${page + 1} of ${edits.size}", before.takeIf { held }, { held = it; if (it) wanted = true }) { pictures.edited(each, it) }
            PicturePill(if (held) "Original" else "Hold to see the original", Modifier.align(Alignment.BottomCenter))
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        @Composable fun action(glyph: Glyph, name: String, onClick: () -> Unit) =
            Tool(glyph, name, Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button, onClick = onClick))
        action(Glyph.EDIT, "Keep editing") { act.goOn(kept) }
        action(Glyph.DELETE, "Delete edit") { asking = true }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Raised,
        title = { Text("Delete this edit?") },
        text = { Text("What you changed is lost. The photo itself stays, and so do pictures you saved.", color = Quiet) },
        confirmButton = { TextAction("Delete") { asking = false; act.delete(kept) } },
        dismissButton = { TextAction("Keep") { asking = false } },
    )
}
