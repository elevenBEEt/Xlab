package com.xlab.camera.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.Photo
import com.xlab.camera.save.afterEdit
import com.xlab.camera.save.deletePhotos
import com.xlab.camera.save.dropEdit
import com.xlab.camera.save.originals
import com.xlab.camera.save.photos
import com.xlab.camera.save.pictureOf
import com.xlab.camera.save.untouchedOf
import com.xlab.camera.save.thumbnailOf
import com.xlab.camera.ui.edit.EditPage
import com.xlab.core.look.Look
import com.xlab.core.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun Context.openPicture(uri: Uri, longSide: Int): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        val scale = longSide.toFloat() / maxOf(info.size.width, info.size.height)
        if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
    }
}.onFailure { Diagnostics.log("Could not open a photo", it) }.getOrNull()

/** Opens on the newest photo. From there: swipe, see all, or edit. */
@Composable
fun PhotosPage(model: CameraModel, settings: Settings, looks: List<Look>, leave: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<Photo>?>(null) }
    var changes by remember { mutableIntStateOf(0) }
    var at by rememberSaveable { mutableIntStateOf(0) }
    var grid by rememberSaveable { mutableStateOf(false) }
    var viaGrid by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Photo?>(null) }
    var tab by rememberSaveable { mutableStateOf(PhotoTab.XLAB) }
    // the kept edit that is open, and whether its photo led there
    var seen by rememberSaveable { mutableStateOf<String?>(null) }
    var viaPhoto by rememberSaveable { mutableStateOf(false) }
    val saving by model.app.pending.collectAsStateWithLifecycle()
    val moved by model.app.filesMoved.collectAsStateWithLifecycle()
    val source = remember { PictureSource(context::thumbnailOf, context::openPicture) }

    // Android shows its own list of photos and lets the app read only the one that was chosen
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) editing = Photo(uri, "", uri, foreign = true) }

    LaunchedEffect(saving, changes, moved) {
        list = withContext(Dispatchers.IO) {
            runCatching {
                val originals = context.originals()
                // the store reads its files the first time
                context.photos(originals).also { model.app.edits.match(it, originals) }
            }.onFailure { Diagnostics.log("Could not list photos", it) }.getOrDefault(emptyList())
        }
    }
    // filled once the photos are listed, off the main thread
    val edits = if (list == null) emptyMap() else model.app.edits.edits.collectAsStateWithLifecycle().value
    val newest = remember(edits) { edits.values.sortedByDescending { it.changed } }
    val openEdit = newest.find { it.id == seen }.takeIf { tab == PhotoTab.EDITS }
    fun closeEditor() {
        // a photo from elsewhere is only to be found among the edits
        editing?.let { if (it.uri == it.original && it.uri in model.app.edits.edits.value) { tab = PhotoTab.EDITS; viaPhoto = false; seen = null } }
        editing = null
    }
    fun back() = when {
        editing != null -> closeEditor()
        openEdit != null && viaPhoto -> {
            seen = null
            tab = PhotoTab.XLAB
        }
        openEdit != null -> seen = null
        !grid && viaGrid -> grid = true
        else -> leave()
    }
    BackHandler(onBack = ::back)
    val all = list ?: return
    val edited = editing
    val correction by rememberUpdatedState(settings.correction())
    val pictures = remember { EditPictures({ kept, longSide -> model.app.pictureOf(kept, correction, longSide) }, { model.app.untouchedOf(it, correction) }) }
    val tabs = @Composable { PhotoTabs(tab) { tab = it; seen = null; if (it == PhotoTab.XLAB) grid = true } }
    when {
        edited?.original != null -> EditPage(model, settings, looks, edited, edited.original, ::closeEditor) { made ->
            scope.launch {
                val fresh = withContext(Dispatchers.IO) { runCatching { context.photos() }.getOrDefault(all) }
                list = fresh
                at = fresh.indexOfFirst { it.uri == made }.coerceAtLeast(0)
                if (edited.uri == edited.original || tab == PhotoTab.EDITS) {
                    // it was opened from a grid, and now there is a copy to look at
                    viaGrid = true
                    grid = false
                }
                tab = PhotoTab.XLAB
                seen = null
                editing = null
                model.showLatest()
            }
        }
        openEdit != null -> EditViewer(
            newest, newest.indexOf(openEdit), pictures,
            EditViewerActions(::back, { seen = null }, { seen = it.id }, { editing = it.photo }) { kept ->
                // the viewer moves to the next one by itself, and stays open as long as this names one that is there
                seen = newest.firstOrNull { it != kept }?.id
                model.app.edits.drop(kept.photo.uri)
                scope.launch(Dispatchers.IO) { model.app.afterEdit(kept.photo) }
            },
        )
        tab == PhotoTab.EDITS -> EditsGrid(newest, pictures, leave, { seen = it.id; viaPhoto = false }, tabs)
        grid || all.isEmpty() -> PhotoGrid(
            all, saving, source, leave, edited = edits.keys, bottom = tabs,
            pick = { choose.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            open = {
                at = it
                viaGrid = true
                grid = false
            },
            deleteSelected = { chosen ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        context.deletePhotos(chosen, all) { model.app.dropEdit(it.uri) }
                        // also when this page was left in the meantime
                        model.showLatest()
                    }
                    changes++
                }
            },
        )
        else -> PhotoViewer(
            all, at, saving, source,
            ViewerActions(
                back = ::back, all = { grid = true }, moved = { at = it },
                share = { photo ->
                    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, photo.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, "Share photo"))
                },
                edit = { editing = it },
                seeEdit = { photo ->
                    seen = edits[photo.uri]?.id
                    viaPhoto = true
                    tab = PhotoTab.EDITS
                },
                delete = { photo ->
                    scope.launch {
                        withContext(Dispatchers.IO) { context.deletePhotos(listOf(photo), all) { model.app.dropEdit(it.uri) } }
                        changes++
                        model.showLatest()
                    }
                },
            ),
            edits.keys,
        )
    }
}
