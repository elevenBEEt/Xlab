package com.xlab.camera.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.LitCopy
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.locallyLit
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Extras
import com.xlab.core.render.Frame
import com.xlab.core.render.Part
import com.xlab.core.render.argbToPacked
import com.xlab.core.render.turned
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

fun showWith(picture: PackedImage, look: Look, lut: CubeLut, glow: Float = 1f): Bitmap =
    bitmapOf(picture, lut, look, Frame(0, 0, picture.width, picture.height), 0f, 1, Extras(glow))

/** What [saveAgain] will save, from a smaller [picture] that already has the light of [LitCopy]. */
fun showEdited(picture: PackedImage, film: Look?, lut: CubeLut, edit: PhotoEdit, taken: Long): Bitmap {
    val whole = turned(picture, edit.cut.quarter, edit.cut.angle)
    return bitmapOf(whole, lut, edit.finish(film), edit.cut.frame(whole.width, whole.height), 0f, taken.toInt(), edit.extras, taken)
}

/** The [part] of [showEdited] someone looks at closely. With the whole original as [picture] it is what [saveAgain] will save, pixel by pixel. */
fun showCloseUp(picture: PackedImage, film: Look?, lut: CubeLut, edit: PhotoEdit, taken: Long, sharpen: Float, part: Part): CloseUp? {
    val whole = turned(picture, edit.cut.quarter, edit.cut.angle)
    return closeUpOf(whole, lut, edit.finish(film), edit.cut.frame(whole.width, whole.height), sharpen, taken.toInt(), edit.extras, taken, part)
}

/** When a photo was taken, from its name: Android knows no date for a file it does not see as a picture. */
fun timeOf(fileName: String): Long? = shotOf(fileName)?.let {
    runCatching { SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).parse(it.removePrefix("XLAB_"))?.time }.getOrNull()
}

/** What was changed about a saved copy, or null for a photo as the camera made it. */
fun Context.editOf(photo: Uri): PhotoEdit? = runCatching {
    contentResolver.openInputStream(photo)?.use { ExifInterface(it).getAttribute(ExifInterface.TAG_USER_COMMENT) }?.let(::parsePhotoEdit)
}.onFailure { Diagnostics.log("Could not read how a photo was edited", it) }.getOrNull()

/** Saves a new photo from a kept original. [lut] has all the colors of the [edit], which is kept inside the photo so it can be changed again. */
fun Context.saveAgain(uri: Uri, film: Look?, lut: CubeLut, settings: Settings, edit: PhotoEdit): Uri {
    val loaded = loadOriginal(uri)
    val before = System.nanoTime()
    locallyLit(loaded, edit.adjust, into = loaded)
    val start = System.nanoTime()
    Diagnostics.log("Editing: highlights and shadows in ${(start - before) / 1_000_000} ms")
    val picture = turned(loaded, edit.cut.quarter, edit.cut.angle)
    Diagnostics.log("Editing: turned by ${edit.cut.quarter} quarters and ${edit.cut.angle} degrees in ${(System.nanoTime() - start) / 1_000_000} ms")
    val name = contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    val taken = name?.let(::timeOf) ?: System.currentTimeMillis()
    val plain = ShotMeta(taken, 0, note = film?.fullName ?: "Edited", details = edit.toText())
    // the same shot in the name links the copy to its original
    val meta = if (name == null) plain else plain.copy(kind = kindOf(name), shot = shotOf(name) ?: plain.shot)
    val frame = edit.cut.frame(picture.width, picture.height)
    return saveJpeg(jpegOf(picture, lut, edit.finish(film), frame, settings.number(Keys.SHARPEN), taken.toInt(), settings.number(Keys.QUALITY).toInt(), edit.extras, taken), meta)
}
