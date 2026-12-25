package com.xlab.camera.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import com.xlab.core.render.argbToPacked
import com.xlab.core.render.frameFor
import com.xlab.core.save.kindOf
import com.xlab.core.save.shotOf
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings

/** Reads a kept original, already turned upright, no larger than [longSide]. */
fun Context.loadOriginal(uri: Uri, longSide: Int = Int.MAX_VALUE): PackedImage {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val scale = longSide.toFloat() / maxOf(info.size.width, info.size.height)
        if (scale < 1f) decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
    }
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    return argbToPacked(bitmap.width, bitmap.height, pixels).also { bitmap.recycle() }
}

fun showWith(picture: PackedImage, look: Look, lut: CubeLut): Bitmap =
    renderBitmap(picture, lut, look, Frame(0, 0, picture.width, picture.height), 0f, 1)

/** Saves a new photo from a kept original, with today's look. */
fun Context.saveAgain(uri: Uri, look: Look, lut: CubeLut, settings: Settings): Uri {
    val picture = loadOriginal(uri)
    val (name, date) = contentResolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_TAKEN), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) to (if (it.isNull(1)) null else it.getLong(1)) else null } ?: (null to null)
    val taken = date ?: System.currentTimeMillis()
    val plain = ShotMeta(taken, 0, note = look.fullName)
    // the shot comes from the original's name: Android rounds the date to seconds, which would lose the link between them
    val meta = if (name == null) plain else plain.copy(kind = kindOf(name), shot = shotOf(name) ?: plain.shot)
    val frame = frameFor(picture.width, picture.height, settings.text(Keys.ASPECT))
    val bitmap = renderBitmap(picture, lut, look, frame, settings.number(Keys.SHARPEN), taken.toInt())
    try {
        return saveJpeg(bitmap, meta, settings.number(Keys.QUALITY).toInt())
    } finally {
        bitmap.recycle()
    }
}
