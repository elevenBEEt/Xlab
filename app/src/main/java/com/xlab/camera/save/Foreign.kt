package com.xlab.camera.save

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.text.SimpleDateFormat
import java.util.Locale

/*
 * Photos that Xlab did not take. They stay where they are and are only read. The app notes which copy was made from which, so a copy can
 * be changed again. The note stays in the app and is not written into the copy.
 */

private val Context.sources get() = getSharedPreferences("sources", Context.MODE_PRIVATE)

/** The photo each copy was made from, by what the names of its copies have in common. */
internal fun Context.sourcesOfCopies(): Map<String, Uri> = sources.all.mapNotNull { (shot, uri) -> (uri as? String)?.let { shot to Uri.parse(it) } }.toMap()

/** Notes it, and asks Android to let the app read that photo later too. Without that a copy is still a photo, only not to be changed again. */
internal fun Context.keepSource(shot: String, uri: Uri) {
    if (mayReadLater(uri)) sources.edit().putString(shot, uri.toString()).apply()
}

/** Asks Android to let the app read a photo from elsewhere later too, and tells whether it does. */
internal fun Context.mayReadLater(uri: Uri): Boolean = runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    .onFailure { Diagnostics.log("A photo from elsewhere can only be read this once", it) }.isSuccess

/** Gives a photo from elsewhere back, once neither a copy nor a kept edit needs it. */
internal fun Context.letGo(uri: Uri) {
    if (uri in sourcesOfCopies().values || editsNeed(uri) || contentResolver.persistedUriPermissions.none { it.uri == uri }) return
    runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.onFailure { Diagnostics.log("Could not give a photo back", it) }
}

/** Deletes a kept edit. The photo stays. */
internal fun App.dropEdit(photo: Uri) {
    val kept = edits.edits.value[photo]?.photo ?: return
    edits.drop(photo)
    afterEdit(kept)
}

/** What only the edit of [photo] still needed can go now. */
internal fun App.afterEdit(photo: Photo) {
    val original = photo.original ?: return
    if (photo.foreign) return letGo(original)
    // the photo can have been deleted by another app, and then nothing but the edit knew of its original
    runCatching { if (!editsNeed(original) && !isUsed(photo.name)) contentResolver.delete(original, null, null) }.onFailure { Diagnostics.log("Could not delete an original", it) }
}

/** Whether an edit needs this original, other than the one of the photo at [but]. */
internal fun Context.editsNeed(original: Uri, but: Uri? = null) = (applicationContext as App).edits.edits.value.values.any { it.photo.original == original && it.photo.uri != but }

/** After its last copy was deleted. The photo itself is not touched. */
internal fun Context.forgetSource(uri: Uri) {
    sources.edit().apply { for ((shot, kept) in sourcesOfCopies()) if (kept == uri) remove(shot) }.apply()
    letGo(uri)
}

/** What a photo says about itself. */
internal class Origin(val timeMillis: Long?, val make: String?, val model: String?)

internal fun Context.originOf(uri: Uri): Origin {
    val notes = runCatching { contentResolver.openInputStream(uri)?.use(::ExifInterface) }.onFailure { Diagnostics.log("Could not read the notes of a photo", it) }.getOrNull()
    val written = notes?.run { getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: getAttribute(ExifInterface.TAG_DATETIME) }
        ?.let { runCatching { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time }.getOrNull() }
    return Origin(written ?: takenAsListed(uri), notes?.getAttribute(ExifInterface.TAG_MAKE), notes?.getAttribute(ExifInterface.TAG_MODEL))
}

/** When a photo from elsewhere was taken. One without a date keeps that of its first [copy], if this is one, and else it is today's. */
internal fun Context.dateOf(original: Uri, copy: Uri?): Long =
    originOf(original).timeMillis ?: copy?.let { originOf(it).timeMillis } ?: System.currentTimeMillis()

/** The fine sharpening at the very end. A photo from elsewhere was sharpened already by whatever made it. */
internal fun Settings.sharpenFor(foreign: Boolean) = if (foreign) 0f else number(Keys.SHARPEN)

/** Pictures such as screenshots have no notes, but Android knows when they came. */
private fun Context.takenAsListed(uri: Uri): Long? = runCatching {
    contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { t -> t > 0 } else null }
}.getOrNull()
