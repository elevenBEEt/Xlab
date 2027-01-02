package com.xlab.camera.camera

import android.annotation.SuppressLint
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.Executor
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine

/** Opens the camera on a thread of its own, and knows which devices Android has not called closed yet. */
class DeviceOpener(private val manager: CameraManager) {
    private val thread = HandlerThread("camera").apply { start() }
    val handler = Handler(thread.looper)
    val executor = Executor { handler.post(it) }

    /** One device, from before it opens until it is closed, with the surface it may draw on. */
    private class Use(val surface: Surface)

    private val uses = MutableStateFlow(emptySet<Use>())

    /** [lost] is called on the camera's thread, for a device that was open and is taken away. */
    @SuppressLint("MissingPermission") // the screen asks for permission before the camera is opened
    suspend fun open(id: String, surface: Surface, lost: (CameraDevice, String) -> Unit): CameraDevice = suspendCancellableCoroutine { c ->
        val use = Use(surface)
        fun end(camera: CameraDevice, message: String) {
            camera.close()
            if (c.isActive) c.resumeWithException(IllegalStateException(message)) else lost(camera, message)
        }
        val callback = object : CameraDevice.StateCallback() {
            // a device nobody waits for any more is closed, also when the waiting ends just now
            override fun onOpened(camera: CameraDevice) = c.resume(camera) { _, unwanted, _ -> unwanted.close() }

            override fun onDisconnected(camera: CameraDevice) = end(camera, "Another app is using the camera")

            override fun onError(camera: CameraDevice, error: Int) = end(camera, "Camera error $error")

            override fun onClosed(camera: CameraDevice) = uses.update { it - use }
        }
        uses.update { it + use }
        try {
            manager.openCamera(id, executor, callback)
        } catch (e: Exception) {
            uses.update { it - use }
            throw e
        }
    }

    /** Waits until no device has [surface] any more. It closes none itself. */
    suspend fun letGoOf(surface: Surface) {
        uses.first { all -> all.none { it.surface === surface } }
    }

    /** Ends the thread once every device is closed: one that closes later could not tell any more. */
    suspend fun end() {
        uses.first { it.isEmpty() }
        thread.quitSafely()
    }
}
