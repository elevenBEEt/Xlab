package com.xlab.camera.save

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.camera.exifOrientation
import com.xlab.core.NativeImage
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import com.xlab.core.raw.writeDng
import com.xlab.core.render.Border
import com.xlab.core.render.Extras
import com.xlab.core.render.Frame
import com.xlab.core.render.LightMap
import com.xlab.core.render.Part
import com.xlab.core.render.borderFor
import com.xlab.core.render.encodePhoto
import com.xlab.core.render.lightFor
import com.xlab.core.render.renderPhoto
import com.xlab.core.render.stampText
import com.xlab.core.render.withStamp
import com.xlab.core.save.photoName
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

const val PHOTOS = "Pictures/Xlab"
const val DOWNLOADS = "Download/Xlab"

/** Galleries show every picture file in every folder. With this ending a file is no picture to them, though nothing inside it changes. */
const val HIDDEN = ".bin"
const val HIDDEN_TYPE = "application/octet-stream"

/** Untouched originals, needed to change the film later. */
const val ORIGINALS = "$DOWNLOADS/Originals"

data class ShotMeta(
    val timeMillis: Long,
    val rotation: Int,
    val exposureNs: Long? = null,
    val iso: Int? = null,
    val aperture: Float? = null,
    val focalLength: Float? = null,
    val note: String = "",
    /** Technical record for tuning, empty unless test mode is on. */
    val details: String = "",
    /** Photo, HDR or Night. */
    val kind: String = "Photo",
    /** What every file of one shot has in common. */
    val shot: String = shotAt(timeMillis),
    val make: String? = Build.MANUFACTURER,
    val model: String? = Build.MODEL,
) {
    val name: String get() = photoName(shot, kind, note)
}

internal fun shotAt(timeMillis: Long) = "XLAB_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timeMillis))

/** Writes a file that only becomes visible once it is complete; removes it on failure. */
private fun Context.publish(collection: Uri, folder: String, name: String, mime: String, write: (OutputStream) -> Unit): Uri {
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(contentResolver.insert(collection, values)) { "Could not create $name" }
    try {
        checkNotNull(contentResolver.openOutputStream(uri)) { "Could not open $name" }.use(write)
        contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Throwable) {
        contentResolver.delete(uri, null, null)
        throw e
    }
}

fun Context.savePicture(name: String, mime: String, folder: String = PHOTOS, write: (OutputStream) -> Unit): Uri =
    publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, folder, name, mime, write)

fun Context.saveDownload(name: String, mime: String, folder: String = DOWNLOADS, write: (OutputStream) -> Unit): Uri =
    publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, folder, name, mime, write)

fun renderBitmap(src: PackedImage, lut: CubeLut, look: Look, frame: Frame, sharpen: Float, seed: Int, light: LightMap? = null): Bitmap {
    val bitmap = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
    renderPhoto(src, lut, look, frame, sharpen, seed, light = light) { y, rows, pixels ->
        synchronized(bitmap) { bitmap.setPixels(pixels, 0, frame.width, 0, y, frame.width, rows) }
    }
    return bitmap
}

/** Photo files take one line of plain letters, and no more than 64 KB of notes. An edit with many brush strokes needs most of them. */
fun forExif(text: String): String = text.trim().replace(Regex("\\s*\\n\\s*"), " | ").replace(Regex("[^\\x20-\\x7E]"), "?").take(MOST_NOTES)

const val MOST_NOTES = 60_000

/** The untouched picture. */
val NO_EXTRAS = Extras(glow = 0f)

/** Runs [draw] with the light and the border that [extras] ask for, and with the date written into the picture meanwhile. */
private fun <T> with(extras: Extras, src: PackedImage, look: Look, frame: Frame, seed: Int, timeMillis: Long, rotation: Int, draw: (LightMap?, Border) -> T): T {
    val light = lightFor(src, frame, look.glow * extras.glow, extras.leakStrength, seed)
    val border = borderFor(extras.border, frame)
    if (!extras.date) return draw(light, border)
    val c = Calendar.getInstance().apply { timeInMillis = timeMillis }
    return src.withStamp(stampText(c[Calendar.YEAR], c[Calendar.MONTH] + 1, c[Calendar.DAY_OF_MONTH]), frame, rotation) { draw(light, border) }
}

/** The finished picture for the screen. Two of them from one [src] must not be made at the same time. */
fun bitmapOf(
    src: PackedImage, lut: CubeLut, look: Look, frame: Frame, sharpen: Float, seed: Int, extras: Extras, timeMillis: Long = seed.toLong(), rotation: Int = 0,
): Bitmap = with(extras, src, look, frame, seed, timeMillis, rotation) { light, border ->
    val inner = renderBitmap(src, lut, look, frame, sharpen, seed, light)
    if (border.width == 0) return@with inner
    Bitmap.createBitmap(inner.width + 2 * border.width, inner.height + 2 * border.width, Bitmap.Config.ARGB_8888).also {
        it.eraseColor(Color.rgb(border.level, border.level, border.level))
        Canvas(it).drawBitmap(inner, border.width.toFloat(), border.width.toFloat(), null)
        inner.recycle()
    }
}

