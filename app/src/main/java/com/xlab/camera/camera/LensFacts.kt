package com.xlab.camera.camera

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Build
import android.util.Range
import android.util.Size
import com.xlab.camera.Diagnostics
import com.xlab.core.camera.Limits
import com.xlab.core.camera.Side
import com.xlab.core.render.viewToSensor
import com.xlab.core.save.uprightRotation

/** Past this too few of the sensor's pixels are left for a good photo. */
private const val MOST_ZOOM = 3f

/** 1440x1080 is the largest 4:3 preview Android guarantees beside full-size photo and RAW. */
private const val PREVIEW_WIDTH = 1440

private const val USUAL_ORIENTATION = 90

private val Size.isFourByThree get() = width * 3 == height * 4

fun CameraCharacteristics.sizes(format: Int): List<Size> {
    val map = get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return emptyList()
    return map.getOutputSizes(format).orEmpty().toList() + map.getHighResolutionOutputSizes(format).orEmpty()
}

/** Largest 4:3 size, or the largest of any shape if the camera has no 4:3 one. */
fun CameraCharacteristics.largest(format: Int): Size = checkNotNull(largestOf(sizes(format))) { "The camera gives no such pictures" }

/** Null where there is none. */
private fun largestOf(all: List<Size>): Size? {
    val fourByThree = all.filter { it.isFourByThree }
    return (fourByThree.ifEmpty { all }).maxByOrNull { it.width.toLong() * it.height }
}

/** What one camera can do. A photo keeps the one it was taken with, as another may be chosen before it is developed. */
class LensFacts(val id: String, val characteristics: CameraCharacteristics) {
    val side: Side = when (characteristics.get(CameraCharacteristics.LENS_FACING)) {
        CameraCharacteristics.LENS_FACING_BACK -> Side.BACK
        CameraCharacteristics.LENS_FACING_FRONT -> Side.FRONT
        else -> Side.EXTERNAL
    }

    val sensorOrientation: Int = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: USUAL_ORIENTATION

    private val map: StreamConfigurationMap by lazy {
        checkNotNull(characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)) { "The camera lists no sizes" }
    }

    val previewSize: Size by lazy {
        val all = map.getOutputSizes(SurfaceTexture::class.java).orEmpty()
        all.filter { it.isFourByThree && it.width <= PREVIEW_WIDTH }.maxByOrNull { it.width }
            ?: checkNotNull(all.firstOrNull()) { "The camera has no live picture" }
    }

    /** The size of a whole photo in [format] at the camera's full speed, or null where it has none. */
    fun photoSize(format: Int): Size? = largestOf(map.getOutputSizes(format).orEmpty().toList())

    /** 1 where the camera cannot zoom, which is so before Android 11. */
    val maxZoom: Float by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) 1f
        else minOf(MOST_ZOOM, characteristics.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f)
    }

    val limits: Limits by lazy {
        val iso = characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: USUAL_ISO
        val time = characteristics.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: USUAL_TIME
        Limits(iso.lower, iso.upper, time.lower, time.upper)
    }

    val faceMode: Int? by lazy {
        val modes = characteristics.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_FACE_DETECT_MODES)
        Diagnostics.log("Ways the camera can look for faces: ${modes?.joinToString()}")
        CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE.takeIf { modes?.contains(it) == true }
    }

    /** White balance presets this camera has, as Android's numbers. */
    val whiteBalances: List<Int> by lazy { characteristics.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toList().orEmpty() }

    /** How near the lens can focus by hand, in diopters, or 0 where it cannot. */
    val nearest: Float by lazy {
        val modes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val byHand = modes?.contains(CaptureRequest.CONTROL_AF_MODE_OFF) == true
        if (byHand) characteristics.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f else 0f
    }

    /** Whether the lens reports real distances. */
    val knowsDistance: Boolean by lazy {
        val told = characteristics.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)
        told != null && told != CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED
    }

    /** Clockwise degrees a photo must be turned to stand upright. */
    fun uprightRotation(deviceDegrees: Int) = uprightRotation(sensorOrientation, deviceDegrees, side == Side.FRONT)

    /** A place on the live picture as the sensor sees it, both from 0 to 1. Android shows a front camera as a mirror does. */
    fun onSensor(x: Float, y: Float) = viewToSensor(if (side == Side.FRONT) 1f - x else x, y, sensorOrientation)

    private companion object {
        val USUAL_ISO = Range(100, 3200)
        val USUAL_TIME = Range(100_000L, 100_000_000L)
    }
}
