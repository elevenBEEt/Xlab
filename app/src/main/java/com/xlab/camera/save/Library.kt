package com.xlab.camera.save

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.xlab.camera.Diagnostics
import com.xlab.core.save.shotOf

/** A finished photo, with the untouched original it came from if that was kept. */
data class Photo(val uri: Uri, val name: String, val original: Uri?)

private fun Context.jpegsIn(folder: String): List<Pair<Uri, String>> {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    contentResolver.query(
        base, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.MIME_TYPE} = ?", arrayOf("$folder/", "image/jpeg"),
        "${MediaStore.MediaColumns.DISPLAY_NAME} DESC",
    )?.use { c -> return buildList { while (c.moveToNext()) add(ContentUris.withAppendedId(base, c.getLong(0)) to c.getString(1)) } }
    return emptyList()
}

/** Every photo this app took, newest first. Needs no permission because the app made them. */
fun Context.photos(): List<Photo> {
    val originals = jpegsIn(ORIGINALS).mapNotNull { (uri, name) -> shotOf(name)?.let { it to uri } }.toMap()
    return jpegsIn(PHOTOS).map { (uri, name) -> Photo(uri, name, shotOf(name)?.let(originals::get)) }
}

/** Deletes a photo, and its original too unless another copy still uses it. */
fun Context.deletePhoto(photo: Photo, all: List<Photo>) {
    contentResolver.delete(photo.uri, null, null)
    if (photo.original != null && all.none { it.uri != photo.uri && it.original == photo.original }) contentResolver.delete(photo.original, null, null)
}

private val thumbnails = LruCache<Uri, Bitmap>(150)

fun Context.thumbnailOf(uri: Uri): Bitmap? = thumbnails.get(uri) ?: runCatching { contentResolver.loadThumbnail(uri, Size(360, 360), null) }
    .onFailure { Diagnostics.log("No thumbnail for a photo", it) }.getOrNull()?.also { thumbnails.put(uri, it) }
