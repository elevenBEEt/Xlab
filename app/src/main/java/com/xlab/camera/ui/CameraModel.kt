package com.xlab.camera.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaActionSound
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.camera.SavedPhoto
import com.xlab.camera.camera.BurstCapture
import com.xlab.camera.camera.CameraController
import com.xlab.camera.camera.CameraState
import com.xlab.camera.camera.PatternTool
import com.xlab.camera.camera.Recipe
import com.xlab.camera.camera.Shooter
import com.xlab.camera.camera.StillCapture
import com.xlab.camera.render.LookPreview
import com.xlab.camera.save.photos
import com.xlab.camera.save.thumbnailOf
import com.xlab.core.camera.Aim
import com.xlab.core.camera.AimEvent
import com.xlab.core.camera.Heat
import com.xlab.core.camera.heatReport
import com.xlab.core.camera.heatTest
import com.xlab.core.camera.Manual
import com.xlab.core.camera.after
import com.xlab.core.look.Correction
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A look together with the table made from it. */
data class Baked(val look: Look, val lut: CubeLut)

fun Settings.correction() = Correction(
    number(Keys.TUNE_RED), number(Keys.TUNE_GREEN), number(Keys.TUNE_BLUE), number(Keys.TUNE_BRIGHTNESS), number(Keys.TUNE_SATURATION),
)

/** The picture that shows what each look does. It is always the same one, so looks are easy to compare. */
fun Context.samplePicture(): Bitmap = assets.open("sample.jpg").use { checkNotNull(BitmapFactory.decodeStream(it)) }

class CameraModel(application: Application) : AndroidViewModel(application) {
    val app = application as App
    val camera = CameraController(app)
    private val shooter = Shooter(app, camera)
    val testingShot get() = shooter.testingShot

    /** Lets the shooter look at the live picture while there is one. */
    fun peekAt(preview: LookPreview) {
        shooter.peek = preview::small
    }

    /** A new view may be there before the old one is gone. */
    fun stopPeekingAt(preview: LookPreview) {
        if (shooter.peek == preview::small) shooter.peek = null
    }
    private val stills = StillCapture(app, camera)
    private val bursts = BurstCapture(app, camera)
    private val patterns = PatternTool(app, camera)
    private val sound = MediaActionSound().apply { Cue.entries.forEach { load(it.sound) } }

    val settings = app.settings.settings
    val looks = app.looks.looks

    private val start = settings.value
    val lookId = MutableStateFlow(start.text(if (start.on(Keys.REMEMBER_LOOK)) Keys.LAST_LOOK else Keys.DEFAULT_LOOK))
    val mode = MutableStateFlow(remembered(Keys.MODE, "photo"))
    val flash = MutableStateFlow(remembered(Keys.FLASH, "off"))
    val timer = MutableStateFlow(remembered(Keys.TIMER, "0"))
    val exposure = MutableStateFlow(0f)
    val zoom = MutableStateFlow(1f)
    val manual = MutableStateFlow(Manual())

    /** Where the person tapped or held. */
    val aim = MutableStateFlow<Aim?>(null)
    private var aiming: Job? = null
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val countdown = MutableStateFlow(0)
    private var waiting: Job? = null

    /** The heat the owner was already warned about. */
    val warned = MutableStateFlow(Heat.FINE)

