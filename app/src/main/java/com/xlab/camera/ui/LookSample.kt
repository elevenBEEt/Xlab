package com.xlab.camera.ui

import android.graphics.Bitmap
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Worked
import com.xlab.core.edit.vignetted
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.render.Frame
import com.xlab.core.render.GRAIN
import com.xlab.core.render.argbToPacked
import com.xlab.core.render.grainCell
import kotlin.math.floor
import kotlin.math.sqrt

/** Long side of the cached look thumbnail. Larger than the 92 dp tile, small enough to bake off the UI thread. */
const val LOOK_THUMB_LONG = 192

/** Fields that change the tile. Name, brand, order and id do not. */
fun lookPreviewKey(look: Look): Look = look.copy(id = "", name = "", brand = "", order = 0f)

/** Size that keeps the picture's shape and never grows past [longSide]. */
fun thumbnailSize(width: Int, height: Int, longSide: Int = LOOK_THUMB_LONG): Pair<Int, Int> {
    val w = width.coerceAtLeast(1)
    val h = height.coerceAtLeast(1)
    val long = maxOf(w, h)
    if (long <= longSide) return w to h
    val scale = longSide.toFloat() / long
    return maxOf(1, (w * scale).toInt()) to maxOf(1, (h * scale).toInt())
}

/** One small copy, reused for every look. Returns [picture] when it is already small enough. */
fun smallThumbnail(picture: Bitmap, longSide: Int = LOOK_THUMB_LONG): Bitmap {
    val (w, h) = thumbnailSize(picture.width, picture.height, longSide)
    if (w == picture.width && h == picture.height) return picture
    return Bitmap.createScaledBitmap(picture, w, h, true)
}

/** Table first, then grain sized for this thumbnail so the specks still show. */
fun lookPreviewPixels(src: IntArray, width: Int, height: Int, table: CubeLut, look: Look, seed: Int = 1): IntArray {
    val c = FloatArray(3)
    val cell = grainCell(look.grainSize, maxOf(width, height))
    return IntArray(src.size) { i ->
        val v = src[i]
        table.sample((v shr 16 and 255) / 255f, (v shr 8 and 255) / 255f, (v and 255) / 255f, c)
        if (look.grain > 0f) {
            val l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
            val add = grainAt(i % width, i / width, cell, seed + 1) * GRAIN * look.grain * sqrt(maxOf(0f, 4f * l * (1f - l)))
            for (k in 0..2) c[k] += add
        }
        (0xff shl 24) or
            ((c[0] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 16) or
            ((c[1] * 255f + 0.5f).toInt().coerceIn(0, 255) shl 8) or
            (c[2] * 255f + 0.5f).toInt().coerceIn(0, 255)
    }
}

fun lookSample(picture: Bitmap, table: CubeLut, look: Look, seed: Int = 1): Bitmap {
    val pixels = IntArray(picture.width * picture.height)
    picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
    val out = lookPreviewPixels(pixels, picture.width, picture.height, table, look, seed)
    return Bitmap.createBitmap(out, picture.width, picture.height, Bitmap.Config.ARGB_8888)
}

/** [picture] with the light and detail that no table can give, or as it is when [adjust] asks for none. */
fun litSample(picture: Bitmap, adjust: Adjust): Bitmap {
    val pixels = IntArray(picture.width * picture.height)
    picture.getPixels(pixels, 0, picture.width, 0, 0, picture.width, picture.height)
    val plain = argbToPacked(picture.width, picture.height, pixels)
    // noise and sharpness are too fine to be seen this small
    val seen = adjust.copy(noise = 0f, colorNoise = 0f, sharpness = 0f)
    val worked = Worked(plain).of(PhotoEdit(adjust = seen))
    val lit = vignetted(worked, Frame(0, 0, plain.width, plain.height), seen)
    if (lit === plain) return picture
    for (i in pixels.indices) lit.data[i].let { pixels[i] = (0xff shl 24) or ((it ushr 22) shl 16) or ((it shr 12 and 255) shl 8) or (it shr 2 and 255) }
    return Bitmap.createBitmap(pixels, picture.width, picture.height, Bitmap.Config.ARGB_8888)
}

private fun hash(x: Int, y: Int, seed: Int): Float {
    var h = x * 374761393 + y * 668265263 + seed * 1274126177
    h = (h xor (h ushr 13)) * 1274126177
    return ((h xor (h ushr 16)) and 0xffff) / 65535f - 0.5f
}

private fun grainAt(x: Int, y: Int, cell: Float, seed: Int): Float {
    val fx = (0.8f * x + 0.6f * y) / cell
    val fy = (0.8f * y - 0.6f * x) / cell
    val x0 = floor(fx).toInt()
    val y0 = floor(fy).toInt()
    var ax = fx - x0
    var ay = fy - y0
    ax *= ax * (3f - 2f * ax)
    ay *= ay * (3f - 2f * ay)
    val top = hash(x0, y0, seed) * (1 - ax) + hash(x0 + 1, y0, seed) * ax
    val bottom = hash(x0, y0 + 1, seed) * (1 - ax) + hash(x0 + 1, y0 + 1, seed) * ax
    return top * (1 - ay) + bottom * ay
}
