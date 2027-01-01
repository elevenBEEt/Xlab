package com.xlab.camera.save

import com.xlab.core.edit.EDIT_TABLE
import kotlin.math.sqrt
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Worked
import com.xlab.core.edit.textWithin
import com.xlab.core.edit.parsePhotoEdit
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
import com.xlab.core.render.turned
import com.xlab.core.save.kindOf
import com.xlab.core.save.shotOf
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.ceil

/** As many pixels as the camera's largest photo has. More were never tried, and a photo with 200 million of them would not fit into the memory. */
private const val MOST_PIXELS = 4080 * 3060

private const val SMALLEST = 32

/** How much smaller a photo is opened, at most [longSide] long and never with more than [MOST_PIXELS]. */
internal fun openedAt(width: Int, height: Int, longSide: Int = Int.MAX_VALUE): Float =
    minOf(1f, longSide / maxOf(width, height).toFloat(), sqrt(MOST_PIXELS / (width.toFloat() * height)))

/** Reads an original, already turned upright, no larger than [longSide]. [size] is told how large it really is. */
fun Context.loadOriginal(uri: Uri, longSide: Int = Int.MAX_VALUE, size: (width: Int, height: Int) -> Unit = { _, _ -> }): PackedImage {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        size(info.size.width, info.size.height)
        val scale = openedAt(info.size.width, info.size.height, longSide)
        if (scale < 1f) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
    }
    check(minOf(bitmap.width, bitmap.height) >= SMALLEST) { "it is too small" }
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

/**
 * Red where the light of the [shown] photo is lost to white, and blue where it is lost to black. A border is meant to be so.
 * Of a large picture several pixels become one, which is marked when any of them is lost.
 */
fun lostLight(shown: Bitmap, edit: PhotoEdit): Bitmap {
    val w = shown.width
    val h = shown.height
    // a border of 4 % of the shorter side of what is inside
    val border = if (edit.extras.border == "none") 0 else ceil(minOf(w, h) * 0.04f / 1.08f).toInt() + 1
    val step = ceil(sqrt(w * h / MOST_MARKS)).toInt().coerceAtLeast(1)
    val across = (w + step - 1) / step
    val down = (h + step - 1) / step
    val marks = IntArray(across * down)
    val row = IntArray(w)
    for (y in border until h - border) {
        shown.getPixels(row, 0, w, 0, y, w, 1)
        for (x in border until w - border) {
            val v = row[x]
            val most = maxOf(v shr 16 and 255, v shr 8 and 255, v and 255)
            if (most >= 254) marks[y / step * across + x / step] = 0xffff3b30.toInt()
            else if (most <= 1) marks[y / step * across + x / step] = 0xff3f8cff.toInt()
        }
    }
    return Bitmap.createBitmap(marks, across, down, Bitmap.Config.ARGB_8888)
}

private const val MOST_MARKS = 2_500_000f

/** The edges that are sharpened, as they lie in the edited photo: white where they are, and clear elsewhere. */
fun edgesOf(from: Worked, edit: PhotoEdit): Bitmap = laidOver(turned(from.edges(edit), edit.cut), edit, 0xffffff, 1f)

/** Something about a photo that is drawn over it, as where a mask is. [cover] has a number from 0 to 255 for each pixel of the original. */
fun coverOf(cover: ByteArray, width: Int, height: Int, edit: PhotoEdit, color: Int, most: Float): Bitmap = placedCoverOf(cover, width, height, edit, color, most).first

/** As [coverOf], and where it lies on the edited photo. A small one is cut at its own whole pixels, and those are not where the photo is cut. */
fun placedCoverOf(cover: ByteArray, width: Int, height: Int, edit: PhotoEdit, color: Int, most: Float): Pair<Bitmap, Part> {
    val whole = turned(PackedImage(width, height, IntArray(cover.size) { (cover[it].toInt() and 255) shl 2 }), edit.cut)
    val bitmap = laidOver(whole, edit, color, most)
    val frame = edit.cut.frame(whole.width, whole.height)
    val border = (bitmap.width - frame.width) / 2f
    val box = edit.cut.box(whole.width, whole.height)
    val w = (box.right - box.left) * whole.width
    val h = (box.bottom - box.top) * whole.height
    // the same part of the shorter side, before it is rounded
    val rim = border * minOf(w, h) / minOf(frame.width, frame.height)
    val left = (frame.x - border - box.left * whole.width + rim) / (w + 2 * rim)
    val top = (frame.y - border - box.top * whole.height + rim) / (h + 2 * rim)
    return bitmap to Part(left, top, left + bitmap.width / (w + 2 * rim), top + bitmap.height / (h + 2 * rim))
}

/** The last of the three colors says how much of [color] is there, cut as the photo. [whole] is turned already. */
private fun laidOver(whole: PackedImage, edit: PhotoEdit, color: Int, most: Float): Bitmap {
    val frame = edit.cut.frame(whole.width, whole.height)
    val border = borderFor(edit.extras.border, frame).width
    val out = Bitmap.createBitmap(frame.width + 2 * border, frame.height + 2 * border, Bitmap.Config.ARGB_8888)
    val row = IntArray(frame.width)
    for (y in 0 until frame.height) {
        for (x in row.indices) row[x] = (((whole[(y + frame.y) * whole.width + x + frame.x] and 1023) shr 2) * most).toInt() shl 24 or color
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

/** Saves a new photo from an original. [lut] has all the colors of the [edit], which is kept inside the photo so it can be changed again. */
fun Context.saveAgain(uri: Uri, film: Look?, lut: CubeLut, settings: Settings, edit: PhotoEdit, /** Someone's own photo, not one that Xlab took. */ foreign: Boolean = false, /** Its date as the editor showed it. */ dated: Long? = null): Uri {
    // better known now than when the copy opens without its changes
    val notes = checkNotNull(edit.textWithin(MOST_NOTES)) { "There are too many brush strokes in this photo" }
    val loaded = loadOriginal(uri)
    val start = System.nanoTime()
    val worked = workedOnce(loaded, edit)
    val middle = System.nanoTime()
    val (picture, frame) = cutOut(worked, edit, keep = false)
    Diagnostics.log("Editing: light, detail and masks in ${(middle - start) / 1_000_000} ms, turned and cut in ${(System.nanoTime() - middle) / 1_000_000} ms")
    val note = film?.fullName ?: "Edited"
    val meta = if (foreign) {
        // its name is not to be trusted: one that looks like Xlab's belongs to a photo with an original of its own
        val from = originOf(uri)
        val now = System.currentTimeMillis()
        val shot = sourcesOfCopies().entries.firstOrNull { it.value == uri }?.key ?: shotAt(now)
        ShotMeta(dated ?: from.timeMillis ?: now, 0, note = note, details = notes, shot = shot, make = from.make, model = from.model)
    } else {
        val name = contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        val plain = ShotMeta(name?.let(::timeOf) ?: System.currentTimeMillis(), 0, note = note, details = notes)
        // the same shot in the name links the copy to its original
        if (name == null) plain else plain.copy(kind = kindOf(name), shot = shotOf(name) ?: plain.shot)
    }
    val taken = meta.timeMillis
    val made = saveJpeg(jpegOf(picture, lut, edit.finish(film), frame, settings.sharpenFor(foreign), taken.toInt(), settings.number(Keys.QUALITY).toInt(), edit.extras, taken), meta)
    if (foreign) keepSource(meta.shot, uri)
    return made
}
