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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.Photo
import com.xlab.camera.save.deletePhotos
import com.xlab.camera.save.photos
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
    val saving by model.app.pending.collectAsStateWithLifecycle()
    val moved by model.app.filesMoved.collectAsStateWithLifecycle()
    val source = remember { PictureSource(context::thumbnailOf, context::openPicture) }

    // Android shows its own list of photos and lets the app read only the one that was chosen
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> if (uri != null) editing = Photo(uri, "", uri, foreign = true) }

    LaunchedEffect(saving, changes, moved) {
        list = withContext(Dispatchers.IO) {
            // reads its files the first time
            model.app.edits
            runCatching { context.photos() }.onFailure { Diagnostics.log("Could not list photos", it) }.getOrDefault(emptyList())
        }
    }
    fun back() = when {
        editing != null -> editing = null
        !grid && viaGrid -> grid = true
        else -> leave()
    }
    BackHandler(onBack = ::back)
    val all = list ?: return
    val edited = editing
    val edits by model.app.edits.edits.collectAsStateWithLifecycle()
    when {
        edited?.original != null -> EditPage(model, settings, looks, edited, edited.original, { editing = null }) { made ->
            scope.launch {
                val fresh = withContext(Dispatchers.IO) { runCatching { context.photos() }.getOrDefault(all) }
                list = fresh
                at = fresh.indexOfFirst { it.uri == made }.coerceAtLeast(0)
                if (edited.uri == edited.original) {
                    // it was opened from the grid, and now there is a copy to look at
                    viaGrid = true
                    grid = false
                }
                editing = null
                model.showLatest()
            }
        }
        grid || all.isEmpty() -> PhotoGrid(
            all, saving, source, leave, edited = edits.keys,
            pick = { choose.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            open = {
                at = it
                viaGrid = true
                grid = false
            },
            deleteSelected = { chosen ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        context.deletePhotos(chosen, all) { model.app.edits.drop(it.uri) }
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
                delete = { photo ->
                    scope.launch {
                        withContext(Dispatchers.IO) { context.deletePhotos(listOf(photo), all) { model.app.edits.drop(it.uri) } }
                        changes++
                        model.showLatest()
                    }
                },
            ),
            edits.keys,
        )
    }
}
