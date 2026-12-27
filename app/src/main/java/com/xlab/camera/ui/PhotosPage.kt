package com.xlab.camera.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.Photo
import com.xlab.camera.save.deletePhoto
import com.xlab.camera.save.deletePhotos
import com.xlab.camera.save.loadOriginal
import com.xlab.camera.save.photos
import com.xlab.camera.save.saveAgain
import com.xlab.camera.save.showEdited
import com.xlab.camera.save.timeOf
import com.xlab.camera.save.thumbnailOf
import com.xlab.core.look.LUT_SIZE
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.extrasOf
import com.xlab.core.render.half
import com.xlab.core.render.turnedSize
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    LaunchedEffect(saving, changes, moved) {
        list = withContext(Dispatchers.IO) { runCatching { context.photos() }.onFailure { Diagnostics.log("Could not list photos", it) }.getOrDefault(emptyList()) }
    }
    fun back() = when {
        editing != null -> editing = null
        !grid && viaGrid -> grid = true
        else -> leave()
    }
    BackHandler(onBack = ::back)
    val all = list ?: return
    val edited = editing
    when {
        edited?.original != null -> EditPage(model, settings, looks, edited, edited.original, { editing = null }) { made ->
            scope.launch {
                val fresh = withContext(Dispatchers.IO) { runCatching { context.photos() }.getOrDefault(all) }
                list = fresh
                at = fresh.indexOfFirst { it.uri == made }.coerceAtLeast(0)
                editing = null
                model.showLatest()
            }
        }
        grid || all.isEmpty() -> PhotoGrid(
            all, saving, source, leave,
            open = {
                at = it
                viaGrid = true
                grid = false
            },
            deleteSelected = { chosen ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        context.deletePhotos(chosen, all)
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
                        withContext(Dispatchers.IO) { runCatching { context.deletePhoto(photo, all) }.onFailure { Diagnostics.log("Could not delete a photo", it) } }
                        changes++
                        model.showLatest()
                    }
                },
            ),
        )
    }
}

@Composable
private fun EditPage(model: CameraModel, settings: Settings, looks: List<Look>, photo: Photo, original: Uri, cancel: () -> Unit, saved: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var id by rememberSaveable { mutableStateOf(model.lookId.value) }
    var picture by remember { mutableStateOf<PackedImage?>(null) }
    var rough by remember { mutableStateOf<PackedImage?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var samples by remember { mutableStateOf(emptyMap<String, Bitmap>()) }
    var edit by remember { mutableStateOf(Edit(shape = settings.text(Keys.ASPECT))) }
    var extras by remember { mutableStateOf(extrasOf(settings)) }
    var problem by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val look = looks.find { it.id == id } ?: looks.first()
    val tables = model.app.looks
    val taken = remember(photo) { timeOf(photo.name) ?: 0 }
    val oneAtATime = remember { Mutex() }
    fun table(size: Int) = bakeLook(look, settings.correction().let { it.copy(brightness = it.brightness + edit.brightness) }, tables.table(look), size)

    LaunchedEffect(original) {
        withContext(Dispatchers.IO) { runCatching { context.loadOriginal(original, 1800) } }
            .onSuccess {
                rough = withContext(Dispatchers.Default) { it.half() }
                picture = it
            }
            .onFailure {
                Diagnostics.log("Could not open an original", it)
                problem = "This photo could not be opened"
            }
        val whole = picture ?: return@LaunchedEffect
        samples = withContext(Dispatchers.Default) {
            val w = 96
            val h = 128
            val small = Bitmap.createBitmap(IntArray(w * h) {
                val v = whole.data[(it / w * whole.height / h) * whole.width + it % w * whole.width / w]
                (0xff shl 24) or ((v shr 22 and 255) shl 16) or ((v shr 12 and 255) shl 8) or (v shr 2 and 255)
            }, w, h, Bitmap.Config.ARGB_8888)
            looks.associate { it.id to lookSample(small, bakeLook(it, settings.correction(), tables.table(it), 17), it) }
        }
    }
    suspend fun draw(from: PackedImage, size: Int) {
        shown = withContext(Dispatchers.Default) { oneAtATime.withLock { showEdited(from, look, table(size), edit, extras, taken) } }
    }
    // a small copy follows the finger, and the clear one comes once it rests
    val now by rememberUpdatedState<suspend () -> Unit> { rough?.let { draw(it, 17) } }
    val film by rememberUpdatedState(look)
    LaunchedEffect(Unit) { snapshotFlow { listOf(rough, film, edit, extras) }.conflate().collect { now() } }
    LaunchedEffect(picture, look, edit, extras) {
        delay(250)
        picture?.let { draw(it, LUT_SIZE) }
    }
    EditPhoto(
        shown, visibleLooks(looks, settings, look.id), look.id, samples, edit, extras, problem, working,
        EditActions(
            cancel, { id = it }, { edit = it }, { extras = it },
            move = { dx, dy, factor ->
                picture?.let { p ->
                    val (w, h) = turnedSize(p.width, p.height, edit.quarter, edit.angle)
                    edit = edit.moved(dx, dy, factor, w, h)
                }
            },
            save = {
                working = true
                problem = null
                scope.launch {
                    runCatching { withContext(Dispatchers.Default) { context.saveAgain(original, look, table(LUT_SIZE), settings, edit, extras) } }
                        .onSuccess(saved)
                        .onFailure {
                            Diagnostics.log("Saving an edited photo failed", it)
                            problem = "The photo was not saved: ${it.message}"
                            working = false
                        }
                }
            },
        ),
    )
}
