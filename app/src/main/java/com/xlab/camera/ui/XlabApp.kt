package com.xlab.camera.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CaptureResult
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.camera.CameraState
import com.xlab.camera.camera.PhoneState
import com.xlab.camera.camera.buildDeviceReport
import com.xlab.camera.render.LookPreview
import com.xlab.camera.save.loadOriginal
import com.xlab.camera.save.photos
import com.xlab.camera.save.showWith
import com.xlab.camera.shareText
import com.xlab.core.camera.AimEvent
import com.xlab.core.camera.Heat
import com.xlab.core.look.Look
import com.xlab.core.look.arranged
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
class PhoneInput(val degrees: () -> Int, val lean: () -> Float?, var onVolumeKey: ((up: Boolean) -> Unit)? = null)

@Composable
fun XlabApp(model: CameraModel, input: PhoneInput) {
    var page by rememberSaveable { mutableStateOf("camera") }
    var editing by rememberSaveable { mutableStateOf("neutral") }
    var backTo by rememberSaveable { mutableStateOf("camera") }
    val context = LocalContext.current
    val settings by model.settings.collectAsStateWithLifecycle()
    val looks by model.looks.collectAsStateWithLifecycle()

    // looking at a photo or the settings keeps the zoom, leaving the app does not
    LifecycleStartEffect(Unit) { onStopOrDispose { model.setZoom(1f) } }

    fun openLook(id: String, from: String) {
        editing = id
        backTo = from
        page = "look"
    }

    if (page != "camera" && page != "photos") BackHandler { page = if (page == "look") backTo else if (page == "phone") "settings" else "camera" }
    CompositionLocalProvider(LocalTables provides model.app.looks::table) { when (page) {
        "camera" -> CameraPage(model, input, settings, visibleLooks(looks, settings, model.lookId.collectAsStateWithLifecycle().value), { page = it }) {
            openLook(it, "camera")
        }
        "settings" -> SettingsPage(model, settings, looks, input, { page = it }) { openLook(it, "settings") }
        "phone" -> {
            val report = remember { runCatching { buildDeviceReport(model.camera.characteristics) }.getOrElse { "The camera could not be read: ${it.message}" } }
            DeviceScreen(report, { page = "settings" }) { context.shareText("Xlab camera report", report) }
        }
        "photos" -> PhotosPage(model, settings, looks) { page = "camera" }
        "look" -> LookPage(model, settings, looks, editing, { editing = it }) { page = backTo }
    } }
}

internal fun visibleLooks(looks: List<Look>, settings: Settings, chosen: String) =
    arranged(looks.filter { it.id !in settings.hiddenLooks() || it.id == chosen }, settings.favourites())

