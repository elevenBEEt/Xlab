package com.xlab.camera.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.camera.CameraState
import com.xlab.camera.camera.buildDeviceReport
import com.xlab.camera.render.LookPreview
import com.xlab.camera.save.originals
import com.xlab.camera.shareText
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import com.xlab.core.raw.PackedImage
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import com.xlab.core.settings.exportBackup
import com.xlab.core.settings.importBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the phone's sensors and buttons tell the interface. */
class PhoneInput(val degrees: () -> Int, var onVolumeKey: ((up: Boolean) -> Boolean)? = null)

@Composable
fun XlabApp(model: CameraModel, input: PhoneInput, tilt: Float?) {
    var page by rememberSaveable { mutableStateOf("camera") }
    var editing by rememberSaveable { mutableStateOf("neutral") }
    var backTo by rememberSaveable { mutableStateOf("camera") }
    val context = LocalContext.current
    val settings by model.settings.collectAsStateWithLifecycle()
    val looks by model.looks.collectAsStateWithLifecycle()

    fun openLook(id: String, from: String) {
        editing = id
        backTo = from
        page = "look"
    }

    if (page != "camera") BackHandler { page = if (page == "look") backTo else if (page == "phone") "settings" else "camera" }
    when (page) {
        "camera" -> CameraPage(model, input, tilt, settings, visibleLooks(looks, settings, model.lookId.collectAsStateWithLifecycle().value), { page = it }) {
            openLook(it, "camera")
        }
        "settings" -> SettingsPage(model, settings, looks, input, { page = it }) { openLook(it, "settings") }
        "phone" -> {
            val report = remember { runCatching { buildDeviceReport(model.camera.characteristics) }.getOrElse { "The camera could not be read: ${it.message}" } }
            DeviceScreen(report, { page = "settings" }) { context.shareText("Xlab camera report", report) }
        }
        "photos" -> PhotosPage(model, settings, looks) { page = "camera" }
        "look" -> LookPage(model, settings, looks, editing, { editing = it }) { page = backTo }
    }
}

private fun visibleLooks(looks: List<Look>, settings: Settings, chosen: String) =
    looks.filter { it.id !in settings.hiddenLooks() || it.id == chosen }

