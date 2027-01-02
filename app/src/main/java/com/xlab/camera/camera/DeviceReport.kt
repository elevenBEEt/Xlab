package com.xlab.camera.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import com.xlab.core.camera.Lens
import kotlin.math.roundToInt

/** Everything the camera tells this app, as text that can be shared. */
fun buildDeviceReport(c: CameraCharacteristics, lenses: List<Lens>): String = buildString {
    fun line(name: String, value: Any?) = appendLine(
        "$name: " + when (value) {
            null -> "not reported"
            is IntArray -> value.joinToString()
            else -> value.toString()
        },
    )

    line("Phone", "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
    for (lens in lenses) line("Camera ${lens.id}", lens.told())
    val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
    for ((name, format) in listOf("JPEG" to ImageFormat.JPEG, "YUV" to ImageFormat.YUV_420_888, "RAW" to ImageFormat.RAW_SENSOR)) {
        line("$name sizes", map?.getOutputSizes(format)?.joinToString { it.toString() })
        line("$name high-resolution sizes", map?.getHighResolutionOutputSizes(format)?.joinToString { it.toString() })
    }
    if (Build.VERSION.SDK_INT >= 31) {
        val max = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
        line("Maximum-resolution RAW", max?.getOutputSizes(ImageFormat.RAW_SENSOR)?.joinToString { it.toString() })
        line("Maximum-resolution JPEG", max?.getOutputSizes(ImageFormat.JPEG)?.joinToString { it.toString() })
    }
    line("Edge modes", c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES))
    line("Noise reduction modes", c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES))
    line("Tonemap modes", c.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES))
    line("Scene modes", c.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES))
    line("Exposure range (ns)", c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE))
    line("ISO range", c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE))
    line("Black level", c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN))
    line("White level", c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL))
    line("Color filter arrangement", c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT))
    line("Lens shading already applied", c.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED))
    line("Pixel array", c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE))
    line("Hardware level", c.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL))
}

private fun Lens.told(): String {
    val what = "${side.name.lowercase()}, ${kind.name.lowercase().replace('_', '-')}"
    val length = mm?.let { "as ${it.roundToInt()} mm on film" } ?: "length not reported"
    val inside = parts.joinToString("") { "; in it ${it.id}: ${it.told()}" }
    return "$what, $length$inside"
}
