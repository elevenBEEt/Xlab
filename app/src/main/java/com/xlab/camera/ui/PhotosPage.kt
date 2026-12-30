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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.CloseUp
import com.xlab.camera.save.Photo
import com.xlab.camera.save.deletePhoto
import com.xlab.camera.save.deletePhotos
import com.xlab.camera.save.editOf
import com.xlab.camera.save.MOST_NOTES
import com.xlab.camera.save.loadOriginal
import com.xlab.core.edit.textWithin
import com.xlab.camera.save.photos
import com.xlab.camera.save.saveAgain
import com.xlab.camera.save.showCloseUp
import com.xlab.camera.save.showEdited
import com.xlab.camera.save.timeOf
import com.xlab.camera.save.thumbnailOf
import com.xlab.core.edit.EDIT_TABLE
import com.xlab.core.edit.EditColor
import com.xlab.core.edit.Films
import com.xlab.core.edit.History
import com.xlab.core.edit.Fillings
import com.xlab.core.edit.Share
import com.xlab.core.edit.Worked
import com.xlab.core.edit.changed
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.edit.taking
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.bakeEdit
import com.xlab.core.edit.histograms
import com.xlab.core.look.LUT_SIZE
import com.xlab.core.look.Look
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.render.Part
import com.xlab.core.render.colorAt
import com.xlab.core.render.extrasOf
import com.xlab.core.render.half
import com.xlab.core.render.turnedSize
import com.xlab.core.save.filmOf
import com.xlab.core.save.wasDeveloped
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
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
    // photos from before the camera had a choice of kinds were saved with a film
    val asSaved = remember(photo) { PhotoEdit(filmOf(photo.name, looks)?.id.orEmpty(), extras = Extras(glow = settings.number(Keys.GLOW)), neutral = wasDeveloped(photo.name)) }
    val fresh = remember(photo) {
        // the camera's neutral look is what a photo starts from anyway
        val film = settings.text(Keys.DEFAULT_LOOK).takeIf { id -> id != "neutral" && looks.any { it.id == id } }.orEmpty()
        asSaved.copy(film = asSaved.film.ifEmpty { film }, cut = Edit(shape = settings.text(Keys.ASPECT)), extras = extrasOf(settings))
    }
    var start by remember(photo) { mutableStateOf(fresh) }
    // its name says the film of the copy, not of the photo it was made from
    var copied by remember(photo) { mutableStateOf(false) }
    var history by remember(photo) { mutableStateOf(History(fresh)) }
    var picture by remember { mutableStateOf<Worked?>(null) }
    var rough by remember { mutableStateOf<Worked?>(null) }
    // every pixel, but only once someone looks closely
    var full by remember { mutableStateOf<Worked?>(null) }
    // what was found to fill the place of removed things, the same for every size
    var fillings by remember { mutableStateOf<Fillings?>(null) }
    val saving = model.app.pending.collectAsStateWithLifecycle().value > 0
    var part by remember { mutableStateOf<Part?>(null) }
    var close by remember { mutableStateOf<CloseUp?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var before by remember { mutableStateOf<Bitmap?>(null) }
    var beforeClose by remember { mutableStateOf<CloseUp?>(null) }
    var comparing by remember { mutableStateOf(false) }
    var small by remember { mutableStateOf<Bitmap?>(null) }
    var samples by remember { mutableStateOf(emptyMap<String, Bitmap>()) }
    var bars by remember { mutableStateOf(emptyList<List<Float>>()) }
    var busy by remember { mutableStateOf(false) }
    var family by rememberSaveable { mutableIntStateOf(0) }
    var touched by remember { mutableStateOf<Offset?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    // more brush strokes than a photo has room for
    var crowded by remember { mutableStateOf(false) }
    val mine by model.app.presets.presets.collectAsStateWithLifecycle()
    val kept by model.app.copied.collectAsStateWithLifecycle()
    val lastText = settings.text(Keys.LAST_EDIT)
    val last = remember(lastText) { parsePhotoEdit(lastText)?.takeIf { it.changed().isNotEmpty() } }
    val edit = history.now
    val taken = remember(photo) { timeOf(photo.name) ?: 0 }
    val oneAtATime = remember { Mutex() }
    fun filmOf(e: PhotoEdit) = looks.find { it.id == e.film }
    fun films(e: PhotoEdit) = Films(if (start.neutral) looks.find { it.id == "neutral" } else null, filmOf(e), settings.correction(), model.app.looks::table)

    LaunchedEffect(original) {
        withContext(Dispatchers.IO) { context.editOf(photo.uri) }?.let { was ->
            val known = was.film.isEmpty() || looks.any { it.id == was.film }
            if (!known) problem = "The film of this copy is no longer in the app"
            start = if (known) was else was.copy(film = "")
            history = History(start)
            copied = true
        }
        withContext(Dispatchers.IO) { runCatching { context.loadOriginal(original, 1800) } }
            .onSuccess {
                Diagnostics.log("Editor: a photo is open, ${memory()}")
                val little = withContext(Dispatchers.Default) { it.half() }
                val found = Fillings(little)
                fillings = found
                rough = Worked(little, found)
                picture = Worked(it, found)
            }
            .onFailure {
                Diagnostics.log("Could not open an original", it)
                problem = "This photo could not be opened"
            }
        val whole = picture?.picture ?: return@LaunchedEffect
        small = withContext(Dispatchers.Default) {
            val w = 96
            val h = 128
            Bitmap.createBitmap(IntArray(w * h) {
                val v = whole.data[(it / w * whole.height / h) * whole.width + it % w * whole.width / w]
                (0xff shl 24) or ((v shr 22 and 255) shl 16) or ((v shr 12 and 255) shl 8) or (v shr 2 and 255)
            }, w, h, Bitmap.Config.ARGB_8888)
        }
    }
    LaunchedEffect(small, looks, mine) {
        val from = small ?: return@LaunchedEffect
        samples = withContext(Dispatchers.Default) {
            val all = listOf("" to PhotoEdit()) + looks.map { it.id to PhotoEdit(it.id) } + mine.map { it.id to it.edit }
            all.associate { (id, e) -> id to lookSample(litSample(from, e.adjust), bakeEdit(e, films(e), 17), e.finish(filmOf(e))) }
        }
    }
    /** Null if there was not enough memory. What is on the screen then stays, and the smaller copy has to do from there on. */
    suspend fun <T> drawn(make: () -> T): T? = try {
        withContext(Dispatchers.Default) { oneAtATime.withLock { make() } }
    } catch (e: OutOfMemoryError) {
        Diagnostics.log("Not enough memory to show an edit, ${memory()}", e)
        full = null
        null
    }
    suspend fun draw(from: Worked, e: PhotoEdit, size: Int) = drawn { showEdited(from.of(e), filmOf(e), bakeEdit(e, films(e), size), e, taken) }
    suspend fun drawClose(of: Part, e: PhotoEdit, size: Int) = (full ?: picture)?.let { from ->
        drawn { showCloseUp(from.of(e), filmOf(e), bakeEdit(e, films(e), size), e, taken, settings.number(Keys.SHARPEN), of.wider(0.15f)) }
    }
    // what the clear pictures on the screen were made from: a small copy that was finished late must not replace them
    var clear by remember { mutableStateOf<PhotoEdit?>(null) }
    var clearClose by remember { mutableStateOf<Pair<Part, PhotoEdit>?>(null) }
    // a small copy follows the finger, and the clear one comes once it rests
    val quick by rememberUpdatedState<suspend () -> Unit> {
        val near = part
        val from = picture
        if (near != null && from != null) {
            val e = history.now
            val made = drawn { showCloseUp(from.of(e), filmOf(e), bakeEdit(e, films(e), LUT_SIZE), e, taken, 0f, near.wider(0.15f)) } ?: return@rememberUpdatedState
            // someone can have moved on meanwhile
            if (part == near && clearClose != near to e) close = made
        } else rough?.let { from ->
            val e = history.now
            val made = draw(from, e, LUT_SIZE) ?: return@let
            if (clear != e) shown = made
            // the clear picture has the same one, and leaves it to this
            bars = withContext(Dispatchers.Default) { brightnessOf(made) }
        }
    }
    LaunchedEffect(Unit) { snapshotFlow { rough to history.now }.conflate().collect { quick() } }
    LaunchedEffect(picture, edit, looks, settings) {
        clear = null
        delay(250)
        picture?.let { from ->
            // most changes are there at once, and then nothing has to turn
            val made = coroutineScope {
                val turning = launch { delay(300); busy = true }
                try { draw(from, edit, EDIT_TABLE) } finally { turning.cancel(); busy = false }
            } ?: return@let
            shown = made
            clear = edit
            if (part != null) bars = withContext(Dispatchers.Default) { brightnessOf(made) }
        }
    }
    LaunchedEffect(original, part != null, saving) {
        // a photo that is being finished needs the memory more, and would be lost without it
        if (saving) full = null
        if (part == null || full != null || saving) return@LaunchedEffect
        withContext(Dispatchers.IO) { runCatching { Worked(context.loadOriginal(original), fillings ?: return@runCatching null, lean = true) } }
            .onSuccess {
                full = it
                Diagnostics.log("Editor: all pixels are open, ${memory()}")
            }.onFailure { Diagnostics.log("Could not open all pixels of an original", it) }
    }
    LaunchedEffect(part, full, picture, edit, looks, settings) {
        val near = part
        clearClose = null
        if (near == null) close = null else {
            delay(250)
            close = drawClose(near, edit, EDIT_TABLE)
            if (close != null) clearClose = near to edit
        }
    }
    LaunchedEffect(edit) {
        delay(250)
        crowded = withContext(Dispatchers.Default) { edit.textWithin(MOST_NOTES) == null }
    }
    LaunchedEffect(comparing) {
        // only its cut stays, or the eye would compare two different pictures
        val was = (if (copied) PhotoEdit(neutral = start.neutral) else asSaved).copy(cut = edit.cut)
        beforeClose = if (comparing) part?.let { drawClose(it, was, LUT_SIZE) } else null
        before = if (comparing) picture?.let { draw(it, was, LUT_SIZE) } else null
    }

    fun leave() {
        if (working) return
        if (edit == start) cancel() else leaving = true
    }
    BackHandler(onBack = ::leave)
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false }, containerColor = Raised,
        title = { Text("Leave without saving?") },
        text = { Text("What you changed is lost. The photo itself stays as it is.", color = Quiet) },
        confirmButton = { TextAction("Leave", onClick = cancel) },
        dismissButton = { TextAction("Keep editing", tone = Color.Transparent) { leaving = false } },
    )
    EditPhoto(
        EditUi(
            before ?: shown, edit, visibleLooks(looks, settings, edit.film), samples, mine, history.canUndo, history.canRedo, bars.firstOrNull().orEmpty(), family, touched, before != null, problem ?: if (crowded) "Too many brush strokes to save. Undo the last ones." else null, working,
            if (before != null) beforeClose else close, bars.drop(1), rough?.picture, if (copied) PhotoEdit(neutral = start.neutral, cut = start.cut, extras = start.extras) else asSaved.copy(cut = fresh.cut), start,
            settings.favourites().toSet(), kept != null, last != null, history.undoes, history.redoes, settings.on(Keys.EDIT_HISTOGRAM), busy,
        ),
        EditActions(
            ::leave,
            change = { to, key -> history = history.put(to, key) },
            done = { history = history.settled() },
            undo = { history = history.undo() },
            redo = { history = history.redo() },
            compare = { comparing = it },
            family = {
                family = it
                touched = null
            },
            pick = { at ->
                rough?.let { from ->
                    scope.launch {
                        val e = history.now
                        withContext(Dispatchers.Default) { EditColor(e, films(e)).familyOf(colorAt(from.picture, e.cut, at.x, at.y)) }?.let {
                            family = it
                            touched = at
                        }
                    }
                }
            },
            move = { dx, dy, factor ->
                picture?.picture?.let { p ->
                    val e = history.now
                    val (w, h) = turnedSize(p.width, p.height, e.cut.quarter, e.cut.angle)
                    history = history.put(e.copy(cut = e.cut.moved(dx, dy, factor, w, h)), "move")
                }
            },
            // close to the whole photo, the picture on the screen is as sharp as the screen
            closer = { part = it?.takeIf { p -> (p.right - p.left) * (p.bottom - p.top) < 0.55f } },
            keepPreset = { name, shares, group -> model.app.presets.add(name, history.now, shares, group) },
            deletePreset = { model.app.presets.delete(it.id) },
            changePreset = { model.app.presets.change(it) },
            movePreset = { preset, by -> model.app.presets.move(preset.id, by) },
            favouriteFilm = { id, on -> model.favourite(id, on) },
            hideFilm = { id -> model.set(Keys.HIDDEN_LOOKS, (settings.hiddenLooks() + id).joinToString(",")) },
            copy = { shares -> model.app.copied.value = history.now to shares },
            paste = { kept?.let { (from, shares) -> history = history.settled().put(history.now.taking(from, shares), "Paste").settled() } },
            repeat = { last?.let { from -> history = history.settled().put(history.now.taking(from, Share.colors), "Same as last photo").settled() } },
            histogram = { on -> model.set(Keys.EDIT_HISTOGRAM, on.toString()) },
            save = {
                working = true
                problem = null
                // saving needs that memory
                full = null
                part = null
                scope.launch {
                    // both at once could be too much, and then the photo that is being finished would be lost
                    model.app.pending.first { it == 0 }
                    val e = history.now
                    runCatching { withContext(Dispatchers.Default) { context.saveAgain(original, filmOf(e), bakeEdit(e, films(e)), settings, e, fillings) } }
                        .onSuccess {
                            // strokes belong to this one photo
                            model.set(Keys.LAST_EDIT, PhotoEdit().taking(e, Share.colors).toText())
                            saved(it)
                        }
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

/** How much of the memory this phone gives the app is in use. */
private fun memory() = Runtime.getRuntime().let { "${(it.totalMemory() - it.freeMemory()) shr 20} of ${it.maxMemory() shr 20} MB in use" }

private fun brightnessOf(picture: Bitmap): List<List<Float>> {
    val pixels = IntArray(picture.width * picture.height)
    picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
    return histograms(pixels)
}
