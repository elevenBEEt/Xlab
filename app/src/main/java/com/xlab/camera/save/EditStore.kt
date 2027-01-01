package com.xlab.camera.save

import android.content.Context
import android.net.Uri
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.parsePhotoEdit
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How someone left a photo in the editor. */
data class KeptEdit(val id: String, val photo: Photo, val changed: Long, /** As [PhotoEdit.toText] wrote it. */ val text: String)

/**
 * What was done to photos in the editor, kept without asking, one for each photo. The photos themselves stay as they are.
 * A change is known at once. Its file is written a moment later, one after the other, so an older one never replaces a newer one.
 */
class EditStore(context: Context, private val failed: (Throwable) -> Unit = {}) {
    private val folder = File(context.filesDir, "edits").apply { mkdirs() }
    private val state = MutableStateFlow(load())
    val edits: StateFlow<Map<Uri, KeptEdit>> = state
    private val files = Executors.newSingleThreadExecutor { Thread(it, "keep edits").apply { isDaemon = true } }

    fun of(photo: Uri): PhotoEdit? = state.value[photo]?.let { parsePhotoEdit(it.text) }

    @Synchronized fun keep(photo: Photo, edit: PhotoEdit) {
        val now = System.currentTimeMillis()
        val kept = KeptEdit(state.value[photo.uri]?.id ?: freeId(now), photo, now, edit.toText())
        state.value += photo.uri to kept
        later { File(folder, "${kept.id}.$ENDING").replaceText(kept.toLines()) }
    }

    /** Nothing is changed about this photo any more, or it is gone. */
    @Synchronized fun drop(photo: Uri) {
        val kept = state.value[photo] ?: return
        state.value -= photo
        later { File(folder, "${kept.id}.$ENDING").delete() }
    }

    /** Until all files are written. */
    internal fun settle() = files.submit {}.get(10, TimeUnit.SECONDS)

    private fun later(work: () -> Unit) = files.execute {
        runCatching(work).onFailure { Diagnostics.log("Could not keep an edit", it); failed(it) }
    }

    private fun freeId(from: Long): String {
        val used = state.value.values.map { it.id }.toSet()
        return generateSequence(from) { it + 1 }.map(Long::toString).first { it !in used }
    }

    private fun load(): Map<Uri, KeptEdit> = folder.listFiles { f -> f.extension == ENDING }.orEmpty()
        .mapNotNull { f -> runCatching { keptFrom(f.nameWithoutExtension, f.readLines()) }.onFailure { Diagnostics.log("A kept edit could not be read", it) }.getOrNull() }
        // two for one photo cannot be, but if they are, the newer one counts
        .sortedBy { it.changed }.associateBy { it.photo.uri }

    private fun KeptEdit.toLines() = listOf(
        "photo" to photo.uri.toString(), "original" to photo.original.toString(), "name" to URLEncoder.encode(photo.name, "UTF-8"),
        "foreign" to photo.foreign.toString(), "changed" to changed.toString(), "edit" to text,
    ).joinToString("\n") { (key, value) -> "$key=$value" }

    private fun keptFrom(id: String, lines: List<String>): KeptEdit {
        val values = lines.associate { it.substringBefore("=") to it.substringAfter("=", "") }
        val text = values.getValue("edit")
        checkNotNull(parsePhotoEdit(text)) { "It is not an edit" }
        val photo = Photo(Uri.parse(values.getValue("photo")), URLDecoder.decode(values.getValue("name"), "UTF-8"), Uri.parse(values.getValue("original")), values["foreign"] == "true")
        return KeptEdit(id, photo, values.getValue("changed").toLong(), text)
    }

    private companion object { const val ENDING = "edit" }
}
