package com.xlab.camera.camera

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.savePicture
import com.xlab.core.camera.yuv420ToNv21
import com.xlab.core.save.uprightRotation
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val QUALITY = 97

/** Saves one scene several ways so the results can be compared side by side. */
class StillCapture(private val context: Context, private val camera: CameraController) {

    suspend fun compare(deviceDegrees: Int, progress: (String) -> Unit) {
        val c = camera.characteristics
        val rotation = uprightRotation(c.get(CameraCharacteristics.SENSOR_ORIENTATION)!!, deviceDegrees)
        val stamp = System.currentTimeMillis()

        progress("Hold still: phone JPEG and RAW")
        defaultAndRaw(rotation, stamp)

        progress("Hold still: our processing")
        processed(rotation, stamp)

        val scenes = c.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)
        if (scenes?.contains(CaptureRequest.CONTROL_SCENE_MODE_HDR) == true) {
            progress("Hold still: phone HDR mode")
            sceneHdr(rotation, stamp)
        }
        progress("Saved to Pictures/Xlab")
    }

    private suspend fun defaultAndRaw(rotation: Int, stamp: Long) {
        val c = camera.characteristics
        val jpegSize = c.largest(ImageFormat.JPEG)
        val rawSize = c.largest(ImageFormat.RAW_SENSOR)
        val jpeg = ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, 2)
        val raw = ImageReader.newInstance(rawSize.width, rawSize.height, ImageFormat.RAW_SENSOR, 2)
        try {
            camera.withOutputs(listOf(jpeg.surface, raw.surface)) { device, session ->
                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(jpeg.surface)
                    addTarget(raw.surface)
                    set(CaptureRequest.JPEG_ORIENTATION, rotation)
                    set(CaptureRequest.JPEG_QUALITY, QUALITY.toByte())
                    set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                }.build()
                val jpegImage = jpeg.nextImage()
                val rawImage = raw.nextImage()
                val result = session.captureOne(request)
                jpegImage.await().use { saveJpegImage(it, "${stamp}_a_phone.jpg") }
                rawImage.await().use { image ->
                    withContext(Dispatchers.IO) {
                        DngCreator(c, result).use { dng ->
                            dng.setOrientation(exifOrientation(rotation))
                            context.savePicture("${stamp}_c_raw.dng", "image/x-adobe-dng") { dng.writeImage(it, image) }
                        }
                    }
                }
            }
        } finally {
            jpeg.close()
            raw.close()
        }
    }

    private suspend fun processed(rotation: Int, stamp: Long) {
        val c = camera.characteristics
        val size = c.largest(ImageFormat.YUV_420_888)
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
        val edges = c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        val edgeOff = edges?.contains(CaptureRequest.EDGE_MODE_OFF) == true
        val noise = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
        val noiseHigh = noise?.contains(CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY) == true
        val name = "${stamp}_b_edge-${if (edgeOff) "off" else "fast"}_nr-${if (noiseHigh) "hq" else "fast"}.jpg"
        try {
            camera.withOutputs(listOf(reader.surface)) { device, session ->
                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.EDGE_MODE, if (edgeOff) CaptureRequest.EDGE_MODE_OFF else CaptureRequest.EDGE_MODE_FAST)
                    set(
                        CaptureRequest.NOISE_REDUCTION_MODE,
                        if (noiseHigh) CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                        else CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                    )
                }.build()
                val pending = reader.nextImage()
                session.captureOne(request)
                pending.await().use { saveYuv(it, rotation, name) }
            }
        } finally {
            reader.close()
        }
    }

    private suspend fun sceneHdr(rotation: Int, stamp: Long) {
        val size = camera.characteristics.largest(ImageFormat.JPEG)
        val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2)
        try {
            camera.withOutputs(listOf(reader.surface)) { device, session ->
                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
                    set(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_HDR)
                    set(CaptureRequest.JPEG_ORIENTATION, rotation)
                    set(CaptureRequest.JPEG_QUALITY, QUALITY.toByte())
                }.build()
                val pending = reader.nextImage()
                session.captureOne(request)
                pending.await().use { saveJpegImage(it, "${stamp}_d_phone-hdr.jpg") }
            }
        } finally {
            reader.close()
        }
    }

    /** Waits for the next frame of this reader. Call before starting the capture. */
    private fun ImageReader.nextImage(): CompletableDeferred<Image> {
        val result = CompletableDeferred<Image>()
        setOnImageAvailableListener({ reader -> reader.acquireNextImage()?.let(result::complete) }, camera.handler)
        return result
    }

    private suspend fun CameraCaptureSession.captureOne(request: CaptureRequest): TotalCaptureResult =
        withTimeout(10_000) {
            suspendCancellableCoroutine { c ->
                capture(
                    request,
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                            c.resume(result)
                        }

                        override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                            c.resumeWithException(IllegalStateException("Capture failed (${failure.reason})"))
                        }
                    },
                    camera.handler,
                )
            }
        }

    private suspend fun saveJpegImage(image: Image, name: String) = withContext(Dispatchers.IO) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }
        context.savePicture(name, "image/jpeg") { it.write(bytes) }
        Diagnostics.log("Saved $name ${image.width}x${image.height}")
    }

    private suspend fun saveYuv(image: Image, rotation: Int, name: String) = withContext(Dispatchers.IO) {
        val (y, u, v) = image.planes
        val nv21 = yuv420ToNv21(
            image.width, image.height, y.buffer, y.rowStride, u.buffer, v.buffer, u.rowStride, u.pixelStride,
        )
        val temp = File(context.cacheDir, name)
        try {
            temp.outputStream().use {
                YuvImage(nv21, android.graphics.ImageFormat.NV21, image.width, image.height, null)
                    .compressToJpeg(Rect(0, 0, image.width, image.height), QUALITY, it)
            }
            ExifInterface(temp).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation(rotation).toString())
                saveAttributes()
            }
            context.savePicture(name, "image/jpeg") { out -> temp.inputStream().use { it.copyTo(out) } }
            Diagnostics.log("Saved $name ${image.width}x${image.height}")
        } finally {
            temp.delete()
        }
    }
}

fun exifOrientation(rotation: Int): Int = when (rotation) {
    90 -> ExifInterface.ORIENTATION_ROTATE_90
    180 -> ExifInterface.ORIENTATION_ROTATE_180
    270 -> ExifInterface.ORIENTATION_ROTATE_270
    else -> ExifInterface.ORIENTATION_NORMAL
}
