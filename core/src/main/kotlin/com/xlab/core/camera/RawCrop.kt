package com.xlab.core.camera

import java.nio.ByteBuffer

data class Crop(val x: Int, val y: Int, val width: Int, val height: Int)

/** Centered square-ish crop. The origin is even so the Bayer color order is unchanged. */
fun centerCrop(width: Int, height: Int, size: Int): Crop {
    val w = minOf(size, width)
    val h = minOf(size, height)
    return Crop((width - w) / 2 and 1.inv(), (height - h) / 2 and 1.inv(), w, h)
}

/** The middle of the picture at this [zoom]. Everything is even, so the color order stays and pixels remain in fours. */
fun zoomCrop(width: Int, height: Int, zoom: Float): Crop {
    val z = maxOf(zoom, 1f)
    val w = (width / z).toInt() and 1.inv()
    val h = (height / z).toInt() and 1.inv()
    return Crop((width - w) / 2 and 1.inv(), (height - h) / 2 and 1.inv(), w, h)
}

/** Copies a crop out of a 16-bit RAW plane, dropping row padding. */
fun cropRaw16(plane: ByteBuffer, rowStride: Int, crop: Crop): ByteArray {
    val rowBytes = crop.width * 2
    val out = ByteArray(rowBytes * crop.height)
    val src = plane.duplicate()
    for (row in 0 until crop.height) {
        src.position((crop.y + row) * rowStride + crop.x * 2)
        src.get(out, row * rowBytes, rowBytes)
    }
    return out
}
