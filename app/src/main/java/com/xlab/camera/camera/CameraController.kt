package com.xlab.camera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Range
import android.util.Size
import android.view.Surface
import com.xlab.camera.Diagnostics
import com.xlab.core.camera.Compared
import com.xlab.core.camera.FAR
import com.xlab.core.camera.FocusWait
import com.xlab.core.camera.compare
import com.xlab.core.camera.mayBeFar
import com.xlab.core.camera.Limits
import com.xlab.core.camera.drainAvailable
import com.xlab.core.camera.keptTimes
import com.xlab.core.camera.Manual
import com.xlab.core.camera.TOO_OLD
import com.xlab.core.camera.brighter
import com.xlab.core.camera.misses
import com.xlab.core.camera.nearnessOf
import com.xlab.core.camera.previewShot
import com.xlab.core.camera.readingBeforeTap
import com.xlab.core.camera.settled
import com.xlab.core.camera.skinOf
import com.xlab.core.camera.wantsFlash as flashWanted
import com.xlab.core.face.Area
import com.xlab.core.night.Shot
import com.xlab.core.raw.Spot
import com.xlab.core.render.viewToSensor
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface CameraState {
    data object Opening : CameraState
    data object Ready : CameraState
    data object Denied : CameraState
    data class Error(val message: String) : CameraState
}

const val CAMERA_ID = "0"
private const val MAX_RAW = 17

/** Past this too few of the sensor's pixels are left for a good photo. */
private const val MOST_ZOOM = 3f

/** An exposure that was locked, with what the phone brightened after the sensor and where the exposure slider stood. */
private class Held(val shot: Shot, val boost: Int?, val stops: Float)

fun CameraCharacteristics.sizes(format: Int): List<Size> {
    val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
    return map.getOutputSizes(format).orEmpty().toList() + map.getHighResolutionOutputSizes(format).orEmpty()
}

/** Largest 4:3 size, or the largest of any shape if the camera has no 4:3 one. */
fun CameraCharacteristics.largest(format: Int): Size = largestOf(sizes(format))

private fun largestOf(all: List<Size>): Size {
    val fourByThree = all.filter { it.width * 3 == it.height * 4 }
    return (fourByThree.ifEmpty { all }).maxBy { it.width.toLong() * it.height }
}

/** An image reader that stays alive until the last of its images has been processed. */
class SharedReader(size: Size, format: Int, private val maxImages: Int) {
    private val reader = ImageReader.newInstance(size.width, size.height, format, maxImages)
    private var held = 0
    private var retired = false
    val surface: Surface = reader.surface

    fun listen(handler: Handler, onImage: (Held) -> Unit) = reader.setOnImageAvailableListener({ drain(onImage) }, handler)

    /** Takes every image the reader already has. One callback can stand for several frames of a burst. */
    fun drain(onImage: (Held) -> Unit) = drainAvailable(::take) { image ->
        try {
            onImage(image)
        } catch (e: Throwable) {
            image.close()
            throw e
        }
    }

    @Synchronized
    private fun take(): Held? {
        if (retired) return null
        val image = runCatching { reader.acquireNextImage() }
            .onFailure { Diagnostics.log("Could not take an image", it) }.getOrNull() ?: return null
        held++
        return Held(image)
    }

    /** How many more images fit before some have to be processed. */
    @Synchronized
    fun free() = maxImages - held

    @Synchronized
    fun retire() {
        retired = true
        if (held == 0) reader.close()
    }

    @Synchronized
    private fun release(image: Image) {
        image.close()
        if (--held == 0 && retired) reader.close()
    }

    inner class Held(val image: Image) : AutoCloseable {
        private var open = true
        val timestamp = image.timestamp

        @Synchronized
        override fun close() {
            if (open) {
                open = false
                release(image)
            }
        }
    }
}

typealias HeldImage = SharedReader.Held

/** The images of one shutter press. Must be closed. */
class Captured(val results: List<TotalCaptureResult>, val yuv: List<HeldImage>, val raw: List<HeldImage>) : AutoCloseable {
    override fun close() = (yuv + raw).forEach { it.close() }
}

/** Waits until every requested frame has arrived or is known to be lost. */
private class Collector(private val shots: Int, private val wantYuv: Boolean, private val wantRaw: Boolean) {
    private val results = mutableListOf<TotalCaptureResult>()
    private val yuv = mutableListOf<HeldImage>()
    private val raw = mutableListOf<HeldImage>()
    private var failed = 0
    private var ended = false
    val done = CompletableDeferred<Unit>()

    @Synchronized fun result(r: TotalCaptureResult) { results += r; check() }
    @Synchronized fun failure() { failed++; check() }
    @Synchronized fun yuv(i: HeldImage) = if (ended) i.close() else { yuv += i; check() }
    @Synchronized fun raw(i: HeldImage) = if (ended) i.close() else { raw += i; check() }

    private fun check() {
        val good = shots - failed
        if (results.size >= good && (!wantYuv || yuv.size >= good) && (!wantRaw || raw.size >= good)) done.complete(Unit)
    }

