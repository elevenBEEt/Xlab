package com.xlab.camera.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.Fillings
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.edit.textWithin
import com.xlab.core.edit.vignetted
import com.xlab.core.edit.workedOnce
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Extras
import com.xlab.core.render.Frame
import com.xlab.core.render.Part
import com.xlab.core.render.argbToPacked
import com.xlab.core.render.borderFor
import com.xlab.core.render.half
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

/** What [saveAgain] will save, from a smaller [picture] that [Worked] already worked on. */
fun showEdited(picture: PackedImage, film: Look?, lut: CubeLut, edit: PhotoEdit, taken: Long): Bitmap {
    val (whole, frame) = cutOut(picture, edit, keep = true)
    return bitmapOf(whole, lut, edit.finish(film), frame, 0f, taken.toInt(), edit.extras, taken)
}

/** The [part] of [showEdited] someone looks at closely. With the whole original as [picture] it is what [saveAgain] will save, pixel by pixel. */
fun showCloseUp(picture: PackedImage, film: Look?, lut: CubeLut, edit: PhotoEdit, taken: Long, sharpen: Float, part: Part): CloseUp? {
    val (whole, frame) = cutOut(picture, edit, keep = true)
    return closeUpOf(whole, lut, edit.finish(film), frame, sharpen, taken.toInt(), edit.extras, taken, part)
}

/** Turned, straightened, with its vignette, and the frame that is kept. [keep] says that [picture] itself must stay as it is. */
private fun cutOut(picture: PackedImage, edit: PhotoEdit, keep: Boolean): Pair<PackedImage, Frame> {
    val whole = turned(picture, edit.cut)
    val frame = edit.cut.frame(whole.width, whole.height)
    return (if (keep && whole === picture) vignetted(whole, frame, edit.adjust) else vignetted(whole, frame, edit.adjust, whole)) to frame
}

/** Something about a photo that is drawn over it: where a mask is, what is out of focus. [cover] has a number from 0 to 255 for each pixel of the original. */
fun coverOf(cover: ByteArray, width: Int, height: Int, edit: PhotoEdit, color: Int, most: Float): Bitmap {
    val plain = PackedImage(width, height, IntArray(cover.size) { (cover[it].toInt() and 255) shl 2 })
    val whole = turned(plain, edit.cut)
    val frame = edit.cut.frame(whole.width, whole.height)
    val border = borderFor(edit.extras.border, frame).width
    val out = Bitmap.createBitmap(frame.width + 2 * border, frame.height + 2 * border, Bitmap.Config.ARGB_8888)
    val row = IntArray(frame.width)
    for (y in 0 until frame.height) {
        for (x in row.indices) row[x] = (((whole[(y + frame.y) * whole.width + x + frame.x] and 1023) / 1020f * most * 255f).toInt().coerceIn(0, 255) shl 24) or (color and 0xffffff)
        out.setPixels(row, 0, frame.width, border, y + border, frame.width, 1)
    }
    return out
}

/** When a photo was taken, from its name: Android knows no date for a file it does not see as a picture. */
fun timeOf(fileName: String): Long? = shotOf(fileName)?.let {
    runCatching { SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).parse(it.removePrefix("XLAB_"))?.time }.getOrNull()
}

/** What was changed about a saved copy, or null for a photo as the camera made it. */
fun Context.editOf(photo: Uri): PhotoEdit? = runCatching {
    contentResolver.openInputStream(photo)?.use { ExifInterface(it).getAttribute(ExifInterface.TAG_USER_COMMENT) }?.let(::parsePhotoEdit)
}.onFailure { Diagnostics.log("Could not read how a photo was edited", it) }.getOrNull()

/**
 * Saves a new photo from a kept original. [lut] has all the colors of the [edit], which is kept inside the photo so it can be changed again.
 *
 * @param fillings what was already found for removed things, so the photo gets what was seen
 */
fun Context.saveAgain(uri: Uri, film: Look?, lut: CubeLut, settings: Settings, edit: PhotoEdit, fillings: Fillings? = null): Uri {
    val notes = edit.textWithin(MOST_NOTES)
    // better known now than when the copy opens without its changes
    checkNotNull(notes) { "There are too many brush strokes in this photo" }
    val loaded = loadOriginal(uri)
    val start = System.nanoTime()
    val worked = workedOnce(loaded, edit, fillings ?: Fillings(if (edit.patches.isEmpty()) loaded else loadOriginal(uri, 1800).half()))
    val middle = System.nanoTime()
    val (picture, frame) = cutOut(worked, edit, keep = false)
    Diagnostics.log("Editing: light, detail, masks and blur in ${(middle - start) / 1_000_000} ms, turned and cut in ${(System.nanoTime() - middle) / 1_000_000} ms")
    val name = contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    val taken = name?.let(::timeOf) ?: System.currentTimeMillis()
    val plain = ShotMeta(taken, 0, note = film?.fullName ?: "Edited", details = notes)
    // the same shot in the name links the copy to its original
    val meta = if (name == null) plain else plain.copy(kind = kindOf(name), shot = shotOf(name) ?: plain.shot)
    return saveJpeg(jpegOf(picture, lut, edit.finish(film), frame, settings.number(Keys.SHARPEN), taken.toInt(), settings.number(Keys.QUALITY).toInt(), edit.extras, taken), meta)
}
