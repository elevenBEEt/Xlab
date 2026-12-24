package com.xlab.camera.save

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.camera.exifOrientation
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import com.xlab.core.raw.writeDng
import com.xlab.core.render.Frame
import com.xlab.core.render.renderPhoto
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val PHOTOS = "Pictures/Xlab"
const val ORIGINALS = "Pictures/Xlab/Originals"

data class ShotMeta(
    val timeMillis: Long,
    val rotation: Int,
    val exposureNs: Long? = null,
    val iso: Int? = null,
    val aperture: Float? = null,
    val focalLength: Float? = null,
    val note: String = "",
) {
    val name: String get() = "XLAB_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(timeMillis))
}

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

fun Context.saveDownload(name: String, mime: String, write: (OutputStream) -> Unit): Uri =
    publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Xlab", name, mime, write)

fun renderBitmap(src: PackedImage, lut: CubeLut, look: Look, frame: Frame, sharpen: Float, seed: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
    renderPhoto(src, lut, look, frame, sharpen, seed) { y, rows, pixels ->
        synchronized(bitmap) { bitmap.setPixels(pixels, 0, frame.width, 0, y, frame.width, rows) }
    }
    return bitmap
}

fun Context.saveJpeg(bitmap: Bitmap, meta: ShotMeta, quality: Int, folder: String = PHOTOS, suffix: String = ""): Uri {
    val name = meta.name + suffix + ".jpg"
    val temp = File(cacheDir, name)
    try {
        temp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it)) { "Could not write the JPEG" } }
        ExifInterface(temp).apply {
            val time = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(meta.timeMillis))
            setAttribute(ExifInterface.TAG_DATETIME, time)
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, time)
            setAttribute(ExifInterface.TAG_ORIENTATION, exifOrientation(meta.rotation).toString())
            setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            setAttribute(ExifInterface.TAG_SOFTWARE, "Xlab")
            if (meta.note.isNotEmpty()) setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, meta.note)
            meta.exposureNs?.let { setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
            meta.iso?.let { setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString()) }
            meta.aperture?.let { setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
            meta.focalLength?.let { setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(it * 1000).toInt()}/1000") }
            saveAttributes()
        }
        return savePicture(name, "image/jpeg", folder) { out -> temp.inputStream().use { it.copyTo(out) } }
    } finally {
        temp.delete()
    }
}

fun Context.saveDng(name: String, frame: RawSource, raw: RawMeta, meta: ShotMeta): Uri {
    val time = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(meta.timeMillis))
    return savePicture("$name.dng", "image/x-adobe-dng") { out ->
        out.buffered(1 shl 16).also { writeDng(it, frame, raw, exifOrientation(meta.rotation), Build.MANUFACTURER, Build.MODEL, time) }.flush()
    }
}

/** Kept originals, newest first. Needs no permission because this app made them. */
fun Context.originals(): List<Uri> {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    contentResolver.query(
        base, arrayOf(MediaStore.MediaColumns._ID), "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
        arrayOf("$ORIGINALS/"), "${MediaStore.MediaColumns.DISPLAY_NAME} DESC",
    )?.use { c -> return buildList { while (c.moveToNext()) add(ContentUris.withAppendedId(base, c.getLong(0))) } }
    return emptyList()
}
