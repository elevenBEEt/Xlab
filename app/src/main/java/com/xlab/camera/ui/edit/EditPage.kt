package com.xlab.camera.ui.edit

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.CloseUp
import com.xlab.camera.save.Photo
import com.xlab.camera.save.dateOf
import com.xlab.camera.save.editOf
import com.xlab.camera.save.letGo
import com.xlab.camera.save.loadOriginal
import com.xlab.camera.save.mayReadLater
import com.xlab.camera.save.openedAt
import com.xlab.camera.save.photos
import com.xlab.camera.save.saveAgain
import com.xlab.camera.save.sharpenFor
import com.xlab.camera.save.showCloseUp
import com.xlab.camera.save.showEdited
import com.xlab.camera.save.timeOf
import com.xlab.camera.ui.CameraModel
import com.xlab.camera.ui.correction
import com.xlab.camera.ui.hiddenLooks
import com.xlab.camera.ui.litSample
import com.xlab.camera.ui.lookSample
import com.xlab.camera.ui.visibleLooks
import com.xlab.core.edit.EDIT_TABLE
import com.xlab.core.edit.EditColor
import com.xlab.core.edit.Films
import com.xlab.core.edit.History
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Share
import com.xlab.core.edit.Worked
import com.xlab.core.edit.bakeEdit
import com.xlab.core.edit.changed
import com.xlab.core.edit.histogram
import com.xlab.core.edit.histograms
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.edit.stepTo
import com.xlab.core.edit.taking
import com.xlab.core.look.LUT_SIZE
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.render.Part
import com.xlab.core.render.colorAt
import com.xlab.core.render.extrasOf
import com.xlab.core.render.half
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