    /** Pairs images with their metadata and drops anything incomplete. */
    @Synchronized fun finish(): Captured {
        ended = true
        val byTime = results.associateBy { it.get(CaptureResult.SENSOR_TIMESTAMP) }
        val good = keptTimes(byTime.keys, if (wantYuv) yuv.map { it.timestamp } else null, if (wantRaw) raw.map { it.timestamp } else null)
        val (keepYuv, dropYuv) = yuv.partition { it.timestamp in good }
        val (keepRaw, dropRaw) = raw.partition { it.timestamp in good }
        (dropYuv + dropRaw).forEach { it.close() }
        return Captured(good.map { byTime.getValue(it) }, keepYuv.sortedBy { it.timestamp }, keepRaw.sortedBy { it.timestamp })
    }
}

class CameraController(context: Context) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()

    val state = MutableStateFlow<CameraState>(CameraState.Opening)
    val hasRaw = MutableStateFlow(false)
    val characteristics: CameraCharacteristics by lazy { manager.getCameraCharacteristics(CAMERA_ID) }
    val sensorOrientation: Int by lazy { characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90 }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: Surface? = null
    private var yuvReader: SharedReader? = null
    private var rawReader: SharedReader? = null
    private val frames = MutableStateFlow(0L)
    /** Preview frames so far. The testing overlay reads this; nothing else has to. */
    val previewTick: MutableStateFlow<Long> get() = frames

    @Volatile private var collector: Collector? = null

    private var exposureStops = 0f
    private var flash = "off"
    private var calm = false
    private var focusAt: MeteringRectangle? = null
    /** The exposure of the whole picture just before a tap, and when that was. */
    private var before: Held? = null
    private var beforeAt = 0L
    /** A face the camera had missed, and that it focuses on until the photo is taken. */
    @Volatile private var faceAt: MeteringRectangle? = null
    private var leaving: Job? = null
    /** Where the lens is kept until the photo is taken, in diopters, after [lookFar]. */
    @Volatile private var kept: Float? = null
    private var seesFaces = false
    /** Looks for the tapped place, and [roaming] once that has failed: then the camera goes on focusing by itself. */
    private var focusing: Job? = null
    @Volatile private var roaming = false
    private val tap = TapFocus()
    private var zoom = 1f
    private var manual: Manual? = null
    private var held: Held? = null
        set(value) {
            field = value
            isHolding.value = value != null
        }

    /** Whether a lock has really taken hold, which needs a moment. */
    val isHolding = MutableStateFlow(false)
    private var holding: Job? = null

    /** The latest preview metadata, used to meter a manual burst. */
    @Volatile
    var lastResult: TotalCaptureResult? = null
        private set

    /** 1440x1080 is the largest 4:3 preview Android guarantees beside full-size photo and RAW. */
    val previewSize: Size by lazy {
        val all = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            .getOutputSizes(SurfaceTexture::class.java)
        all.filter { it.width * 3 == it.height * 4 && it.width <= 1440 }.maxByOrNull { it.width } ?: all.first()
    }

    /** 1 where the camera cannot zoom, which is so before Android 11. */
    val maxZoom: Float by lazy {
        if (Build.VERSION.SDK_INT < 30) 1f else minOf(MOST_ZOOM, characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f)
    }

    val limits: Limits by lazy {
        val iso = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(100, 3200)
        val time = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(100_000L, 100_000_000L)
        Limits(iso.lower, iso.upper, time.lower, time.upper)
    }

    fun open(surface: Surface) {
        scope.launch {
            lock.withLock {
                closeNow()
                preview = surface
                state.value = CameraState.Opening
                runCatching {
                    withTimeout(8_000) { device = openDevice() }
                    startStreams()
                }.onSuccess {
                    state.value = CameraState.Ready
                }.onFailure { fail("Could not open the camera", it) }
            }
        }
    }

    fun close() {
        // ends a capture that is still waiting, so the camera is free for other apps at once
        collector?.done?.completeExceptionally(IllegalStateException("The camera was closed"))
        scope.launch { lock.withLock { closeNow() } }
    }

    /** Where the person tapped, on the picture as the sensor sees it, while focus and brightness are taken from there. */
    val spot: Spot? get() {
        val array = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        return focusAt?.let { Spot(it.rect.exactCenterX() / array.width(), it.rect.exactCenterY() / array.height()) }
    }

    /** What the camera read before the tap, for the brightness asked for now. */
    val readingBefore: Shot? get() = before?.takeIf { focusAt != null }?.let { it.shot.brighter(exposureStops - it.stops, limits) }

    /** How bright the camera found the place tapped last, and since when that tap is over. Tells whether the camera lets go of it in time. */
    private var tapRead: Shot? = null
    private var tapOver = 0L

    /** For the note of a photo: what the last tap did to the brightness, or null when there was none lately. */
    fun tapFacts(r: CaptureResult): String? {
        val over = focusAt == null
        val ago = (System.nanoTime() - tapOver) / 1_000_000
        if (over && (tapOver == 0L || ago > 20_000)) return null
        val regions = r.get(CaptureResult.CONTROL_AE_REGIONS)?.joinToString { "${it.rect.toShortString()} by ${it.meteringWeight}" }
        fun Shot?.told() = this?.let { "$exposureNs ns ISO $iso" } ?: "unknown"
        return "${if (over) "over for $ago ms, the camera had read ${tapRead.told()} there" else "still on"}, before it ${before?.shot.told()} at ${before?.stops} stops, now ${readingOf(r)?.shot.told()}, the camera measures at ${regions ?: "no place it tells"}"
    }

    fun setExposure(stops: Float) {
        exposureStops = stops
        refresh()
    }

    /** The live picture and Fast photos are zoomed by the camera. Sensor frames always show everything and are cut later. */
    fun setZoom(value: Float) {
        val wanted = if (value <= 1f) 1f else minOf(value, maxZoom)
        if (wanted == zoom) return
        zoom = wanted
        refresh()
    }

    /** What is set by hand, or null in the other modes. */
    fun setManual(value: Manual?) {
        if (value == manual) return
        manual = value
        refresh()
    }

    fun setFlash(mode: String) {
        flash = mode
        refresh()
    }

    /** Lets the camera look for faces, which its chip does beside the live picture. */
    fun setFaces(value: Boolean) {
        if (seesFaces == value) return
        seesFaces = value
        refresh()
    }

    private val faceMode: Int? by lazy {
        val modes = characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
        Diagnostics.log("Ways the camera can look for faces: ${modes?.joinToString()}")
        CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE.takeIf { modes?.contains(it) == true }
    }

    /** Whether this camera can look for faces at all. */
    val knowsFaces: Boolean get() = faceMode != null

    /** The largest face the camera sees in the live picture, each side from 0 to 1. */
    fun liveFace(result: CaptureResult? = lastResult): Area? {
        val array = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        val all = result?.get(CaptureResult.STATISTICS_FACES) ?: return null
        val b = all.maxByOrNull { it.bounds.width() * it.bounds.height() }?.bounds ?: return null
        fun Int.of(whole: Int) = (this / whole.toFloat()).coerceIn(0f, 1f)
        return Area(b.left.of(array.width()), b.top.of(array.height()), b.right.of(array.width()), b.bottom.of(array.height()))
            .takeIf { it.right - it.left > 0.02f && it.bottom - it.top > 0.02f }
    }

    /** Every face the camera sees in the live picture, each side from 0 to 1. Used only by the testing overlay. */
    fun liveFaces(result: CaptureResult? = lastResult): List<Area> {
        val array = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return emptyList()
        val all = result?.get(CaptureResult.STATISTICS_FACES) ?: return emptyList()
        fun Int.of(whole: Int) = (this / whole.toFloat()).coerceIn(0f, 1f)
        return all.mapNotNull { face ->
            val b = face.bounds
            Area(b.left.of(array.width()), b.top.of(array.height()), b.right.of(array.width()), b.bottom.of(array.height()))
                .takeIf { it.right - it.left > 0.02f && it.bottom - it.top > 0.02f }
        }
    }

    /** Fewer preview pictures a second, which spares the camera chip and the graphics. Photos stay as they are. */
    fun setCalm(value: Boolean) {
        if (calm == value) return
        calm = value
        refresh()
    }

    private fun previewRate(all: Array<Range<Int>>): Range<Int>? {
        val slower = if (calm) all.filter { it.upper in 15..24 } else emptyList()
        val rate = slower.maxOfOrNull { it.upper } ?: 30
        return all.filter { it.upper == rate }.minByOrNull { it.lower }
    }

    /** Focuses and meters at a point on the upright picture (0..1), or everywhere for null. With [lock] both then stay as they are. */
    fun focus(point: Pair<Float, Float>?, lock: Boolean = false) {
        holding?.cancel()
        focusing?.cancel()
        // a second tap follows the reading of the first, which is of one place only. After a while nothing is known any more
        val at = System.nanoTime()
        val age = (at - beforeAt) / 1_000_000
        if (focusAt == null) {
            val older = before
            before = readingBeforeTap(lastResult?.let(::readingOf), older, if (tapOver == 0L) null else (at - tapOver) / 1_000_000, age)
            if (older == null || before !== older) beforeAt = at
        } else if (age > TOO_OLD) before = null
        if (point == null && focusAt != null) {
            tapRead = lastResult?.let(::readingOf)?.shot
            tapOver = System.nanoTime()
        }
        val sharpAt = lastResult?.takeIf { focusAt == null }?.get(CaptureResult.LENS_FOCUS_DISTANCE)
        held = null
        roaming = false
        faceAt = null
        kept = null
        tap.tapped(sharpAt)
        val array = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        focusAt = if (point == null || array == null) null else {
            val (sx, sy) = viewToSensor(point.first, point.second, sensorOrientation)
            val side = array.width() / 10
            MeteringRectangle(
                (sx * array.width() - side / 2).toInt().coerceIn(0, array.width() - side),
                (sy * array.height() - side / 2).toInt().coerceIn(0, array.height() - side),
                side, side, MeteringRectangle.METERING_WEIGHT_MAX - 1,
            )
        }
        refresh()
        if (focusAt == null) return trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
        val looking = scope.launch { focusOnSpot(sharpAt) }
        focusing = looking
        if (lock) holding = scope.launch { looking.join(); hold() }
    }

    private fun readingOf(r: CaptureResult): Held? {
        val ns = r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return null
        val iso = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: return null
        return Held(Shot(ns, iso * (r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100), null, exposureStops)
    }

    private fun trigger(kind: Int, done: (Long) -> Unit = {}) {
        val camera = device ?: return
        val current = session ?: return
        runCatching {
            current.capture(previewRequest(camera).apply { set(CaptureRequest.CONTROL_AF_TRIGGER, kind) }.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) = done(result.frameNumber)
            }, handler)
        }.onFailure { Diagnostics.log("Focus failed", it) }
    }

    /** Focuses on the tapped place, once more when the answer is not to be believed, see [focusOnce]. [before] is where the lens stood. */
    private suspend fun focusOnSpot(before: Float?) {
        if (manual?.focus != null) return trigger(CaptureRequest.CONTROL_AF_TRIGGER_START)
        val found = focusOnce(before, { tap.photoWaits }) {
            lockFocus().also { Diagnostics.log("Focus after a tap: ${it ?: "no answer"}, before $before${if (tap.photoWaits) ", a photo waits" else ""}") }
        }
        tap.came(found)
        if (found != Found.NOTHING) return
        // better sharp by itself than locked where it is not
        roaming = true
        trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL)
        refresh()
    }

    /** After a photo, also one that was given up: looks again for the tapped place if the photo cut that off. Or it, and all that follow, would keep a wrong focus. */
    fun photoEnds() {
        tap.photoEnds()
        scope.launch { if (tap.takeUnfinished()) focusing = scope.launch { focusOnSpot(tap.stoodAt) } }
    }

    /** Focuses once and tells where the lens stopped, or null if the camera does not say. */
    private suspend fun lockFocus(): Sharpness? {
        val since = MutableStateFlow(Long.MAX_VALUE)
        val states = linkedSetOf<Int?>()
        trigger(CaptureRequest.CONTROL_AF_TRIGGER_START) { since.value = it }
        // the first pictures after it may still tell of the focus from before
        val r = withTimeoutOrNull(1_500) {
            frames.map { lastResult }.onEach { states += it?.get(CaptureResult.CONTROL_AF_STATE) }.first { r -> r != null && since.value != Long.MAX_VALUE && r.frameNumber > since.value + 2 && r.get(CaptureResult.CONTROL_AF_STATE) in ended }
        }
        if (r == null) Diagnostics.log("The focus gave no answer, states ${states.joinToString()}, the order ${if (since.value == Long.MAX_VALUE) "was never carried out" else "was carried out"}")
        return r?.let { Sharpness(it.get(CaptureResult.CONTROL_AF_STATE) == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED, it.get(CaptureResult.LENS_FOCUS_DISTANCE)) }
    }

    /**
     * The camera sometimes calls it sharp with the lens far from where a face has to be, going by its size. Then it is told to focus
     * on the face, until the photo is taken. Costs time only when that happens. Returns what was done, or null.
     */
    private suspend fun focusOnFace(): String? {
        if (focusAt != null || held != null || manual?.focus != null) return null
        val array = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return null
        if ((characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) == 0) return null
        val r = lastResult ?: return null
        val face = liveFace(r) ?: return null
        val near = nearnessOf(face, zoom)
        val lens = r.get(CaptureResult.LENS_FOCUS_DISTANCE)
        if (!misses(lens, near)) return null
        val skin = skinOf(face)
        faceAt = MeteringRectangle(
            (skin.left * array.width()).toInt(), (skin.top * array.height()).toInt(),
            ((skin.right - skin.left) * array.width()).toInt(), ((skin.bottom - skin.top) * array.height()).toInt(), MeteringRectangle.METERING_WEIGHT_MAX - 1,
        )
        refresh()
        val answer = lockFocus()
        val better = hits(answer, near)
        // a photo that is never taken must not leave the lens where it is
        leaving?.cancel()
        if (better) leaving = scope.launch { delay(8_000); leaveFace() } else {
            leaveFace()
            withTimeoutOrNull(700) { awaitFocus() }
        }
        return "a face at about $near, the lens at $lens, then at ${answer?.distance}${if (better) "" else ", not better"}".also { Diagnostics.log("Focus on a face: $it") }
    }

    /**
     * In the dark the camera sometimes stops close by and calls that sharp, for a place that is far away. Where that may be so, two frames
     * tell, see [compare]: one as it is and one with the lens far away. The lens then stays at the better place until the photo is taken.
     * Costs time only when that happens. A [face] seen while metering counts, as in the dark the camera may lose it for one picture.
     * Returns what was done, or null.
     */
    suspend fun lookFar(light: Double, face: Area?): String? = lock.withLock {
        if (focusAt != null || faceAt != null || held != null || manual?.focus != null || !hasRoomFor(2)) return null
        val r = lastResult ?: return null
        val near = r.get(CaptureResult.LENS_FOCUS_DISTANCE)
        if (near == null || !canMoveLens || !mayBeFar(near, light, face ?: liveFace(r))) return null
        val start = System.nanoTime()
        val shot = listOf(Shot(TEST_NS, limits.maxIso))
        var seen: Compared? = null
        var why = "the time was up"
        try {
            seen = withTimeoutOrNull(2_500) {
                farWhenSharper(near, ::keepLens, { captureRaw(shot, last = false) }) { a, b ->
                    fun Captured.frame() = ImageRaw(checkNotNull(raw.firstOrNull()) { "a frame is missing" }.image)
                    withContext(Dispatchers.Default) { compare(a.frame(), b.frame(), rawMeta(characteristics, a.results.first())) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            why = e.message ?: e.toString()
        } finally {
            if (seen == null) leaveFace()
        }
        if (seen == null) withTimeoutOrNull(700) { awaitFocus() } else {
            // a photo that is never taken must not leave the lens where it is
            leaving?.cancel()
            leaving = scope.launch { delay(8_000); leaveFace() }
        }
        val what = seen?.let { "${if (it.far) "now at $FAR" else "left there"}, $it" } ?: "gave up as $why"
        "the lens at $near, $what, ${(System.nanoTime() - start) / 1_000_000} ms".also { Diagnostics.log("Looked far away: $it") }
    }

    private val canMoveLens: Boolean by lazy {
        characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true &&
            (characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f
    }

    /** Puts the lens at [distance] diopters and waits until it is there and rests. */
    private suspend fun keepLens(distance: Float) {
        // a tap in the meantime has its own focus
        check(focusAt == null) { "something was tapped" }
        kept = distance
        refresh()
        val there = withTimeoutOrNull(700) {
            frames.map { lastResult }.first { r ->
                r?.get(CaptureResult.CONTROL_AF_MODE) == CaptureResult.CONTROL_AF_MODE_OFF && r.get(CaptureResult.LENS_STATE) != CaptureResult.LENS_STATE_MOVING &&
                    r.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { kotlin.math.abs(it - distance) < 0.15f } == true
            }
        }
        checkNotNull(there) { "the lens did not get to $distance" }
    }

    private fun leaveFace() {
        leaving?.cancel()
        leaving = null
        if (faceAt == null && kept == null) return
        faceAt = null
        kept = null
        news.ordered(frames.value)
        trigger(CaptureRequest.CONTROL_AF_TRIGGER_CANCEL, news::carried)
        refresh()
    }

    /** Since [leaveFace]. */
    private val news = FocusNews()

    /** What [focusOnFace] did for the last photo. */
    @Volatile var faceFocus: String? = null
        private set

    private val ended = setOf(CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED, CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)

    /**
     * Waits for focus and brightness to settle, then keeps the exposure as fixed numbers. Android's own lock may still move
     * a little and starts from wherever the last photo left the exposure, so two photos would not be sure to match.
     */
    private suspend fun hold() {
        val seen = watchLight(2_500)
        val r = lastResult ?: return
        val shot = Shot(r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return, r.get(CaptureResult.SENSOR_SENSITIVITY) ?: return)
        held = Held(shot, r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST), exposureStops)
        Diagnostics.log("Locked at ${shot.exposureNs} ns, ISO ${shot.iso}, ${if (seen.settled) "settled" else "not settled"} after ${seen.light.size} pictures, light ${seen.light.firstOrNull()?.toLong()} to ${seen.light.lastOrNull()?.toLong()}")
        refresh()
    }

    private suspend fun watchLight(limitMs: Long) = watchLight(frames.drop(1), limitMs, { reading()?.light }) {
        val sharp = lastResult?.get(CaptureResult.CONTROL_AF_STATE)
        lastResult?.get(CaptureResult.CONTROL_AE_STATE) != CaptureResult.CONTROL_AE_STATE_SEARCHING &&
            sharp != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN && sharp != CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN
    }

    /** What the camera measures once it has calmed down. For tools that start together with the camera, which has seen nothing yet. */
    suspend fun meteredFromStart(): TotalCaptureResult = lock.withLock {
        val seen = watchLight(5_000)
        if (!seen.settled) Diagnostics.log("The brightness did not settle in ${seen.light.size} pictures")
        checkNotNull(lastResult) { "The camera gave no picture" }
    }

    /** One photo with the phone's own processing, plus RAW when asked. */
    suspend fun capturePhoto(withRaw: Boolean, edge: String, noise: String): Captured {
        val asked = System.nanoTime()
        return lock.withLock {
            settleFocus(asked)
            if (flash != "off") meterFlash()
            capture(1, wantYuv = true, wantRaw = withRaw && rawReader != null) { _ ->
                applyControls(this)
                val edges = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
                pick(edges, edge, CaptureRequest.EDGE_MODE_OFF, CaptureRequest.EDGE_MODE_FAST, CaptureRequest.EDGE_MODE_HIGH_QUALITY)
                    ?.let { set(CaptureRequest.EDGE_MODE, it) }
                val noises = characteristics.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
                pick(noises, noise, CaptureRequest.NOISE_REDUCTION_MODE_OFF, CaptureRequest.NOISE_REDUCTION_MODE_FAST, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    ?.let { set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
            }
        }
    }

    fun hasRoomFor(rawFrames: Int) = (rawReader?.free() ?: 0) >= rawFrames

    /** Whether the next normal photo would fire the flash. */
    fun wantsFlash() = flashWanted(flash, lastResult?.get(CaptureResult.CONTROL_AE_STATE) == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED)

    /** What the preview measured, once the focus has settled. */
    suspend fun metered(): TotalCaptureResult {
        val asked = System.nanoTime()
        return lock.withLock {
            settleFocus(asked)
            checkNotNull(lastResult) { "Wait for the picture to settle" }
        }
    }

    /** RAW frames in one go, each with its own exposure. */
    suspend fun captureBurst(shots: List<Shot>): Captured = lock.withLock {
        check(hasRoomFor(shots.size)) { "Still saving earlier photos" }
        captureRaw(shots)
    }

    /** [last] tells that these are the photo itself, after which the lens is free again. */
    private suspend fun captureRaw(shots: List<Shot>, last: Boolean = true): Captured =
        capture(shots.size, wantYuv = false, wantRaw = true, extraMs = shots.sumOf { it.exposureNs } / 500_000, last = last) { i ->
            val (exposureNs, iso) = shots[i]
            applyControls(this, allowFlash = false)
            quickly(characteristics).forEach { (key, mode) -> set(key, mode) }
            // a camera that zooms on the sensor itself would otherwise cut these frames before Xlab does it again
            zoomTo(this, 1f)
            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            set(CaptureRequest.CONTROL_AWB_LOCK, true)
            set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs)
            set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            set(CaptureRequest.SENSOR_FRAME_DURATION, exposureNs)
        }

    /**
     * Reconfigures the camera with the preview plus [outputs], runs [block], then returns to
     * normal. Used by the test tools only.
     */
    suspend fun <T> withOutputs(
        outputs: List<Surface>,
        block: suspend (CameraDevice, CameraCaptureSession) -> T,
    ): T = lock.withLock {
        val camera = checkNotNull(device) { "The camera is not open" }
        try {
            val current = configure(listOf(preview!!) + outputs)
            repeatPreview(camera, current)
            awaitFrames(12)
            block(camera, current)
        } finally {
            if (device != null) runCatching { startStreams() }.onFailure { fail("Preview stopped", it) }
        }
    }

    private suspend fun awaitFrames(count: Int) {
        val target = frames.value + count
        withTimeout(5_000) { frames.first { it >= target } }
    }

    private fun pick(available: IntArray?, wanted: String, off: Int, fast: Int, best: Int): Int? {
        val order = when (wanted) {
            "off" -> listOf(off, fast)
            "fast" -> listOf(fast)
            else -> listOf(best, fast)
        }
        return order.firstOrNull { available?.contains(it) == true }
    }

    private suspend fun capture(
        shots: Int, wantYuv: Boolean, wantRaw: Boolean, extraMs: Long = 0, last: Boolean = true, setup: CaptureRequest.Builder.(shot: Int) -> Unit,
    ): Captured {
        val camera = checkNotNull(device) { "The camera is not open" }
        val current = checkNotNull(session) { "The camera is not ready" }
        check(!wantRaw || rawReader != null) { "RAW is not available" }
        val requests = List(shots) { i ->
            camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                if (wantYuv) addTarget(yuvReader!!.surface)
                if (wantRaw) {
                    addTarget(rawReader!!.surface)
                    set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                }
                setup(i)
            }.build()
        }
        val wait = Collector(shots, wantYuv, wantRaw)
        collector = wait
        firstFrameAt = null
        try {
            current.captureBurst(requests, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(s: CameraCaptureSession, r: CaptureRequest, timestamp: Long, frameNumber: Long) {
                    if (firstFrameAt == null) firstFrameAt = System.nanoTime()
                }
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) = wait.result(result)
                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                    Diagnostics.log("A frame failed (${failure.reason})")
                    wait.failure()
                }
            }, handler)
            // a lost buffer is not always reported, so work with what arrived in time
            withTimeoutOrNull(4_000L + 700L * shots + extraMs) { wait.done.await() } ?: Diagnostics.log("Some frames never arrived")
            // a callback that ran before the collector was set, or that left frames behind, must not keep reader slots
            if (wantYuv) yuvReader?.drain { wait.yuv(it) }
            if (wantRaw) rawReader?.drain { wait.raw(it) }
        } catch (e: Throwable) {
            wait.finish().close()
            throw e
        } finally {
            collector = null
            if (last) {
                leaveFace()
                photoEnds()
            }
        }
        val captured = wait.finish()
        if (captured.results.isEmpty()) {
            captured.close()
            error("The camera did not deliver the photo")
        }
        return captured
    }

    /** How long the last photo waited for the focus, and what ended that. */
    @Volatile var focusWait: FocusWait? = null
        private set

    /** When the camera began with the first frame of the last photo, by [System.nanoTime]. */
    @Volatile var firstFrameAt: Long? = null
        private set

    /** [asked] is when the photo asked for the camera, which may have been busy since. */
    private suspend fun settleFocus(asked: Long) {
        val free = System.nanoTime()
        tap.photoStarts()
        var rested: Long? = null
        val inTime = withTimeoutOrNull(1_500) {
            // right after a tap the lens is still on its way
            focusing?.join()
            rested = System.nanoTime()
            withTimeoutOrNull(700) { awaitFocus() } != null
        } == true
        val done = System.nanoTime()
        val state = lastResult?.get(CaptureResult.CONTROL_AF_STATE)
        faceFocus = focusOnFace()
        fun ms(from: Long, to: Long) = (to - from) / 1_000_000
        focusWait = FocusWait(
            ms(asked, free), ms(free, rested ?: done), ms(rested ?: done, done), if (faceFocus == null) 0 else ms(done, System.nanoTime()),
            if (faceFocus == null) state else lastResult?.get(CaptureResult.CONTROL_AF_STATE), !inTime,
        )
    }

    /** Until the camera no longer looks for the focus. */
    private suspend fun awaitFocus() = frames.first {
        val r = lastResult
        news.isNew(it, r?.frameNumber) && when (r?.get(CaptureResult.CONTROL_AF_STATE)) {
            CaptureResult.CONTROL_AF_STATE_PASSIVE_SCAN, CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN -> false
            else -> true
        }
    }

    /** Lets the camera fire its pre-flash, so the real one is not too bright. */
    private suspend fun meterFlash() {
        val camera = device ?: return
        val current = session ?: return
        current.capture(
            previewRequest(camera).apply {
                set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START)
            }.build(), null, handler,
        )
        withTimeoutOrNull(3_000) {
            awaitFrames(4)
            frames.first {
                val ae = lastResult?.get(CaptureResult.CONTROL_AE_STATE)
                ae != CaptureResult.CONTROL_AE_STATE_PRECAPTURE && ae != CaptureResult.CONTROL_AE_STATE_SEARCHING
            }
        }
    }

    private fun applyControls(b: CaptureRequest.Builder, allowFlash: Boolean = true) {
        val step = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        val range = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
        if (step > 0f) {
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, Math.round(exposureStops / step).coerceIn(range.lower, range.upper))
        }
        b.set(
            CaptureRequest.CONTROL_AE_MODE,
            when (if (allowFlash) flash else "off") {
                "auto" -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
                "on" -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                else -> CaptureRequest.CONTROL_AE_MODE_ON
            },
        )
        // the lens moves against the shake of the hand, which long frames depend on
        if (characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON) == true) {
            b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON)
        }
        if (seesFaces) faceMode?.let { b.set(CaptureRequest.STATISTICS_FACE_DETECT_MODE, it) }
        val point = focusAt
        val onFace = faceAt
        val still = kept
        if (point == null && onFace != null) {
            // only the focus: the camera would take skin for grey
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(onFace))
        } else if (point == null && still != null) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, still)
        } else if (point == null) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        } else {
            b.set(CaptureRequest.CONTROL_AF_MODE, if (roaming) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE else CaptureRequest.CONTROL_AF_MODE_AUTO)
            if ((characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(point))
            if ((characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(point))
        }
        // Said outright, as a camera may keep the place of the last tap when it is told nothing. A weight of 0 means no place in particular
        if (point == null && (characteristics.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) {
            b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(MeteringRectangle(0, 0, 0, 0, MeteringRectangle.METERING_WEIGHT_DONT_CARE)))
        }
        // the slowest allowed rate gives the preview the longest exposures in the dark
        characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.let(::previewRate)
            ?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
        zoomTo(b, zoom)
        val m = manual
        m?.whiteBalance?.let { b.set(CaptureRequest.CONTROL_AWB_MODE, it) }
        m?.focus?.let {
            b.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        val h = held
        when {
            // with only one of them set the camera has to go on metering, to choose the other
            m?.exposureNs != null && m.iso != null -> expose(b, previewShot(Shot(m.exposureNs!!, m.iso!!), limits), null)
            // the flash needs the camera's own exposure
            h != null && flash != "off" && m == null -> b.set(CaptureRequest.CONTROL_AE_LOCK, true)
            h != null -> expose(b, h.shot.brighter(exposureStops - h.stops, limits), h.boost)
        }
    }

    private fun zoomTo(b: CaptureRequest.Builder, value: Float) {
        if (Build.VERSION.SDK_INT >= 30 && maxZoom > 1f) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, value)
    }

    private fun expose(b: CaptureRequest.Builder, shot: Shot, boost: Int?) {
        b.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, shot.exposureNs)
        b.set(CaptureRequest.SENSOR_SENSITIVITY, shot.iso)
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, maxOf(shot.exposureNs, if (calm) 50_000_000L else 33_333_333L))
        if (boost != null && characteristics.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE) != null) {
            b.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, boost)
        }
    }

    /** White balance presets this camera has, as Android's numbers. */
    val whiteBalances: List<Int> by lazy { characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty() }

    /** How near the lens can focus by hand, in diopters, or 0 where it cannot. */
    val nearest: Float by lazy {
        val byHand = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true
        if (byHand) characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f else 0f
    }

    /** Whether the lens reports real distances. */
    val knowsDistance: Boolean by lazy {
        characteristics.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION).let { it != null && it != CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED }
    }

    /** The exposure of the live picture right now. */
    fun reading(): Shot? = lastResult?.let { r -> r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { ns -> r.get(CaptureResult.SENSOR_SENSITIVITY)?.let { Shot(ns, it) } } }

    val isLocked: Boolean get() = held != null

    private fun previewRequest(camera: CameraDevice) =
        camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(preview!!)
            applyControls(this)
        }

    private fun refresh() {
        val camera = device ?: return
        val current = session ?: return
        runCatching { repeatPreview(camera, current) }.onFailure { Diagnostics.log("Could not update the preview", it) }
    }

    /** Keeps photo and RAW outputs ready all the time, so the shutter never waits for a restart. */
    private suspend fun startStreams() {
        val camera = device ?: return
        val c = characteristics
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        if (yuvReader == null) {
            yuvReader = SharedReader(largestOf(map.getOutputSizes(ImageFormat.YUV_420_888).toList()), ImageFormat.YUV_420_888, 5)
                .also { r -> r.listen(handler) { i -> collector?.yuv(i) ?: i.close() } }
        }
        val rawSizes = map.getOutputSizes(ImageFormat.RAW_SENSOR).orEmpty().toList()
        if (rawReader == null && rawSizes.isNotEmpty()) {
            rawReader = SharedReader(largestOf(rawSizes), ImageFormat.RAW_SENSOR, MAX_RAW)
                .also { r -> r.listen(handler) { i -> collector?.raw(i) ?: i.close() } }
        }
        val base = listOf(preview!!, yuvReader!!.surface)
        val withRaw = rawReader?.let { base + it.surface }
        val current = if (withRaw == null) configure(base) else try {
            configure(withRaw)
        } catch (e: IllegalStateException) {
            Diagnostics.log("RAW beside photos was refused, HDR and Night are off", e)
            rawReader?.retire()
            rawReader = null
            configure(base)
        }
        hasRaw.value = rawReader != null
        repeatPreview(camera, current)
    }

    private fun repeatPreview(camera: CameraDevice, current: CameraCaptureSession) {
        current.setRepeatingRequest(
            previewRequest(camera).build(),
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                    lastResult = result
                    frames.value += 1
                }
            },
            handler,
        )
    }

    @SuppressLint("MissingPermission") // the screen asks for permission before calling open()
    private suspend fun openDevice(): CameraDevice = suspendCancellableCoroutine { c ->
        manager.openCamera(
            CAMERA_ID,
            executor,
            object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (c.isActive) c.resume(camera) else camera.close()
                }

                override fun onDisconnected(camera: CameraDevice) = lost(camera, c, "Another app is using the camera")

                override fun onError(camera: CameraDevice, error: Int) = lost(camera, c, "Camera error $error")
            },
        )
    }

    private fun lost(camera: CameraDevice, c: CancellableContinuation<CameraDevice>, message: String) {
        camera.close()
        if (c.isActive) {
            c.resumeWithException(IllegalStateException(message))
        } else {
            collector?.done?.completeExceptionally(IllegalStateException(message))
            scope.launch { if (device === camera) fail(message, null) }
        }
    }

    private suspend fun configure(surfaces: List<Surface>): CameraCaptureSession = withTimeout(6_000) {
        suspendCancellableCoroutine { c ->
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    session = s
                    if (c.isActive) c.resume(s)
                }

                override fun onConfigureFailed(s: CameraCaptureSession) {
                    if (c.isActive) {
                        c.resumeWithException(IllegalStateException("The camera rejected this combination of outputs"))
                    }
                }
            }
            checkNotNull(device) { "The camera was closed" }.createCaptureSession(
                SessionConfiguration(SessionConfiguration.SESSION_REGULAR, surfaces.map { OutputConfiguration(it) }, executor, callback),
            )
        }
    }

    private fun closeNow() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        yuvReader?.retire()
        rawReader?.retire()
        session = null
        device = null
        yuvReader = null
        rawReader = null
        lastResult = null
        focusAt = null
        faceAt = null
        kept = null
        leaving?.cancel()
        before = null
        roaming = false
        tap.tapped(null)
        focusing?.cancel()
        focusing = null
        holding?.cancel()
        held = null
    }

    private fun fail(message: String, error: Throwable?) {
        Diagnostics.log(message, error)
        closeNow()
        state.value = CameraState.Error(error?.message ?: message)
    }

    companion object {
        /** The shutter of the two frames that tell where the lens has to be. */
        private const val TEST_NS = 50_000_000L

        const val RAW = ImageFormat.RAW_SENSOR
    }
}
