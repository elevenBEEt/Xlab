package com.xlab.camera.save

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.core.save.shotOf

/** A finished photo, with the untouched original it came from if that was kept. */
data class Photo(val uri: Uri, val name: String, val original: Uri?, /** [original] is someone's own photo from elsewhere. It is only ever read. */ val foreign: Boolean = false)

private val pictures: Uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
private val downloads: Uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI

/** Where originals were kept up to version 0.6, in plain sight of every gallery. */
private const val OLD_ORIGINALS = "Pictures/Xlab/Originals"

private fun Context.filesIn(base: Uri, folder: String, ending: String): List<Pair<Uri, String>> {
    contentResolver.query(
        base, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
        "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?", arrayOf("$folder/", "%$ending"),
        "${MediaStore.MediaColumns.DISPLAY_NAME} DESC",
    )?.use { c -> return buildList { while (c.moveToNext()) add(ContentUris.withAppendedId(base, c.getLong(0)) to c.getString(1)) } }
    return emptyList()
}

/** The untouched originals, by what their names have in common with those of their photos. */
fun Context.originals(): Map<String, Uri> = (filesIn(pictures, OLD_ORIGINALS, ".jpg") + filesIn(downloads, ORIGINALS, HIDDEN))
    .mapNotNull { (uri, name) -> shotOf(name)?.let { it to uri } }.toMap()

/** Every photo this app took, newest first. Needs no permission because the app made them. */
fun Context.photos(originals: Map<String, Uri> = originals()): List<Photo> {
    val elsewhere = sourcesOfCopies()
    return filesIn(pictures, PHOTOS, ".jpg").map { (uri, name) ->
        val shot = shotOf(name)
        val own = shot?.let(originals::get)
        val source = if (own == null) shot?.let(elsewhere::get) else null
        Photo(uri, name, own ?: source, source != null)
    }
}

/**
 * Moves originals and test files of earlier versions out of the gallery and returns how many it moved.
 * Android cannot move a file from Pictures to Download, so each is copied, checked and only then deleted.
 */
fun Context.hideOldFiles(): Int {
    val old = filesIn(pictures, OLD_ORIGINALS, ".jpg").map { it to ORIGINALS } + filesIn(downloads, DOWNLOADS, "_TEST.dng").map { it to DOWNLOADS }
    if (old.isEmpty()) return 0
    val there = listOf(ORIGINALS, DOWNLOADS).associateWith { folder -> filesIn(downloads, folder, HIDDEN).associate { (uri, name) -> name to uri } }
    var moved = 0
    for ((file, folder) in old) runCatching {
        val (uri, name) = file
        val size = sizeOf(uri)
        check(size > 0) { "$name is empty or unreadable" }
        // a copy may be left from a run that was cut short
        val before = there.getValue(folder)[name + HIDDEN]?.takeIf { sizeOf(it) == size }
        val copy = before ?: saveDownload(name + HIDDEN, HIDDEN_TYPE, folder) { out ->
            checkNotNull(contentResolver.openInputStream(uri)) { "Could not read $name" }.use { it.copyTo(out) }
        }
        check(sizeOf(copy) == size) { "The copy of $name is incomplete" }
        contentResolver.delete(uri, null, null)
        moved++
    }.onFailure { Diagnostics.log("Could not hide an old file", it) }
    return moved
}

private fun Context.sizeOf(uri: Uri): Long = contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1

/** Whether a photo of the same shot as this one is there. Not knowing is an error, as an original may be deleted after this. */
internal fun Context.isUsed(name: String): Boolean {
    val shot = checkNotNull(shotOf(name)) { "$name is no photo of Xlab" }
    val asked = Bundle().apply {
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$PHOTOS/", "$shot%"))
        // what is in the trash can come back
        if (Build.VERSION.SDK_INT >= 30) putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }
    return checkNotNull(contentResolver.query(pictures, arrayOf(MediaStore.MediaColumns._ID), asked, null)) { "The photos could not be listed" }.use { it.count > 0 }
}

/** Deletes a photo, and its original too unless another copy still uses it. A photo from elsewhere always stays. */
fun Context.deletePhoto(photo: Photo, all: List<Photo>) {
    contentResolver.delete(photo.uri, null, null)
    if (photo.original == null || all.any { it.uri != photo.uri && it.original == photo.original }) return
    if (photo.foreign) forgetSource(photo.original) else (applicationContext as App).afterDeleting(photo)
}

/** Deletes several. An original shared by some of them goes with the last one. [gone] hears of each that is really deleted. */
fun Context.deletePhotos(chosen: List<Photo>, all: List<Photo>, gone: (Photo) -> Unit = {}) {
    var left = all
    for (photo in chosen) runCatching { deletePhoto(photo, left) }
        .onSuccess { left = left.filter { it.uri != photo.uri }; gone(photo) }.onFailure { Diagnostics.log("Could not delete a photo", it) }
}

private val thumbnails = LruCache<Uri, Bitmap>(150)

fun Context.thumbnailOf(uri: Uri): Bitmap? = thumbnails.get(uri) ?: runCatching { contentResolver.loadThumbnail(uri, Size(360, 360), null) }
    .onFailure { Diagnostics.log("No thumbnail for a photo", it) }.getOrNull()?.also { thumbnails.put(uri, it) }
