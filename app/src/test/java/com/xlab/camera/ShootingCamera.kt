package com.xlab.camera

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.os.Handler
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowCameraCaptureSessionImpl
import org.robolectric.shadows.ShadowCameraDeviceImpl
import org.robolectric.shadows.ShadowImageReader
import org.robolectric.shadows.ShadowTotalCaptureResult
import org.robolectric.shadow.api.Shadow

/** Answers as a camera does: one result for the live picture, and for every photo a result and a grey image for each reader. */
@Implements(className = "android.hardware.camera2.impl.CameraCaptureSessionImpl")
class ShootingSession : ShadowCameraCaptureSessionImpl() {
    @RealObject private lateinit var session: CameraCaptureSession

    /** An image tells its number in its reader as its time. */
    private val taken = AtomicLong()

    private fun told(time: Long): TotalCaptureResult = ShadowTotalCaptureResult.newTotalCaptureResult().also {
        shadowOf(it).set(CaptureResult.SENSOR_TIMESTAMP, time)
        shadowOf(it).set(CaptureResult.LENS_FOCUS_DISTANCE, 5f)
        shadowOf(it).set(CaptureResult.SENSOR_EXPOSURE_TIME, 30_000_000L)
        shadowOf(it).set(CaptureResult.SENSOR_SENSITIVITY, 800)
    }

    @Implementation
    override fun setRepeatingRequest(request: CaptureRequest, callback: CameraCaptureSession.CaptureCallback?, handler: Handler?): Int {
        handler?.post { callback?.onCaptureCompleted(session, request, told(0)) }
        return 1
    }

    @Implementation
    @Suppress("UNCHECKED_CAST")
    fun captureBurst(requests: List<CaptureRequest>, callback: CameraCaptureSession.CaptureCallback, handler: Handler): Int {
        bursts += requests.size
        for (request in requests) {
            val targets = CaptureRequest::class.java.getMethod("getTargets").invoke(request) as Collection<Surface>
            for (surface in targets) surface.unlockCanvasAndPost(surface.lockCanvas(null))
            val result = told(taken.incrementAndGet())
            handler.post { callback.onCaptureCompleted(session, request, result) }
        }
        return 1
    }

    companion object {
        /** How many frames each photo asked for. */
        val bursts = ArrayList<Int>()

        fun forget() = bursts.clear()
    }
}

/** A camera that turns down what it is asked for until [refusals] is empty. Null means that it says no by its callback. */
@Implements(className = "android.hardware.camera2.impl.CameraDeviceImpl")
class PickyCamera : ShadowCameraDeviceImpl() {
    @Implementation
    override fun createCaptureSession(config: SessionConfiguration) {
        outputs += config.outputConfigurations.size
        if (refusals.isEmpty()) return super.createCaptureSession(config)
        refusals.removeFirst()?.let { throw it }
        val none = Shadow.newInstanceOf("android.hardware.camera2.impl.CameraCaptureSessionImpl") as CameraCaptureSession
        config.executor.execute { config.stateCallback.onConfigureFailed(none) }
    }

    companion object {
        val refusals = ArrayDeque<Exception?>()

        /** How many outputs were asked for each time, the live picture with them. */
        val outputs = ArrayList<Int>()

        fun forget() {
            refusals.clear()
            outputs.clear()
        }
    }
}

/** Gives the images of a reader something to read. */
@Implements(className = "android.media.ImageReader\$SurfaceImage")
class GreyImage : ShadowImageReader.ShadowSurfaceImage() {
    @RealObject private lateinit var image: Image

    private fun plane(rowStride: Int, rows: Int): Image.Plane {
        val type = Class.forName("android.media.ImageReader\$SurfaceImage\$SurfacePlane")
        val grey = ByteBuffer.allocateDirect(rowStride * rows)
        while (grey.hasRemaining()) grey.put(100)
        grey.clear()
        return type.declaredConstructors.first { it.parameterCount == 4 }.apply { isAccessible = true }
            .newInstance(image, rowStride, 1, grey) as Image.Plane
    }

    @Implementation
    fun getPlanes(): Array<Image.Plane> {
        val (wide, high) = image.width to image.height
        if (image.format == android.graphics.ImageFormat.JPEG) return arrayOf(plane(wide, 1))
        if (image.format == android.graphics.ImageFormat.RAW_SENSOR) return arrayOf(plane(wide * 2, high))
        return arrayOf(plane(wide, high), plane(wide / 2, high / 2), plane(wide / 2, high / 2))
    }
}