@Composable
private fun CameraPage(
    model: CameraModel, input: PhoneInput, tilt: Float?, settings: Settings, looks: List<Look>, go: (String) -> Unit, editLook: (String) -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val window = LocalActivity.current?.window
    val state by model.camera.state.collectAsStateWithLifecycle()
    val hasRaw by model.camera.hasRaw.collectAsStateWithLifecycle()
    val baked by model.baked.collectAsStateWithLifecycle()
    val lookId by model.lookId.collectAsStateWithLifecycle()
    val mode by model.mode.collectAsStateWithLifecycle()
    val flash by model.flash.collectAsStateWithLifecycle()
    val timer by model.timer.collectAsStateWithLifecycle()
    val exposure by model.exposure.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val countdown by model.countdown.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val saving by model.app.pending.collectAsStateWithLifecycle()
    val saveError by model.app.saveError.collectAsStateWithLifecycle()
    val last by model.app.lastPhoto.collectAsStateWithLifecycle()

    var surface by remember { mutableStateOf<Surface?>(null) }
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    // Asking on every resume would loop: the permission dialog itself pauses and resumes the screen
    var asked by rememberSaveable { mutableStateOf(false) }
    var focus by remember { mutableStateOf<Pair<Float, Float>?>(null) }
    var preview by remember { mutableStateOf<LookPreview?>(null) }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (!it) model.camera.state.value = CameraState.Denied
    }
    LifecycleResumeEffect(surface, granted) {
        granted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val target = surface
        if (granted) {
            if (target != null) model.camera.open(target)
        } else if (!asked) {
            asked = true
            ask.launch(Manifest.permission.CAMERA)
        } else {
            model.camera.state.value = CameraState.Denied
        }
        onPauseOrDispose { model.camera.close() }
    }
    LifecycleResumeEffect(preview) {
        preview?.onResume()
        onPauseOrDispose { preview?.onPause() }
    }
    DisposableEffect(settings.on(Keys.KEEP_AWAKE)) {
        if (settings.on(Keys.KEEP_AWAKE)) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(focus) {
        if (focus != null) {
            delay(5_000)
            focus = null
            model.camera.focus(null)
        }
    }
    LaunchedEffect(message, busy) {
        if (message != null && !busy) {
            delay(6_000)
            model.message.value = null
        }
    }

    val ready = state == CameraState.Ready
    fun shoot() {
        if (!ready || model.app.pending.value >= savingLimit(mode)) return
        model.shutter(input.degrees) { if (settings.on(Keys.HAPTIC)) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
    }
    DisposableEffect(settings, ready) {
        input.onVolumeKey = { up ->
            when (settings.text(Keys.VOLUME)) {
                "shutter" -> { shoot(); true }
                "exposure" -> { model.setExposure(model.exposure.value + if (up) 0.33f else -0.33f); true }
                else -> false
            }
        }
        onDispose { input.onVolumeKey = null }
    }

    CameraScreen(
        CameraUi(
            settings, looks, lookId, mode, flash, timer, exposure, ready, hasRaw || !ready, busy, countdown, saving, message ?: saveError,
            problem = when (val s = state) {
                CameraState.Denied -> "Xlab needs the camera. Allow it here, or in your phone's settings for Xlab."
                is CameraState.Error -> s.message
                else -> null
            },
            thumbnail = last?.thumbnail, focusPoint = focus, tilt = tilt, turned = input.degrees(),
        ),
        CameraActions(
            shutter = ::shoot, look = model::chooseLook, editLook = { editLook(lookId) }, mode = model::chooseMode, flash = model::nextFlash,
            timer = model::nextTimer, aspect = model::nextAspect, exposure = model::setExposure,
            focus = { x, y -> focus = x to y; model.camera.focus(x to y) },
            photos = { go("photos") }, settings = { go("settings") },
            retry = { if (granted) surface?.let(model.camera::open) else ask.launch(Manifest.permission.CAMERA) },
        ),
    ) { modifier ->
        AndroidView(
            factory = { LookPreview(it, { model.camera.previewSize }) { s -> surface = s }.also { v -> preview = v } },
            modifier = modifier,
            onRelease = { it.release() },
            update = { v -> baked?.let { v.setLook(it.look, it.lut) } },
        )
    }
}

@Composable
private fun SettingsPage(model: CameraModel, settings: Settings, looks: List<Look>, input: PhoneInput, go: (String) -> Unit, openLook: (String) -> Unit) {
    val context = LocalContext.current
    val app = model.app
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) runCatching {
            checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(exportBackup(settings, app.looks.changed()).toByteArray()) }
        }.onFailure { Diagnostics.log("Export failed", it) }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching {
            val text = checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes().decodeToString() }
            val (newSettings, newLooks) = checkNotNull(importBackup(text)) { "Not an Xlab settings file" }
            app.settings.replace(newSettings)
            newLooks.values.forEach(app.looks::save)
        }.onFailure {
            Diagnostics.log("Import failed", it)
            android.widget.Toast.makeText(context, "That is not an Xlab settings file", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    // both tools need the live camera, so they run once it is showing again
    fun onCamera(tool: () -> Unit) {
        go("camera")
        model.whenReady(tool)
    }
    SettingsScreen(
        settings, looks,
        SettingsActions(
            back = { go("camera") }, set = model::set, openLook = openLook, phone = { go("phone") },
            compare = { onCamera { model.compare(input.degrees()) } }, burst = { onCamera { model.recordBurst(input.degrees()) } },
            shareLog = { context.shareText("Xlab log", Diagnostics.read().ifEmpty { "The log is empty." }) },
            export = { export.launch("xlab-settings.txt") }, import = { import.launch(arrayOf("text/*", "application/octet-stream")) },
            resetAll = {
                app.settings.replace(Settings())
                app.looks.resetAll()
                model.lookId.value = "neutral"
            },
        ),
    )
}

@Composable
private fun LookPage(model: CameraModel, settings: Settings, looks: List<Look>, id: String, edit: (String) -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val store = model.app.looks
    val look = looks.find { it.id == id }
    if (look == null) {
        LaunchedEffect(id) { back() }
        return
    }
    var original by remember { mutableStateOf<PackedImage?>(null) }
    var sample by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(Unit) {
        original = withContext(Dispatchers.IO) { runCatching { context.originals().firstOrNull()?.let { context.loadOriginal(it, 900) } }.getOrNull() }
    }
    LaunchedEffect(original, look, settings.correction()) {
        original?.let { o -> sample = withContext(Dispatchers.Default) { showWith(o, look, bakeLook(look, settings.correction(), store.table(look))) } }
    }
    LookScreen(
        look, sample, store.isBuiltIn(id), store.isChanged(id), id in settings.hiddenLooks(), settings.text(Keys.DEFAULT_LOOK) == id,
        LookActions(
            back = back, save = store::save,
            duplicate = {
                val copy = look.copy(id = "mine-" + System.currentTimeMillis(), name = "My ${look.name}".take(30), order = look.order + 0.01f)
                store.save(copy)
                model.chooseLook(copy.id)
                edit(copy.id)
            },
            reset = {
                store.reset(id)
                if (!store.isBuiltIn(id) && model.lookId.value == id) model.chooseLook("neutral")
            },
            hide = { hide -> model.set(Keys.HIDDEN_LOOKS, (if (hide) settings.hiddenLooks() + id else settings.hiddenLooks() - id).joinToString(",")) },
            start = { model.set(Keys.DEFAULT_LOOK, id) },
            move = { step ->
                val at = looks.indexOf(look)
                looks.getOrNull(at + step)?.let { other ->
                    val beyond = looks.getOrNull(at + 2 * step)?.order ?: (other.order + step)
                    store.save(look.copy(order = (other.order + beyond) / 2f))
                }
            },
        ),
    )
}

@Composable
private fun PhotosPage(model: CameraModel, settings: Settings, looks: List<Look>, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf<List<Uri>?>(null) }
    var at by rememberSaveable { mutableIntStateOf(0) }
    var id by rememberSaveable { mutableStateOf(model.lookId.value) }
    var original by remember { mutableStateOf<PackedImage?>(null) }
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    var copy by remember { mutableStateOf<Uri?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    val saving by model.app.pending.collectAsStateWithLifecycle()

    LaunchedEffect(saving) { list = withContext(Dispatchers.IO) { runCatching { context.originals() }.getOrDefault(emptyList()) } }
    val all = list ?: return
    val uri = all.getOrNull(at)
    val look = looks.find { it.id == id } ?: looks.first()
    LaunchedEffect(uri) {
        shown = null
        original = null
        copy = null
        message = null
        if (uri != null) original = withContext(Dispatchers.IO) {
            runCatching { context.loadOriginal(uri, 1600) }.onFailure { Diagnostics.log("Could not open an original", it) }.getOrNull()
        }.also { if (it == null) message = "This photo could not be opened" }
    }
    LaunchedEffect(original, look, settings.correction()) {
        copy = null
        original?.let { o -> shown = withContext(Dispatchers.Default) { showWith(o, look, bakeLook(look, settings.correction(), model.app.looks.table(look))) } }
    }
    PhotoScreen(
        shown, at, all.size, visibleLooks(looks, settings, id), look.id, message, working, copy != null,
        PhotoActions(
            back = back, older = { if (at < all.size - 1) at++ }, newer = { if (at > 0) at-- },
            look = { id = it; message = null },
            save = {
                working = true
                scope.launch {
                    runCatching {
                        withContext(Dispatchers.Default) { context.saveAgain(uri!!, look, bakeLook(look, settings.correction(), model.app.looks.table(look)), settings) }
                    }.onSuccess {
                        copy = it
                        message = "Saved a copy with ${look.name}"
                    }.onFailure {
                        Diagnostics.log("Saving a copy failed", it)
                        message = "The copy was not saved: ${it.message}"
                    }
                    working = false
                }
            },
            share = {
                val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, copy).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                context.startActivity(Intent.createChooser(send, "Share the copy"))
            },
            gallery = {
                val target = model.app.lastPhoto.value?.uri
                val open = if (target != null) Intent(Intent.ACTION_VIEW).setDataAndType(target, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                else Intent(Intent.ACTION_VIEW).setType(MediaStore.Images.Media.CONTENT_TYPE)
                runCatching { context.startActivity(open) }.onFailure { message = "No gallery app could be opened" }
            },
        ),
    )
}
