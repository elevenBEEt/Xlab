package com.xlab.camera.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.GalleryPhoto
import com.xlab.camera.save.Sees

/**
 * All photos on the phone but those of Xlab.
 *
 * @param all null while they are being listed
 * @param album the one that is shown, or null for all
 */
@Composable
internal fun GalleryGrid(
    all: List<GalleryPhoto>?, sees: Sees, album: String?, source: PictureSource, back: () -> Unit, choose: (album: String?) -> Unit, allow: () -> Unit, open: (GalleryPhoto) -> Unit,
    grid: LazyGridState = rememberLazyGridState(), bottom: @Composable () -> Unit = {},
) = Column(Modifier.fillMaxSize()) {
    val albums = remember(all) { all.orEmpty().groupBy { it.album }.map { (id, photos) -> Triple(id, photos.first().albumName, photos.size) } }
    val shown = remember(all, album) { all.orEmpty().filter { album == null || it.album == album } }
    val days = remember(shown) { daysOf(shown, System.currentTimeMillis()) { it.taken } }
    ScreenTitle("Photos", back) { if (albums.size > 1 && sees != Sees.NOTHING) AlbumMenu(albums, album, all.orEmpty().size, choose) }
    when {
        sees == Sees.NOTHING -> Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            GlyphIcon(Glyph.PICTURE, Modifier.padding(bottom = 14.dp).size(40.dp), Track)
            Text("See all your photos here", textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
            Text("Tap \"Allow all\" when Android asks. Xlab only reads them. It never changes or deletes one, and it has no internet access.", Modifier.padding(top = 6.dp, bottom = 16.dp), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
            FilledAction("Allow access", onClick = allow)
        }
        else -> {
            if (sees == Sees.SOME) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text("Xlab only sees some of your photos", Modifier.weight(1f), color = Quiet, style = MaterialTheme.typography.bodyMedium)
                TextAction("Allow all", onClick = allow)
            }
            if (all != null && shown.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().padding(32.dp), Alignment.Center) { Text("No photos here", color = Quiet, style = MaterialTheme.typography.titleMedium) }
            else LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.weight(1f).fillMaxWidth(), grid,
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for (day in days) {
                    item("day ${day.photos.first().value.photo.uri}", { GridItemSpan(maxLineSpan) }) { DayTitle(day.title) }
                    items(day.photos, key = { it.value.photo.uri.toString() }) { (i, p) -> PhotoTile(p.photo.uri, i, source) { open(p) } }
                }
            }
        }
    }
    bottom()
}

@Composable
private fun AlbumMenu(albums: List<Triple<String, String, Int>>, album: String?, count: Int, choose: (String?) -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    val name = albums.find { it.first == album }?.second ?: "All albums"
    Row(Modifier.clickable(role = Role.Button) { open = true }.heightIn(min = 48.dp).padding(horizontal = 8.dp).semantics { contentDescription = "Album: $name" }, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text(name, Modifier.widthIn(max = 150.dp), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        GlyphIcon(Glyph.DOWN, Modifier.size(14.dp))
    }
    DropdownMenu(open, { open = false }, containerColor = Raised) {
        for ((id, title, photos) in listOf(Triple(null, "All albums", count)) + albums) DropdownMenuItem(
            { Text(title, color = if (id == album) Accent else Bright, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            { open = false; choose(id) }, trailingIcon = { Text("$photos", color = Quiet, style = MaterialTheme.typography.bodyMedium) },
        )
    }
}