    /** The current look, ready for preview and photo. */
    val baked = combine(looks, lookId, settings) { all, id, s -> (all.find { it.id == id } ?: all.first()) to s.correction() }
        .distinctUntilChanged()
        .conflate()
        .map { (look, correction) -> Baked(look, bakeLook(look, correction, app.looks.table(look))) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The sample picture in every look. Each is made once, and again only when that look or the color tuning changes. */
    val samples = combine(looks, settings) { all, s -> all to s.correction() }
        .distinctUntilChanged()
        .conflate()
        .map { (all, correction) ->
            val picture = samplePicture
            all.associate { look ->
                val made = lookPreviewKey(look) to correction
                val small = finished[look.id]?.takeIf { it.first == made }?.second
                    ?: lookSample(picture, bakeLook(look, correction, app.looks.table(look), 17), look).also { finished[look.id] = made to it }
                look.id to small
            }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Lazily, emptyMap())

    private val samplePicture by lazy { smallThumbnail(app.samplePicture()) }
    private val finished = HashMap<String, Pair<Any, Bitmap>>()

    init {
        camera.setFlash(flash.value)
        showLatest()
        // a pinch delivers more values than the camera can follow
        viewModelScope.launch { zoom.collect { camera.setZoom(it); delay(40) } }
        viewModelScope.launch { combine(mode, manual) { mode, m -> m.takeIf { mode == "manual" } }.collect { camera.setManual(it); delay(40) } }
    }

    fun setZoom(value: Float) {
        // going back must also work when the camera cannot be asked
        zoom.value = if (value <= 1f) 1f else minOf(value, camera.maxZoom)
    }

    fun aim(event: AimEvent) {
        val next = aim.value.after(event)
        if (next == aim.value && event == AimEvent.Timeout) return
        aim.value = next
        aiming?.cancel()
        // the camera forgets everything by itself when it is closed
        if (event != AimEvent.Leave) camera.focus(next?.let { it.x to it.y }, lock = next?.locked == true)
        if (next != null && !next.locked) aiming = viewModelScope.launch {
            delay(5_000)
            // the lens would start to move right before the frames, or during them
            busy.first { !it }
            aim(AimEvent.Timeout)
        }
    }

    /** Puts the newest photo on the photos button. */
    fun showLatest() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.photos().firstOrNull()?.let { p -> app.thumbnailOf(p.uri)?.let { SavedPhoto(p.uri, it) } } }
                .onSuccess { app.lastPhoto.value = it }.onFailure { Diagnostics.log("Could not look up photos", it) }
        }
    }

    private fun remembered(key: String, otherwise: String) = if (start.on(Keys.REMEMBER_MODE)) start.text(key) else otherwise

    fun set(key: String, value: String) = app.settings.set(key, value)

    fun favourite(id: String, on: Boolean) = app.settings.replace(settings.value.withFavourite(id, on))

    fun chooseLook(id: String) {
        lookId.value = id
        set(Keys.LAST_LOOK, id)
    }

    fun chooseMode(value: String) {
        if (value != mode.value && aim.value != null) aim(AimEvent.ModeChange)
        mode.value = value
        set(Keys.MODE, value)
    }

    fun nextFlash() {
        flash.value = next(Keys.FLASH, flash.value)
        camera.setFlash(flash.value)
    }

    fun nextTimer() {
        timer.value = next(Keys.TIMER, timer.value)
    }

    fun nextAspect() {
        next(Keys.ASPECT, settings.value.text(Keys.ASPECT))
    }

    private fun next(key: String, now: String): String {
        val options = optionsOf(key).map { it.first }
        return options[(options.indexOf(now) + 1) % options.size].also { set(key, it) }
    }

    fun setExposure(stops: Float) {
        exposure.value = stops.coerceIn(-2f, 2f)
        camera.setExposure(exposure.value)
    }

    /** [feel] is told what to vibrate for. */
    fun shutter(degrees: () -> Int, feel: (Cue) -> Unit) {
        if (countdown.value > 0) {
            waiting?.cancel()
            countdown.value = 0
            return
        }
        if (busy.value) return
        fun cue(it: Cue) {
            if (settings.value.on(Keys.SOUND)) sound.play(it.sound)
            feel(it)
        }
        waiting = viewModelScope.launch {
            for (left in timer.value.toInt() downTo 1) {
                countdown.value = left
                cue(Cue.COUNT)
                delay(1_000)
            }
            countdown.value = 0
            val b = baked.value ?: return@launch
            val recipe = Recipe(b.look, b.lut, settings.value, degrees(), zoom.value, manual.value)
            val kind = mode.value
            run(when (kind) { "hdr" -> "The HDR photo"; "night" -> "The night photo"; "manual" -> "The manual photo"; else -> "The photo" }) {
                try {
                    signalled(::cue) {
                        when (kind) {
                            "hdr" -> shooter.hdr(recipe)
                            "night" -> shooter.night(recipe)
                            "manual" -> shooter.manual(recipe)
                            else -> shooter.photo(recipe)
                        }
                    }
                } finally {
                    camera.photoEnds()
                }
            }
        }
    }

    /** Runs a tool as soon as the camera is showing, or says so after ten seconds without it. */
    fun whenReady(tool: () -> Unit) {
        viewModelScope.launch {
            camera.state.value = CameraState.Opening
            when (withTimeoutOrNull(10_000) { camera.state.first { it != CameraState.Opening } }) {
                CameraState.Ready -> tool()
                null -> message.value = "The camera did not start. Try again."
                else -> Unit // the screen already says what is wrong
            }
        }
    }

    fun compare(degrees: Int) = run("Compare") { stills.compare(degrees) { message.value = it } }
    fun recordBurst(degrees: Int) = run("The burst") { bursts.record(degrees) { message.value = it } }

    fun measureSensor() = run("Measuring") { patterns.measure { message.value = it } }

    /** Works on made-up photos one after another and writes to the log how long each took and how warm the phone was. */
    fun heatTest() = run("The heat test") {
        val rounds = withContext(Dispatchers.Default) {
            heatTest(HEAT_ROUNDS, { app.phone.read().facts }, { message.value = "Heat test: photo ${it.round} of $HEAT_ROUNDS took ${it.totalMs} ms" })
        }
        val report = heatReport(rounds)
        Diagnostics.log(report)
        message.value = report.lineSequence().first() + " The log has every photo."
    }

    private fun run(name: String, block: suspend () -> Unit) {
        busy.value = true
        message.value = null
        app.saveError.value = null
        viewModelScope.launch {
            try {
                block()
            } catch (e: TimeoutCancellationException) {
                Diagnostics.log("$name timed out", e)
                message.value = "$name failed because the camera did not answer"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diagnostics.log("$name failed", e)
                message.value = "$name failed: ${e.message}"
            } finally {
                busy.value = false
            }
        }
    }

    override fun onCleared() {
        camera.close()
        sound.release()
    }
}

/** Enough photos in a row for a phone to warm up and start holding back, a few minutes of work. */
private const val HEAT_ROUNDS = 30
