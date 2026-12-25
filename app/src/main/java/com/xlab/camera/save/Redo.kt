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
import java.text.SimpleDateFormat
import java.util.Locale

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

/** When a photo was taken, from its name: Android knows no date for a file it does not see as a picture. */
fun timeOf(fileName: String): Long? = shotOf(fileName)?.let {
    runCatching { SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).parse(it.removePrefix("XLAB_"))?.time }.getOrNull()
}

/** Saves a new photo from a kept original, with today's look. */
fun Context.saveAgain(uri: Uri, look: Look, lut: CubeLut, settings: Settings): Uri {
    val picture = loadOriginal(uri)
    val name = contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    val taken = name?.let(::timeOf) ?: System.currentTimeMillis()
    val plain = ShotMeta(taken, 0, note = look.fullName)
    // the same shot in the name links the copy to its original
    val meta = if (name == null) plain else plain.copy(kind = kindOf(name), shot = shotOf(name) ?: plain.shot)
    val frame = frameFor(picture.width, picture.height, settings.text(Keys.ASPECT))
    val bitmap = renderBitmap(picture, lut, look, frame, settings.number(Keys.SHARPEN), taken.toInt())
    try {
        return saveJpeg(bitmap, meta, settings.number(Keys.QUALITY).toInt())
    } finally {
        bitmap.recycle()
    }
}
