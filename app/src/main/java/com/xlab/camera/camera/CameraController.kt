package com.xlab.camera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import com.xlab.camera.Diagnostics
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

sealed interface CameraState {
    data object Opening : CameraState
    data object Ready : CameraState
    data object Denied : CameraState
    data class Error(val message: String) : CameraState
}

const val CAMERA_ID = "0"

fun CameraCharacteristics.sizes(format: Int): List<Size> {
    val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
    return map.getOutputSizes(format).orEmpty().toList() + map.getHighResolutionOutputSizes(format).orEmpty()
}

/** Largest 4:3 size, or the largest of any shape if the camera has no 4:3 one. */
fun CameraCharacteristics.largest(format: Int): Size {
    val all = sizes(format)
    val fourByThree = all.filter { it.width * 3 == it.height * 4 }
    return (fourByThree.ifEmpty { all }).maxBy { it.width.toLong() * it.height }
}

class CameraController(context: Context) {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("camera").apply { start() }
    val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lock = Mutex()

    val state = MutableStateFlow<CameraState>(CameraState.Opening)
    val characteristics: CameraCharacteristics by lazy { manager.getCameraCharacteristics(CAMERA_ID) }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var preview: Surface? = null
    private val frames = MutableStateFlow(0L)

    /** The latest preview metadata, used to meter a manual burst. */
    @Volatile
    var lastResult: TotalCaptureResult? = null
        private set

    val previewSize: Size by lazy {
        val all = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
            .getOutputSizes(SurfaceTexture::class.java)
        all.filter { it.width * 3 == it.height * 4 && it.width <= 1920 }
            .maxByOrNull { it.width } ?: all.first()
    }

    fun open(surface: Surface) {
        scope.launch {
            lock.withLock {
                closeNow()
                preview = surface
                state.value = CameraState.Opening
                runCatching {
                    withTimeout(8_000) {
                        device = openDevice()
                        startPreview()
                    }
                }.onSuccess {
                    state.value = CameraState.Ready
                }.onFailure { fail("Could not open the camera", it) }
            }
        }
    }

    fun close() {
        scope.launch { lock.withLock { closeNow() } }
    }

    /**
     * Reconfigures the camera with the preview plus [outputs], runs [block], then returns to
     * preview only.
     */
    suspend fun <T> withOutputs(
        outputs: List<Surface>,
        block: suspend (CameraDevice, CameraCaptureSession) -> T,
    ): T = lock.withLock {
        val camera = checkNotNull(device) { "Camera is not open" }
        try {
            val current = configure(listOf(preview!!) + outputs)
            repeatPreview(camera, current)
            awaitFrames(12)
            block(camera, current)
        } finally {
            if (device != null) {
                runCatching { startPreview() }.onFailure { fail("Preview stopped", it) }
            }
        }
    }

    suspend fun awaitFrames(count: Int) {
        val target = frames.value + count
        withTimeout(5_000) { frames.first { it >= target } }
    }

    private suspend fun startPreview() {
        val camera = device ?: return
        repeatPreview(camera, configure(listOf(preview!!)))
    }

    private fun repeatPreview(camera: CameraDevice, current: CameraCaptureSession) {
        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(preview!!)
            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }
        current.setRepeatingRequest(
            request.build(),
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
            scope.launch {
                if (device === camera) {
                    device = null
                    session = null
                    fail(message, null)
                }
            }
        }
    }

    private suspend fun configure(surfaces: List<Surface>): CameraCaptureSession =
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
            device!!.createCaptureSession(
                SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    surfaces.map { OutputConfiguration(it) },
                    executor,
                    callback,
                ),
            )
        }

    private fun closeNow() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        session = null
        device = null
        lastResult = null
    }

    private fun fail(message: String, error: Throwable?) {
        Diagnostics.log(message, error)
        closeNow()
        state.value = CameraState.Error(error?.message ?: message)
    }

    companion object {
        const val RAW = ImageFormat.RAW_SENSOR
    }
}
