package com.xlab.camera.save

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import java.io.OutputStream

/** Writes a file that only becomes visible once it is complete; removes it on failure. */
private fun Context.publish(
    collection: Uri,
    folder: String,
    name: String,
    mime: String,
    write: (OutputStream) -> Unit,
) {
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
    } catch (e: Throwable) {
        contentResolver.delete(uri, null, null)
        throw e
    }
}

fun Context.savePicture(name: String, mime: String, write: (OutputStream) -> Unit) =
    publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "Pictures/Xlab", name, mime, write)

fun Context.saveDownload(name: String, mime: String, write: (OutputStream) -> Unit) =
    publish(MediaStore.Downloads.EXTERNAL_CONTENT_URI, "Download/Xlab", name, mime, write)