/** A [part] of the finished picture with each of its pixels. */
class CloseUp(val bitmap: Bitmap, val part: Part)

/** The pixels of [bitmapOf] in and around [part], and only those. Null when it shows nothing but border. */
fun closeUpOf(
    src: PackedImage, lut: CubeLut, look: Look, frame: Frame, sharpen: Float, seed: Int, extras: Extras, timeMillis: Long, part: Part,
): CloseUp? = with(extras, src, look, frame, seed, timeMillis, 0) { light, border ->
    val at = part.pixels(frame, border.width) ?: return@with null
    val bitmap = Bitmap.createBitmap(at.width, at.height, Bitmap.Config.ARGB_8888)
    renderPhoto(src, lut, look, frame, sharpen, seed, light = light, rows = at.y until at.y + at.height) { y, rows, pixels ->
        synchronized(bitmap) { bitmap.setPixels(pixels, at.x, frame.width, 0, y - at.y, at.width, rows) }
    }
    CloseUp(bitmap, Part.of(at, frame, border.width))
}

/**
 * The picture in this look as a JPEG file, still without notes about the photo.
 *
 * @param rotation how far the photo will be turned clockwise when it is shown, so the date is upright then
 */
fun jpegOf(
    src: PackedImage, lut: CubeLut, look: Look, frame: Frame, sharpen: Float, seed: Int, quality: Int,
    extras: Extras = NO_EXTRAS, timeMillis: Long = seed.toLong(), rotation: Int = 0,
): ByteArray {
    if (NativeImage.available) return with(extras, src, look, frame, seed, timeMillis, rotation) { light, border -> encodePhoto(src, lut, look, frame, sharpen, seed, quality, light, border) }
    val bitmap = bitmapOf(src, lut, look, frame, sharpen, seed, extras, timeMillis, rotation)
    try {
        return ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)) { "Could not write the JPEG" } }.toByteArray()
    } finally {
        bitmap.recycle()
    }
}

/** Where the picture data of a JPEG file starts, after all its descriptions. */
internal fun pictureStart(jpeg: ByteArray): Int {
    fun at(i: Int) = jpeg[i].toInt() and 255
    var i = 2
    while (i + 4 <= jpeg.size) {
        check(at(i) == 0xff) { "Not a JPEG file" }
        if (at(i + 1) == 0xda) return i
        i += 2 + (at(i + 2) shl 8) + at(i + 3)
    }
    error("A JPEG file without a picture")
}

/** Adds the notes to a [jpeg] file and saves it. An [original] stays out of the gallery. */
fun Context.saveJpeg(jpeg: ByteArray, meta: ShotMeta, original: Boolean = false): Uri {
    val name = meta.name + ".jpg"
    val start = pictureStart(jpeg)
    // The notes go into the first few hundred bytes, so only those take the way through a file. The end marker makes it complete.
    val temp = File.createTempFile("notes", ".jpg", cacheDir)
    val head = try {
        temp.outputStream().use {
            it.write(jpeg, 0, start)
            it.write(END)
        }
        ExifInterface(temp).apply {
            val time = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(meta.timeMillis))
            setAttribute(ExifInterface.TAG_DATETIME, time)
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, time)
            setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation(meta.rotation).toString())
            setAttribute(ExifInterface.TAG_COLOR_SPACE, ExifInterface.COLOR_SPACE_S_RGB.toString())
            setAttribute(ExifInterface.TAG_MAKE, meta.make)
            setAttribute(ExifInterface.TAG_MODEL, meta.model)
            setAttribute(ExifInterface.TAG_SOFTWARE, "Xlab")
            if (meta.note.isNotEmpty()) setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, meta.note)
            if (meta.details.isNotEmpty()) setAttribute(ExifInterface.TAG_USER_COMMENT, forExif(meta.details))
            meta.exposureNs?.let { setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
            meta.iso?.let { setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString()) }
            meta.aperture?.let { setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
            meta.focalLength?.let { setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).toInt()}/1000") }
            saveAttributes()
        }
        temp.readBytes()
    } finally {
        temp.delete()
    }
    check(head.size > start && head.takeLast(2) == END.toList()) { "The notes could not be added" }
    val write = { out: OutputStream ->
        out.write(head, 0, head.size - END.size)
        out.write(jpeg, start, jpeg.size - start)
    }
    return if (original) saveDownload(name + HIDDEN, HIDDEN_TYPE, ORIGINALS, write) else savePicture(name, "image/jpeg", write = write)
}

private val END = byteArrayOf(0xff.toByte(), 0xd9.toByte())

/** A [test] file stays out of the gallery. */
fun Context.saveDng(name: String, frame: RawSource, raw: RawMeta, meta: ShotMeta, test: Boolean = false): Uri {
    val time = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(meta.timeMillis))
    val write = { out: OutputStream ->
        out.buffered(1 shl 16).also { writeDng(it, frame, raw, exifOrientation(meta.rotation), Build.MANUFACTURER, Build.MODEL, time) }.flush()
    }
    return if (test) saveDownload("$name.dng$HIDDEN", HIDDEN_TYPE, write = write) else savePicture("$name.dng", "image/x-adobe-dng", write = write)
}
