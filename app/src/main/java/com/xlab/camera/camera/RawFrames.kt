package com.xlab.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.media.Image
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.CopiedRaw
import com.xlab.core.raw.DirectRaw
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.ShadingMap
import com.xlab.core.raw.copied
import com.xlab.core.raw.noiseFor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads a RAW image where the camera left it, without copying the whole frame. */
class ImageRaw(image: Image) : DirectRaw {
    override val width = image.width
    override val height = image.height
    override val buffer: ByteBuffer = image.planes[0].buffer
    override val stride = image.planes[0].rowStride

    override fun row(y: Int, out: ShortArray, offset: Int) {
        val shorts = buffer.duplicate().order(ByteOrder.nativeOrder()).apply { position(y * stride) }.asShortBuffer()
        shorts.get(out, offset, width)
    }
}

/** Copies the RAW frame and closes the camera image, so the reader can take the next burst. */
fun HeldImage.copiedRaw(): CopiedRaw = try {
    ImageRaw(image).copied()
} finally {
    close()
}

/** YUV planes copied out of camera memory. */
class CopiedYuv(val width: Int, val height: Int, val y: ByteBuffer, val yStride: Int, val u: ByteBuffer, val v: ByteBuffer, val uvStride: Int, val uvStep: Int)

fun HeldImage.copiedYuv(): CopiedYuv = try {
    val planes = image.planes
    CopiedYuv(image.width, image.height, copyPlane(planes[0].buffer), planes[0].rowStride, copyPlane(planes[1].buffer), copyPlane(planes[2].buffer), planes[1].rowStride, planes[1].pixelStride)
} finally {
    close()
}

private fun copyPlane(src: ByteBuffer): ByteBuffer {
    val inBuf = src.duplicate()
    val out = ByteBuffer.allocateDirect(inBuf.capacity()).order(ByteOrder.nativeOrder())
    inBuf.position(0)
    out.put(inBuf)
    out.clear()
    return out
}

fun rawMeta(c: CameraCharacteristics, r: CaptureResult): RawMeta {
    val arrangement = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: 0
    val cfa = checkNotNull(Cfa.entries.getOrNull(arrangement)) { "This sensor's color layout is not supported" }
    val black = r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.copyOf()
        ?: c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p -> FloatArray(4) { p.getOffsetForIndex(it % 2, it / 2).toFloat() } }
        ?: FloatArray(4)
    val white = r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
    val gains = r.get(CaptureResult.COLOR_CORRECTION_GAINS)
    val matrix = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
    val applied = c.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED) == true
    val shading = r.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)?.takeIf { !applied }?.let { m ->
        ShadingMap(m.columnCount, m.rowCount, FloatArray(m.gainFactorCount).also { m.copyGainFactors(it, 0) })
    }
    val iso = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: 400
    val claimed = r.get(CaptureResult.SENSOR_NOISE_PROFILE)?.takeIf { it.isNotEmpty() }
    val noise = noiseFor(iso, claimed?.map { it.first }?.average()?.toFloat() ?: 0f, claimed?.map { it.second }?.average()?.toFloat() ?: 0f)
    return RawMeta(
        cfa = cfa,
        black = black,
        white = white.toFloat(),
        wbGains = gains?.let { floatArrayOf(it.red, it.greenEven, it.greenOdd, it.blue) } ?: floatArrayOf(2f, 1f, 1f, 1.7f),
        colorMatrix = matrix?.let { m -> FloatArray(9) { m.getElement(it % 3, it / 3).toFloat() } }
            ?: floatArrayOf(1.6f, -0.5f, -0.1f, -0.2f, 1.5f, -0.3f, 0f, -0.6f, 1.6f),
        shading = shading,
        noiseS = noise.first,
        noiseO = noise.second,
    )
}
