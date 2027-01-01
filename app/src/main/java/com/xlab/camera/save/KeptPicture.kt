package com.xlab.camera.save

import android.graphics.Bitmap
import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.EDIT_TABLE
import com.xlab.core.edit.Films
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Worked
import com.xlab.core.edit.bakeEdit
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.look.Correction

/** As large as the editor shows a photo. */
private const val SHOWN = 1800

// each needs the memory of a whole photo on the screen
private val oneAtATime = Any()

/** What a kept edit looks like. The editor leaves its picture behind. Where that is missing, it is drawn from the original and kept. */
internal fun App.pictureOf(kept: KeptEdit, correction: Correction, longSide: Int): Bitmap? = runCatching {
    edits.picture(kept, longSide) ?: synchronized(oneAtATime) {
        edits.picture(kept, longSide) ?: parsePhotoEdit(kept.text)?.let { drawn(kept.photo, it, correction) }?.also { edits.paint(kept, it) }
    }
}.onFailure { Diagnostics.log("Could not show a kept edit", it) }.getOrNull()

/** The same photo before anything was done to it. Its cut stays, or the eye would compare two different pictures. */
internal fun App.untouchedOf(kept: KeptEdit, correction: Correction): Bitmap? = runCatching {
    parsePhotoEdit(kept.text)?.let { synchronized(oneAtATime) { drawn(kept.photo, PhotoEdit(neutral = it.neutral, cut = it.cut), correction) } }
}.onFailure { Diagnostics.log("Could not show an original", it) }.getOrNull()

private fun App.drawn(photo: Photo, edit: PhotoEdit, correction: Correction): Bitmap {
    val original = checkNotNull(photo.original) { "It has no original" }
    val all = looks.looks.value
    val film = all.find { it.id == edit.film }
    val table = bakeEdit(edit, Films(if (edit.neutral) all.find { it.id == "neutral" } else null, film, correction, looks::table), EDIT_TABLE)
    val taken = if (photo.foreign) dateOf(original, photo.uri.takeIf { it != original }) else timeOf(photo.name) ?: 0
    return showEdited(Worked(loadOriginal(original, SHOWN)).of(edit), film, table, edit, taken)
}
