package com.xlab.camera.camera

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Size
import java.util.Locale

/**
 * Settings that keep the camera chip from polishing a picture nobody uses while it takes sensor frames. A photo asks for
 * the best polish by itself, which may slow the camera down; the fast one may not. It is never switched off, because off
 * may also change the sensor frames.
 */
fun quickly(c: CameraCharacteristics): Map<CaptureRequest.Key<Int>, Int> = buildMap {
    fun ask(key: CaptureRequest.Key<Int>, mode: Int, offered: CameraCharacteristics.Key<IntArray>) {
        if (c.get(offered)?.contains(mode) == true) put(key, mode)
    }
    ask(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
    ask(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
    ask(CaptureRequest.TONEMAP_MODE, CaptureRequest.TONEMAP_MODE_FAST, CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
    ask(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST, CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES)
}

/** How fast this camera says it can deliver sensor frames of that size. */
fun rawPace(c: CameraCharacteristics, size: Size): String {
    val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return "not reported"
    fun ms(ns: Long) = "%.1f ms".format(Locale.ROOT, ns / 1e6)
    return runCatching { "one every ${ms(map.getOutputMinFrameDuration(ImageFormat.RAW_SENSOR, size))}, stall ${ms(map.getOutputStallDuration(ImageFormat.RAW_SENSOR, size))}" }.getOrDefault("not reported")
}
