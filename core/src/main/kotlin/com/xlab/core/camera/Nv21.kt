package com.xlab.core.camera

import java.nio.ByteBuffer

/** Converts Android's three-plane YUV_420_888 layout to NV21 (luma, then V/U pairs). */
fun yuv420ToNv21(
    width: Int,
    height: Int,
    y: ByteBuffer,
    yRowStride: Int,
    u: ByteBuffer,
    v: ByteBuffer,
    uvRowStride: Int,
    uvPixelStride: Int,
): ByteArray {
    val out = ByteArray(width * height * 3 / 2)
    val luma = y.duplicate()
    for (row in 0 until height) {
        luma.position(row * yRowStride)
        luma.get(out, row * width, width)
    }
    var at = width * height
    for (row in 0 until height / 2) {
        for (col in 0 until width / 2) {
            val source = row * uvRowStride + col * uvPixelStride
            out[at++] = v.get(source)
            out[at++] = u.get(source)
        }
    }
    return out
}
