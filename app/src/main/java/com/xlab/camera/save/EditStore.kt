package com.xlab.camera.save

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.save.shotOf
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** How someone left a photo in the editor. */
data class KeptEdit(val id: String, val photo: Photo, val changed: Long, /** As [PhotoEdit.toText] wrote it. */ val text: String, /** The [changed] of which there is a picture, or 0. */ val drawn: Long = 0)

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
        val before = state.value[photo.uri]
        // never the same time twice, as the picture is known by it
        val now = maxOf(System.currentTimeMillis(), (before?.changed ?: 0) + 1)
        val kept = KeptEdit(before?.id ?: freeId(now), photo, now, edit.toText(), before?.drawn ?: 0)
        state.value += photo.uri to kept
        write(kept)
    }

    private fun write(kept: KeptEdit) = later { File(folder, "${kept.id}.$ENDING").replaceText(kept.toLines()) }

    /**
     * Finds the photo of each edit again by its name. Android can give an address to another photo when it makes its list anew, and that one
     * must not open with an edit that is not its own. An edit without its photo stays, and can go on while the original is there.
     */
    @Synchronized fun match(photos: List<Photo>, originals: Map<String, Uri>) {
        val named = photos.associateBy { it.name }
        val addresses = photos.map { it.uri }.toSet()
        move({ if (named[it.name]?.uri == it.uri) 0 else 1 }) { kept, _ ->
            val was = kept.photo
            // a photo from elsewhere is not among these
            if (was.inGallery()) return@move if (was.uri in addresses) kept.nowhere() else was
            val original = if (was.foreign) was.original else shotOf(was.name)?.let(originals::get) ?: Uri.parse("gone:${kept.id}")
            val found = named[was.name]?.uri ?: if (was.uri in addresses) kept.nowhere().uri else was.uri
            was.copy(uri = found, original = original)
        }
    }

    /**
     * The same for photos from elsewhere, named by [gallery] with the time they were taken and where they lie. Only both together tell one from
     * another: cameras begin again with 1, and photos taken quickly have the same time. One that was renamed, moved or cut in its place is known
     * by its address and one of the two. Those of which nothing is known stay as they are, as not all may be seen.
     */
    @Synchronized fun matchGallery(photos: List<Photo>) {
        fun place(p: Photo) = p.name.substringAfter(" ")
        fun time(p: Photo) = p.name.substringBefore(" ")
        val named = photos.groupBy { it.name }
        val addressed = photos.associateBy { it.uri }
        move({ if (addressed[it.uri]?.name == it.name) 0 else if (it.name in named) 1 else 2 }) { kept, taken ->
            val was = kept.photo
            val there = addressed[was.uri]
            when {
                // Xlab's own are not among these
                !was.inGallery() -> if (there == null) was else was.copy(uri = kept.nowhere().uri)
                there?.name == was.name || was.name.isEmpty() -> was
                else -> named[was.name]?.find { it.uri !in taken } ?: when {
                    there == null -> was
                    time(there) == time(was) || place(there) == place(was) -> there
                    else -> kept.nowhere()
                }
            }
        }
    }

    /** One of Xlab's own can have the same for both too, when it has neither its address nor its original any more. */
    private fun Photo.inGallery() = foreign && uri == original

    /** Gives each edit the photo that was [found] for it, the surest first: a lower [turn]. Two at one address would be one edit less. */
    private fun move(turn: (Photo) -> Int, found: (KeptEdit, taken: Set<Uri>) -> Photo) {
        val all = LinkedHashMap<Uri, KeptEdit>()
        for (kept in state.value.values.sortedBy { turn(it.photo) }) {
            val now = found(kept, all.keys).let { if (it.uri in all) kept.nowhere() else it }
            all[now.uri] = if (now == kept.photo) kept else kept.copy(photo = now).also(::write)
        }
        state.value = all
    }

    /** The photo of an edit that has none any more. It keeps its name, to be found by it. */
    private fun KeptEdit.nowhere(): Photo = Uri.parse("gone:$id").let { photo.copy(uri = it, original = if (photo.original == photo.uri) it else photo.original) }

    /** Nothing is changed about this photo any more, or it is gone. */
    @Synchronized fun drop(photo: Uri) {
        val kept = state.value[photo] ?: return
        state.value -= photo
        later {
            File(folder, "${kept.id}.$ENDING").delete()
            pictures(kept.id).forEach { it.delete() }
        }
    }

    // until its file is there
    @Volatile private var fresh: Pair<File, Bitmap>? = null

    private fun fileOf(kept: KeptEdit) = File(folder, "${kept.id}-${kept.changed}.jpg")
    private fun pictures(id: String) = folder.listFiles { f -> f.name.startsWith("$id-") }.orEmpty()

    /** Keeps what [kept] looks like, unless it was changed again. Only the newest picture of a photo stays. */
    fun paint(kept: KeptEdit, picture: Bitmap) {
        val file = fileOf(kept)
        fresh = file to picture
        files.execute {
            runCatching {
                if (state.value[kept.photo.uri]?.changed != kept.changed) return@runCatching
                val part = File(folder, "${kept.id}-part")
                part.outputStream().use { check(picture.compress(Bitmap.CompressFormat.JPEG, 90, it)) { "It could not be written" } }
                check(part.renameTo(file)) { "It could not be renamed" }
                pictures(kept.id).forEach { if (it != file) it.delete() }
                synchronized(this) { state.value[kept.photo.uri]?.let { if (it.id == kept.id) state.value += kept.photo.uri to it.copy(drawn = kept.changed) } }
            }.onFailure { Diagnostics.log("Could not keep the picture of an edit", it) }
            if (fresh?.first == file) fresh = null
        }
    }

    /** What [kept] looks like, at most [longSide] long. Null if it was not drawn since the last change. */
    fun picture(kept: KeptEdit, longSide: Int): Bitmap? {
        val file = fileOf(kept)
        fresh?.let { (of, picture) -> if (of == file) return picture }
        if (!file.exists()) return null
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            val scale = longSide.toFloat() / maxOf(info.size.width, info.size.height)
            if (scale < 1f) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
        }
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
        val changed = values.getValue("changed").toLong()
        return KeptEdit(id, photo, changed, text, pictures(id).mapNotNull { it.nameWithoutExtension.substringAfter("-").toLongOrNull() }.maxOrNull() ?: 0)
    }

    private companion object { const val ENDING = "edit" }
}