@Composable
internal fun EditPage(model: CameraModel, settings: Settings, looks: List<Look>, photo: Photo, original: Uri, cancel: () -> Unit, saved: (Uri) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // photos from before the camera had a choice of kinds were saved with a film
    val asSaved = remember(photo) { if (photo.foreign) PhotoEdit(cut = Edit(shape = "full"), extras = Extras(glow = settings.number(Keys.GLOW))) else PhotoEdit(filmOf(photo.name, looks)?.id.orEmpty(), extras = Extras(glow = settings.number(Keys.GLOW)), neutral = wasDeveloped(photo.name)) }
    // someone's own photo opens as it is: whole, and without the film and border the camera adds
    val fresh = remember(photo) {
        if (photo.foreign) return@remember asSaved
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
    val saving = model.app.pending.collectAsStateWithLifecycle().value > 0
    var part by remember { mutableStateOf<Part?>(null) }
    var close by remember { mutableStateOf<CloseUp?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    // while it is cut, all of the photo is there. The frame lies on it and needs no new picture
    var cutting by remember { mutableStateOf(false) }
    var shownWhole by remember { mutableStateOf(false) }
    var before by remember { mutableStateOf<Bitmap?>(null) }
    var beforeClose by remember { mutableStateOf<CloseUp?>(null) }
    var comparing by remember { mutableStateOf(false) }
    var small by remember { mutableStateOf<Bitmap?>(null) }
    var samples by remember { mutableStateOf(emptyMap<String, Bitmap>()) }
    var busy by remember { mutableStateOf(false) }
    var bars by remember { mutableStateOf(emptyList<List<Float>>()) }
    var family by rememberSaveable { mutableIntStateOf(0) }
    var touched by remember { mutableStateOf<Offset?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val mine by model.app.presets.presets.collectAsStateWithLifecycle()
    val edit = history.now
    // as it is in the file. Null until that was read, so leaving before then changes nothing
    val written = remember(photo) { mutableStateOf<PhotoEdit?>(null) }
    val sight = remember(edit, cutting) { edit.seen(cutting) }
    val kept by model.app.copied.collectAsStateWithLifecycle()
    val lastText = settings.text(Keys.LAST_EDIT)
    val last = remember(lastText) { parsePhotoEdit(lastText)?.takeIf { it.changed().isNotEmpty() } }
    /** Without anything done to it, but cut as it is now. */
    fun before(e: PhotoEdit) = (if (copied) PhotoEdit(neutral = start.neutral) else asSaved).copy(cut = e.cut)
    var taken by remember(photo) { mutableStateOf(timeOf(photo.name) ?: 0) }
    var large by remember { mutableStateOf<String?>(null) }
    val oneAtATime = remember { Mutex() }
    fun filmOf(e: PhotoEdit) = looks.find { it.id == e.film }
    fun films(e: PhotoEdit) = Films(if (start.neutral) looks.find { it.id == "neutral" } else null, filmOf(e), settings.correction(), model.app.looks::table)

    fun known(was: PhotoEdit) = if (was.film.isEmpty() || looks.any { it.id == was.film }) was else was.copy(film = "").also { problem = "The film of this photo is no longer in the app" }
    LaunchedEffect(original) {
        // the date it is written on with is that of the photo, not of its copy
        if (photo.foreign) taken = withContext(Dispatchers.IO) { context.dateOf(original, photo.uri.takeIf { it != original }) }
        // a photo that is opened for the first time can be a finished one of Xlab. What was done to it is already in it
        if (photo.uri != original) withContext(Dispatchers.IO) { context.editOf(photo.uri) }?.let { was ->
            start = known(was)
            history = History(start)
            copied = true
        }
        model.app.edits.of(photo.uri)?.let { history = History(known(it)) }
        written.value = history.now
        withContext(Dispatchers.IO) { runCatching { context.loadOriginal(original, 1800) { w, h -> if (openedAt(w, h) < 1f) large = "This photo has ${Math.round(w / 1e6f * h)} megapixels. It is opened and saved with 12." } } }
            .onSuccess {
                Diagnostics.log("Editor: a photo is open, ${memory()}")
                rough = withContext(Dispatchers.Default) { Worked(it.half()) }
                picture = Worked(it)
            }
            .onFailure {
                Diagnostics.log("Could not open an original", it)
                problem = if (it.message == "it is too small") "This photo is too small to edit" else if (photo.foreign && photo.uri != original) "The photo this copy was made from is gone" else "This photo could not be opened"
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
    LaunchedEffect(large) {
        delay(6_000)
        large = null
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
    // the dark corners of a film belong to the finished frame
    fun drawnFilm(s: Sight) = filmOf(s.edit)?.let { if (s.whole) it.copy(vignette = 0f) else it }
    val timer = remember(photo, settings.on(Keys.TEST_MODE)) { editTimerFor(settings) { "${context.phone()}, photo ${rough?.picture?.let { "${it.width}x${it.height}" }} while dragging" } }
    /** The steps of a picture, each with its time. The clear one is larger, so it counts on its own. */
    fun <T> made(from: Worked, e: PhotoEdit, size: Int, draw: (PackedImage, CubeLut) -> T): T {
        val clearly = if (size == LUT_SIZE) "" else ", clear picture"
        val worked = timer.part("masks and detail$clearly") { from.of(e) }
        val table = timer.part("color table$clearly") { bakeEdit(e, films(e), size) }
        return timer.part("drawing$clearly") { draw(worked, table) }
    }
    suspend fun draw(from: Worked, s: Sight, size: Int) = s.edit.let { e -> drawn { made(from, e, size) { worked, table -> showEdited(worked, drawnFilm(s), table, e, taken) } } }?.also { timer?.made(Layer.PHOTO, it, s.edit) }
    suspend fun drawClose(of: Part, s: Sight, size: Int) = (full ?: picture)?.let { from ->
        val e = s.edit
        drawn { made(from, e, size) { worked, table -> showCloseUp(worked, drawnFilm(s), table, e, taken, settings.sharpenFor(photo.foreign), of.wider(0.15f)) } }?.also { timer?.made(Layer.PHOTO, it.bitmap, e) }
    }
    // what the clear pictures on the screen were made from: a small copy that was finished late must not replace them
    var clear by remember { mutableStateOf<Sight?>(null) }
    var clearClose by remember { mutableStateOf<Pair<Part, Sight>?>(null) }
    // the curve needs only how bright it is, and three colors take longer with every move of a finger
    val colors by rememberUpdatedState(settings.on(Keys.EDIT_HISTOGRAM))
    // a small copy follows the finger, and the clear one comes once it rests
    val quick by rememberUpdatedState<suspend () -> Unit> {
        val near = part
        val from = picture
        if (near != null && from != null) {
            val s = history.now.seen(cutting)
            val e = s.edit
            val made = drawn { made(from, e, LUT_SIZE) { worked, table -> showCloseUp(worked, drawnFilm(s), table, e, taken, 0f, near.wider(0.15f)) } } ?: return@rememberUpdatedState
            timer?.made(Layer.PHOTO, made.bitmap, e)
            // someone can have moved on meanwhile
            if (part == near && clearClose != near to s) close = made
        } else rough?.let { from ->
            val s = history.now.seen(cutting)
            val made = draw(from, s, LUT_SIZE) ?: return@let
            if (clear != s) { shown = made; shownWhole = s.whole }
            // the clear picture has the same one, and leaves it to this
            bars = withContext(Dispatchers.Default) { timer.part("histogram") { brightnessOf(made, colors) } }
        }
    }
    LaunchedEffect(Unit) { snapshotFlow { Triple(rough, history.now.seen(cutting), colors) }.conflate().collect { quick() } }
    LaunchedEffect(picture, sight, looks, settings) {
        clear = null
        delay(250)
        picture?.let { from ->
            // most changes are there at once, and then nothing has to turn
            val made = coroutineScope {
                val turning = launch { delay(300); busy = true }
                try { draw(from, sight, EDIT_TABLE) } finally { turning.cancel(); busy = false }
            } ?: return@let
            shown = made
            shownWhole = sight.whole
            clear = sight
            if (part == null) timer?.cleared(sight.edit)
            if (part != null) bars = withContext(Dispatchers.Default) { brightnessOf(made, colors) }
        }
    }
    LaunchedEffect(original, part != null, saving) {
        // a photo that is being finished needs the memory more, and would be lost without it
        if (saving) full = null
        if (part == null || full != null || saving) return@LaunchedEffect
        withContext(Dispatchers.IO) { runCatching { Worked(context.loadOriginal(original), lean = true) } }
            .onSuccess {
                full = it
                Diagnostics.log("Editor: all pixels are open, ${memory()}")
            }.onFailure { Diagnostics.log("Could not open all pixels of an original", it) }
    }
    LaunchedEffect(part, full, picture, sight, looks, settings) {
        val near = part
        clearClose = null
        if (near == null) close = null else {
            delay(250)
            close = drawClose(near, sight, EDIT_TABLE)
            if (close != null) {
                clearClose = near to sight
                timer?.cleared(sight.edit)
            }
        }
    }
    LaunchedEffect(comparing) {
        // only its cut stays, or the eye would compare two different pictures
        val was = before(edit).seen(cutting)
        beforeClose = if (comparing) part?.let { drawClose(it, was, LUT_SIZE) } else null
        before = if (comparing) picture?.let { draw(it, was, LUT_SIZE) } else null
    }

    fun keep() {
        val now = history.now
        if (now == (written.value ?: return)) return
        if (now == start) model.app.edits.drop(photo.uri) else {
            if (photo.foreign && photo.uri !in model.app.edits.edits.value) context.mayReadLater(original)
            model.app.edits.keep(photo, now)
        }
        written.value = now
    }
    /** Also keeps what is on the screen, if that is the edit as it is now. */
    fun keepAll() {
        keep()
        val kept = model.app.edits.edits.value[photo.uri] ?: return
        val picture = shown ?: return
        if (kept.drawn != kept.changed && clear == Sight(history.now, false) && written.value == history.now) model.app.edits.paint(kept, picture)
    }
    LaunchedEffect(edit) {
        // not with every move of a finger
        delay(500)
        keep()
    }
    // the app can be closed from here on without another word
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { keepAll() }
    DisposableEffect(photo) { 
        onDispose {
            keepAll()
            // not before, as Android may never give it again, and someone can go on from nothing
            if (photo.foreign) context.letGo(original)
        }
     }
    fun leave() {
        if (working) return
        // whoever is next has to find it
        keepAll()
        cancel()
    }
    BackHandler(onBack = ::leave)
    EditPhoto(
        EditUi(
            before ?: shown, edit, visibleLooks(looks, settings, edit.film), samples, mine, history.canUndo, history.canRedo, bars.firstOrNull().orEmpty(), family, touched, before != null, problem ?: large, working,
            if (before != null) beforeClose else close, rough, settings.favourites().toSet(),
            bars.drop(1), before(edit).copy(cut = fresh.cut, extras = fresh.extras), start, kept != null, last != null, settings.on(Keys.EDIT_HISTOGRAM), history.previous?.stepTo(edit), history.next?.let(edit::stepTo), busy, shownWhole, timer,
        ),
        EditActions(
            ::leave,
            change = { to, key ->
                history = history.put(to, key)
                // while it is cut, only the frame follows
                timer?.changed(history.now, key, history.now.masks.size, if (cutting) setOf(Layer.HANDLES) else setOf(Layer.PHOTO, Layer.HANDLES))
            },
            done = { history = history.settled() },
            undo = { history = history.undo() },
            redo = { history = history.redo() },
            compare = { comparing = it },
            family = {
                family = it
                touched = null
            },
            pick = { at, picked ->
                val from = rough
                if (from == null) picked(null) else scope.launch {
                    val e = history.now
                    val k = withContext(Dispatchers.Default) { EditColor(e, films(e)).familyOf(colorAt(from.picture, e.cut, at.x, at.y)) }
                    if (k != null) {
                        family = k
                        touched = at
                    }
                    picked(k)
                }
            },
            whole = { cutting = it },
            // close to the whole photo, the picture on the screen is as sharp as the screen
            closer = { part = it?.takeIf { p -> (p.right - p.left) * (p.bottom - p.top) < 0.55f } },
            keepPreset = { name, shares, group -> model.app.presets.add(name, history.now, shares, group) },
            deletePreset = { model.app.presets.delete(it.id) },
            changePreset = { model.app.presets.change(it) },
            swapPresets = { a, b -> model.app.presets.swap(a.id, b.id) },
            favouriteFilm = { id, on -> model.favourite(id, on) },
            hideFilm = { id -> model.set(Keys.HIDDEN_LOOKS, (settings.hiddenLooks() + id).joinToString(",")) },
            copy = { shares -> model.app.copied.value = history.now to shares },
            paste = { kept?.let { (from, shares) -> history = history.settled().put(history.now.taking(from, shares), "paste").settled() } },
            repeat = { last?.let { from -> history = history.settled().put(history.now.taking(from, Share.colors), "repeat").settled() } },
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
                    runCatching { withContext(Dispatchers.Default) { context.saveAgain(original, filmOf(e), bakeEdit(e, films(e)), settings, e, photo.foreign, taken.takeIf { photo.foreign }) } }
                        .onSuccess {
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

private fun brightnessOf(picture: Bitmap, colors: Boolean): List<List<Float>> {
    val pixels = IntArray(picture.width * picture.height)
    picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
    return if (colors) histograms(pixels) else listOf(histogram(pixels))
}

/** What is on the screen: the photo as it will be, or [whole] while it is cut. */
private data class Sight(val edit: PhotoEdit, val whole: Boolean)

private fun PhotoEdit.seen(whole: Boolean) = Sight(if (whole) uncut() else this, whole)
