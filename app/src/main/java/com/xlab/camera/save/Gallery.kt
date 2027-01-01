package com.xlab.camera.save

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/** A photo anywhere on the phone. It is only ever read. */
data class GalleryPhoto(val photo: Photo, val taken: Long, val album: String, val albumName: String)

/** How much of the phone's photos Android lets the app see. */
enum class Sees { NOTHING, SOME, ALL }

/** What to ask Android for. With the last one it can also give only some photos, and says so. */
val galleryPermissions: Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

fun Context.sees(): Sees = when {
    checkSelfPermission(galleryPermissions.first()) == PackageManager.PERMISSION_GRANTED -> Sees.ALL
    galleryPermissions.size > 1 && checkSelfPermission(galleryPermissions.last()) == PackageManager.PERMISSION_GRANTED -> Sees.SOME
    else -> Sees.NOTHING
}

/** Every photo on the phone but those of Xlab, newest first. */
fun Context.gallery(): List<GalleryPhoto> {
    val base = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val columns = arrayOf(
        MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.MIME_TYPE,
        MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_MODIFIED, MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
    )
    return contentResolver.query(base, columns, null, null, null)?.use { c ->
        buildList {
            while (c.moveToNext()) {
                val folder = c.getString(2).orEmpty()
                // the editor cannot open a DNG yet
                if (folder.startsWith("$PHOTOS/") || folder.startsWith("$DOWNLOADS/") || c.getString(3) == RAW_TYPE) continue
                val uri = ContentUris.withAppendedId(base, c.getLong(0))
                // a screenshot has no date of its own
                val taken = c.getLong(4).takeIf { it > 0 } ?: (c.getLong(5) * 1000)
                // many cameras count from 1 again, and a photo can be renamed
                add(GalleryPhoto(Photo(uri, "$taken $folder${c.getString(1).orEmpty()}", uri, foreign = true), taken, c.getString(6).orEmpty(), c.getString(7) ?: "Other"))
            }
        }
    }.orEmpty().sortedByDescending { it.taken }
}

/** One of the photos in Android's own list. The app may read it as long as it may see them, with nothing to ask for. */
internal fun Uri.isListed() = authority == MediaStore.AUTHORITY && pathSegments.firstOrNull() != "picker"

private const val RAW_TYPE = "image/x-adobe-dng"
