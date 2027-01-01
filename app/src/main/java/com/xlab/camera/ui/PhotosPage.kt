package com.xlab.camera.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.GalleryPhoto
import com.xlab.camera.save.Photo
import com.xlab.camera.save.Sees
import com.xlab.camera.save.afterDeleting
import com.xlab.camera.save.deletePhotos
import com.xlab.camera.save.dropEdit
import com.xlab.camera.save.gallery
import com.xlab.camera.save.galleryPermissions
import com.xlab.camera.save.openedAt
import com.xlab.camera.save.originals
import com.xlab.camera.save.photos
import com.xlab.camera.save.pictureOf
import com.xlab.camera.save.sees
import com.xlab.camera.save.thumbnailOf
import com.xlab.camera.save.untouchedOf
import com.xlab.camera.ui.edit.EditPage
import com.xlab.core.look.Look
import com.xlab.core.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Context.openPicture(uri: Uri, longSide: Int): Bitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        // one of 200 megapixels would not fit into the memory
        val scale = openedAt(info.size.width, info.size.height, longSide)
        if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
    }
}.onFailure { Diagnostics.log("Could not open a photo", it) }.getOrNull()

private tailrec fun Context.findActivity(): android.app.Activity? = this as? android.app.Activity ?: (this as? android.content.ContextWrapper)?.baseContext?.findActivity()

private val Context.asked get() = getSharedPreferences("gallery", Context.MODE_PRIVATE)

/** Whether the phone's photos were asked for before. From now on they were. */
private fun Context.askedForGallery(): Boolean = asked.getBoolean("asked", false).also { asked.edit().putBoolean("asked", true).apply() }

/** Android wants a reason after the first no. Before it, and after the second, it does not, and after the second it no longer asks either. */
private fun Context.wantsAReason() = findActivity()?.shouldShowRequestPermissionRationale(galleryPermissions.first()) == true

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
    var from by rememberSaveable { mutableStateOf<PhotoTab?>(null) }
    val saving by model.app.pending.collectAsStateWithLifecycle()
    val moved by model.app.filesMoved.collectAsStateWithLifecycle()
    val source = remember { PictureSource(context::thumbnailOf, context::openPicture) }

    // the gallery: what may be seen of it, the photo and the album that are open, and how often it was listed
    var sees by remember { mutableStateOf(context.sees()) }
    var gallery by remember { mutableStateOf<List<GalleryPhoto>?>(null) }
    var looking by rememberSaveable { mutableStateOf<Uri?>(null) }
    var album by rememberSaveable { mutableStateOf<String?>(null) }
    var resumed by remember { mutableIntStateOf(0) }
    val places = PhotoTab.entries.associateWith { rememberLazyGridState() }
    var reason by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val before = sees
        sees = context.sees()
        resumed++
        // with a reason before or after it, the question was on the screen. Without one it was either closed, or Android said no by itself
        val shown = reason || context.wantsAReason()
        if (shown) context.asked.edit().putBoolean("refused", true).apply()
        val inVain = !shown && before == Sees.NOTHING && sees == Sees.NOTHING && context.asked.getBoolean("refused", false)
        if (inVain) context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
    }
    fun askForAll() {
        reason = context.wantsAReason()
        ask.launch(galleryPermissions)
    }
    LifecycleResumeEffect(Unit) {
        // it can be changed in the settings of the phone, and other apps add photos
        sees = context.sees()
        resumed++
        onPauseOrDispose {}
    }
    LaunchedEffect(tab, sees, resumed) {
        if (tab != PhotoTab.GALLERY || sees == Sees.NOTHING) return@LaunchedEffect
        gallery = withContext(Dispatchers.IO) { runCatching { context.gallery().also { all -> model.app.edits.matchGallery(all.map { it.photo }) } }.onFailure { Diagnostics.log("Could not list the gallery", it) }.getOrDefault(emptyList()) }
    }
    LaunchedEffect(tab) {
        // asked once without a tap. After that it is up to the button
        if (tab == PhotoTab.GALLERY && sees == Sees.NOTHING && !context.askedForGallery()) askForAll()
    }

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
    fun back() = when {
        editing != null -> editing = null
        openEdit != null -> {
            seen = null
            from?.let { tab = it }
            from = null
        }
        tab == PhotoTab.GALLERY && looking != null -> looking = null
        !grid && viaGrid -> grid = true
        else -> leave()
    }
    BackHandler(onBack = ::back)
    fun share(photo: Photo) {
        val send = Intent(Intent.ACTION_SEND).setType(context.contentResolver.getType(photo.uri) ?: "image/jpeg").putExtra(Intent.EXTRA_STREAM, photo.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share photo"))
    }
    fun seeEdit(photo: Photo) {
        seen = edits[photo.uri]?.id
        from = tab
        tab = PhotoTab.EDITS
    }
    val inAlbum = remember(gallery, album) { gallery.orEmpty().filter { album == null || it.album == album } }
    val all = list ?: return
    val edited = editing
    val correction by rememberUpdatedState(settings.correction())
    val pictures = remember { EditPictures({ kept, longSide -> model.app.pictureOf(kept, correction, longSide) }, { model.app.untouchedOf(it, correction) }) }
    val tabs = @Composable { PhotoTabs(tab) { tab = it; seen = null; if (it == PhotoTab.XLAB) grid = true; looking = null } }
    when {
        edited?.original != null -> EditPage(model, settings, looks, edited, edited.original, { editing = null }) { made ->
            scope.launch {
                val fresh = withContext(Dispatchers.IO) { runCatching { context.photos() }.getOrDefault(all) }
                list = fresh
                at = fresh.indexOfFirst { it.uri == made }.coerceAtLeast(0)
                if (tab != PhotoTab.XLAB) {
                    // it was opened from a grid, and now there is a copy to look at
                    viaGrid = true
                    grid = false
                }
                tab = PhotoTab.XLAB
                seen = null
                looking = null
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
                scope.launch(Dispatchers.IO) { model.app.afterDeleting(kept.photo) }
            },
        )
        tab == PhotoTab.EDITS -> EditsGrid(newest, pictures, leave, { seen = it.id; from = null }, places.getValue(tab), tabs)
        tab == PhotoTab.GALLERY && sees != Sees.NOTHING && inAlbum.any { it.photo.uri == looking } -> PhotoViewer(
            inAlbum.map { it.photo }, inAlbum.indexOfFirst { it.photo.uri == looking }, saving, source,
            ViewerActions(::back, { looking = null }, { i -> inAlbum.getOrNull(i)?.let { looking = it.photo.uri } }, ::share, { editing = it }, delete = null, seeEdit = ::seeEdit), edits.keys,
            about = { p -> inAlbum.find { it.photo.uri == p.uri }.let { it?.taken?.let(::dateAndTime) to it?.albumName } },
        )
        tab == PhotoTab.GALLERY -> GalleryGrid(gallery, sees, album, source, leave, { album = it }, ::askForAll, { looking = it.photo.uri }, places.getValue(tab), tabs)
        grid || all.isEmpty() -> PhotoGrid(
            all, saving, source, leave, edited = edits.keys, bottom = tabs, grid = places.getValue(PhotoTab.XLAB),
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
                share = ::share,
                edit = { editing = it },
                seeEdit = ::seeEdit,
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
