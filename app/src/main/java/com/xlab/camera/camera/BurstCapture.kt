package com.xlab.camera.camera

import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.saveDownload
import com.xlab.core.camera.centerCrop
import com.xlab.core.camera.cropRaw16
import com.xlab.core.camera.propertiesText
import com.xlab.core.night.planBurst
import com.xlab.core.save.uprightRotation
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

private const val CROP = 1536

/** Records a RAW burst with its metadata, used to develop and test the merge off the phone. */
class BurstCapture(private val context: Context, private val camera: CameraController) {

    suspend fun record(deviceDegrees: Int, progress: (String) -> Unit) {
        val c = camera.characteristics
        val metered = checkNotNull(camera.lastResult) { "Wait for the preview to settle" }
        val meteredExposure = checkNotNull(metered.get(CaptureResult.SENSOR_EXPOSURE_TIME)) { "No exposure reading" }
        // RAW does not receive the digital boost the preview used, so fold it into the ISO
        val boost = metered.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
        val meteredIso = checkNotNull(metered.get(CaptureResult.SENSOR_SENSITIVITY)) { "No ISO reading" } * boost / 100
        val isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)!!
        val plan = planBurst(meteredExposure, meteredIso, isoRange.lower, isoRange.upper)
        Diagnostics.log("Burst $plan from ${meteredExposure}ns ISO $meteredIso")

        val size = c.largest(CameraController.RAW)
        val crop = centerCrop(size.width, size.height, CROP)
        val reader = ImageReader.newInstance(size.width, size.height, CameraController.RAW, 6)
        val pixels = ConcurrentHashMap<Long, ByteArray>()
        val results = ConcurrentHashMap<Long, TotalCaptureResult>()
        val done = CompletableDeferred<Unit>()
        fun check() {
            if (pixels.size == plan.frames && results.size == plan.frames) done.complete(Unit)
        }
        reader.setOnImageAvailableListener({ source ->
            source.acquireNextImage()?.use { image ->
                val plane = image.planes[0]
                pixels[image.timestamp] = cropRaw16(plane.buffer, plane.rowStride, crop)
                check()
            }
        }, camera.handler)

        try {
            progress("Hold still: ${plan.frames} frames")
            camera.withOutputs(listOf(reader.surface)) { device, session ->
                val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                    set(CaptureRequest.CONTROL_AWB_LOCK, true)
                    set(CaptureRequest.SENSOR_EXPOSURE_TIME, plan.exposureNs)
                    set(CaptureRequest.SENSOR_SENSITIVITY, plan.iso)
                    set(CaptureRequest.SENSOR_FRAME_DURATION, plan.exposureNs)
                    set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                }.build()
                session.captureBurst(
                    List(plan.frames) { request },
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: TotalCaptureResult) {
                            results[result.get(CaptureResult.SENSOR_TIMESTAMP)!!] = result
                            check()
                        }

                        override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                            done.completeExceptionally(IllegalStateException("A burst frame failed (${failure.reason})"))
                        }
                    },
                    camera.handler,
                )
                withTimeout(20_000) { done.await() }
            }
        } finally {
            reader.close()
        }

        progress("Writing the burst")
        val stamps = results.keys.sorted()
        val first = results.getValue(stamps.first())
        val rotation = uprightRotation(c.get(CameraCharacteristics.SENSOR_ORIENTATION)!!, deviceDegrees)
        val gains = first.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val transform = first.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        val shading = first.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
        val black = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val entries = mutableListOf<Pair<String, Any?>>(
            "frames" to plan.frames,
            "sensorWidth" to size.width,
            "sensorHeight" to size.height,
            "cropX" to crop.x,
            "cropY" to crop.y,
            "cropWidth" to crop.width,
            "cropHeight" to crop.height,
            "rotation" to rotation,
            "cfa" to c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT),
            "whiteLevel" to (first.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
                ?: c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)),
            "blackLevel" to black?.let { p -> IntArray(4) { p.getOffsetForIndex(it % 2, it / 2) } },
            "dynamicBlackLevel" to first.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL),
            "wbGains" to gains?.let { floatArrayOf(it.red, it.greenEven, it.greenOdd, it.blue) },
            "colorMatrix" to transform?.let { m -> FloatArray(9) { m.getElement(it % 3, it / 3).toFloat() } },
            "noiseProfile" to first.get(CaptureResult.SENSOR_NOISE_PROFILE)
                ?.flatMap { listOf(it.first, it.second) }?.joinToString(","),
            "shadingColumns" to shading?.columnCount,
            "shadingRows" to shading?.rowCount,
            "shadingMap" to shading?.let { m -> FloatArray(m.gainFactorCount).also { m.copyGainFactors(it, 0) } },
            "lensShadingApplied" to c.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED),
            "meteredExposureNs" to meteredExposure,
            "meteredIso" to meteredIso,
        )
        stamps.forEachIndexed { i, stamp ->
            val r = results.getValue(stamp)
            entries += "frame$i.exposureNs" to r.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            entries += "frame$i.iso" to r.get(CaptureResult.SENSOR_SENSITIVITY)
            entries += "frame$i.timestamp" to stamp
        }

        withContext(Dispatchers.IO) {
            context.saveDownload("burst_${System.currentTimeMillis()}.zip", "application/zip") { out ->
                ZipOutputStream(out).use { zip ->
                    zip.putNextEntry(ZipEntry("meta.properties"))
                    zip.write(propertiesText(entries).toByteArray())
                    stamps.forEachIndexed { i, stamp ->
                        zip.putNextEntry(ZipEntry("frame_%02d.raw".format(i)))
                        zip.write(pixels.getValue(stamp))
                    }
                }
            }
        }
        progress("Burst saved to Download/Xlab")
    }
}