@Composable
private fun CameraPage(
    model: CameraModel, input: PhoneInput, settings: Settings, looks: List<Look>, go: (String) -> Unit, editLook: (String) -> Unit,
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
    val samples by model.samples.collectAsStateWithLifecycle()
    var tuning by rememberSaveable { mutableStateOf(false) }
    val store = model.app.looks
    if (tuning) BackHandler { tuning = false }
    val aim by model.aim.collectAsStateWithLifecycle()
    val holding by model.camera.isHolding.collectAsStateWithLifecycle()
    val zoom by model.zoom.collectAsStateWithLifecycle()
    val manual by model.manual.collectAsStateWithLifecycle()
    var preview by remember { mutableStateOf<LookPreview?>(null) }
    val testingOn = settings.on(Keys.TEST_MODE)
    var testing by remember { mutableStateOf<TestingHud?>(null) }
    LaunchedEffect(testingOn, zoom) {
        if (!testingOn) {
            testing = null
            return@LaunchedEffect
        }
        model.camera.previewTick.collect {
            val r = model.camera.lastResult
            val claimed = r?.get(CaptureResult.SENSOR_NOISE_PROFILE)
            testing = testingHud(
                settings,
                runCatching { model.camera.liveFaces(r) }.getOrDefault(emptyList()),
                runCatching { model.camera.sensorOrientation }.getOrDefault(90),
                zoom,
                model.testingShot,
                r?.get(CaptureResult.SENSOR_SENSITIVITY),
                claimed?.map { it.first }?.average()?.toFloat() ?: 0f,
                claimed?.map { it.second }?.average()?.toFloat() ?: 0f,
            )
        }
    }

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
        onPauseOrDispose {
            model.aim(AimEvent.Leave)
            model.camera.close()
        }
    }
    LifecycleResumeEffect(preview) {
        preview?.onResume()
        onPauseOrDispose { preview?.onPause() }
    }
    DisposableEffect(settings.on(Keys.KEEP_AWAKE)) {
        if (settings.on(Keys.KEEP_AWAKE)) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(message, busy) {
        if (message != null && !busy) {
            delay(6_000)
            model.message.value = null
        }
    }

    val condition by model.app.phone.condition.collectAsStateWithLifecycle()
    val warned by model.warned.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                withContext(Dispatchers.Default) { model.app.phone.read() }
                delay(PhoneState.HEADROOM_EVERY_MS)
            }
        }
    }
    LaunchedEffect(condition.heat) {
        model.camera.setCalm(condition.heat != Heat.FINE)
        // once it has cooled down, the next time deserves a new warning
        if (condition.heat == Heat.FINE) model.warned.value = Heat.FINE
    }
    val faces = settings.on(Keys.FACES)
    LaunchedEffect(faces) { model.camera.setFaces(faces) }
    if (condition.heat > warned) HeatWarning(condition.heat, condition.batteryC) { model.warned.value = condition.heat }

    val ready = state == CameraState.Ready
    fun shoot() {
        if (!ready || model.app.pending.value >= savingLimit(mode)) return
        model.shutter(input.degrees) { cue -> if (settings.on(Keys.HAPTIC)) cue.vibration()?.let(view::performHapticFeedback) }
    }
    DisposableEffect(settings, ready) {
        input.onVolumeKey = { up ->
            when (settings.text(Keys.VOLUME)) {
                "shutter" -> shoot()
                "exposure" -> model.setExposure(model.exposure.value + if (up) 0.33f else -0.33f)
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
            heat = heatSign(condition.heat, condition.batteryC), thumbnail = last?.thumbnail, focusPoint = aim?.let { it.x to it.y }, locked = holding && aim?.locked == true, tilt = input.lean, turned = input.degrees,
            samples = samples, tuning = tuning, lookChanged = store.isChanged(lookId),
            zoom = zoom, maxZoom = if (ready) model.camera.maxZoom else 1f, manual = manual,
            reach = if (ready) ManualReach(model.camera.limits, model.camera.whiteBalances, model.camera.nearest, model.camera.knowsDistance, model.camera::reading) else ManualReach(),
            testing = testing,
        ),
        CameraActions(
            shutter = ::shoot, look = model::chooseLook, tune = { tuning = !tuning }, changeLook = store::show,
            keepLook = { store.looks.value.find { it.id == lookId }?.let(store::save) }, resetLook = { store.reset(lookId) }, moreLook = { editLook(lookId) }, mode = model::chooseMode, flash = model::nextFlash,
            timer = model::nextTimer, aspect = model::nextAspect, exposure = model::setExposure,
            focus = { x, y -> model.aim(AimEvent.Tap(x, y)) },
            lock = { x, y -> view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); model.aim(AimEvent.Hold(x, y)) },
            zoom = model::setZoom, pinch = { model.setZoom(model.zoom.value * it) }, manual = { model.manual.value = it },
            favourite = { id ->
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                model.favourite(id, id !in settings.favourites())
            },
            photos = { go("photos") }, settings = { go("settings") },
            retry = { if (granted) surface?.let(model.camera::open) else ask.launch(Manifest.permission.CAMERA) },
        ),
    ) { modifier ->
        AndroidView(
            factory = { LookPreview(it, { model.camera.previewSize }, { s -> surface = s }).also { v -> preview = v; model.peekAt(v) } },
            modifier = modifier,
            onRelease = { model.stopPeekingAt(it); it.release() },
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
            sensor = { onCamera { model.measureSensor() } },
            heat = { go("camera"); model.heatTest() },
            shareLog = { context.shareText("Xlab log", Diagnostics.read().ifEmpty { "The log is empty." }) },
            export = { export.launch("xlab-settings.txt") }, import = { import.launch(arrayOf("text/*", "application/octet-stream")) },
            resetAll = {
                app.settings.replace(Settings())
                app.looks.resetAll()
                app.pattern.clear()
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
        original = withContext(Dispatchers.IO) { runCatching { context.photos().firstNotNullOfOrNull { it.original }?.let { context.loadOriginal(it, 900) } }.getOrNull() }
    }
    LaunchedEffect(original, look, settings) {
        original?.let { o -> sample = withContext(Dispatchers.Default) { showWith(o, look, bakeLook(look, settings.correction(), store.table(look)), settings.number(Keys.GLOW)) } }
    }
    LookScreen(
        look, sample, store.isBuiltIn(id), store.isChanged(id), id in settings.hiddenLooks(), settings.text(Keys.DEFAULT_LOOK) == id, id in settings.favourites(),
        LookActions(
            back = back, save = store::save,
            duplicate = {
                val copy = look.copy(id = "mine-" + System.currentTimeMillis(), name = "My ${look.name}".take(30), brand = "Mine", order = look.order + 0.01f)
                store.save(copy)
                model.chooseLook(copy.id)
                edit(copy.id)
            },
            reset = {
                store.reset(id)
                if (!store.isBuiltIn(id) && model.lookId.value == id) model.chooseLook("neutral")
            },
            hide = { hide -> model.set(Keys.HIDDEN_LOOKS, (if (hide) settings.hiddenLooks() + id else settings.hiddenLooks() - id).joinToString(",")) },
            start = { model.set(Keys.DEFAULT_LOOK, id) }, favourite = { model.favourite(id, it) },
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
