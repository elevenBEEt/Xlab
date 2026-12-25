package com.xlab.camera.camera

import android.hardware.camera2.CaptureResult
import com.xlab.camera.Diagnostics
import com.xlab.core.camera.coresIn
import com.xlab.core.raw.RawMeta
import com.xlab.core.settings.Settings
import java.util.Locale

private fun Float.short() = String.format(Locale.US, "%.4g", this)
private fun FloatArray.short() = joinToString(" ") { it.short() }

/** Everything needed to understand a photo later, one fact per line. Holds nothing about the place or the person. */
fun testInfo(version: String, kind: String, look: String, settings: Settings, results: List<CaptureResult>, raw: RawMeta?, extra: Map<String, Any?>): String = buildString {
    fun line(name: String, value: Any?) = append(name).append(": ").append(value ?: "not reported").append('\n')
    line("Xlab", version)
    line("mode", kind)
    line("look", look)
    line("changed settings", settings.changes().ifEmpty { "none" })
    extra.forEach { (name, value) -> line(name, value) }
    val r = results.first()
    line("auto exposure state", r.get(CaptureResult.CONTROL_AE_STATE))
    line("exposure correction", r.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION))
    line("brightness added after the sensor", r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST))
    line("white balance mode and state", "${r.get(CaptureResult.CONTROL_AWB_MODE)} ${r.get(CaptureResult.CONTROL_AWB_STATE)}")
    line("focus state and distance", "${r.get(CaptureResult.CONTROL_AF_STATE)} ${r.get(CaptureResult.LENS_FOCUS_DISTANCE)}")
    line("lens moves against shaking", r.get(CaptureResult.LENS_OPTICAL_STABILIZATION_MODE))
    line("sharpening and noise reduction", "${r.get(CaptureResult.EDGE_MODE)} ${r.get(CaptureResult.NOISE_REDUCTION_MODE)}")
    line("white balance gains", r.get(CaptureResult.COLOR_CORRECTION_GAINS))
    line("color matrix", r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM))
    val start = r.get(CaptureResult.SENSOR_TIMESTAMP)
    results.forEachIndexed { i, f ->
        val after = f.get(CaptureResult.SENSOR_TIMESTAMP)?.let { t -> start?.let { (t - it) / 1_000_000 } }
        line("frame ${i + 1}", "${f.get(CaptureResult.SENSOR_EXPOSURE_TIME)} ns, ISO ${f.get(CaptureResult.SENSOR_SENSITIVITY)}, after $after ms, the phone claims noise ${f.get(CaptureResult.SENSOR_NOISE_PROFILE)?.distinct()?.joinToString { "${it.first} ${it.second}" } ?: "not reported"}")
    }
    line("cores", coresIn())
    if (raw != null) {
        line("sensor", "${raw.cfa} black ${raw.black.short()} white ${raw.white}")
        line("noise used for the darkest frame", "${raw.noiseS} ${raw.noiseO}")
        raw.shading?.let { line("lens map ${it.columns}x${it.rows}", it.gains.short()) } ?: line("lens map", null)
    }
    // includes how long the shots before this one took, and any errors
    append("recent log:\n").append(Diagnostics.read().takeLast(3000))
}
