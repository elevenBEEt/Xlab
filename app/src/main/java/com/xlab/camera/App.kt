package com.xlab.camera

import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.util.Log
import com.xlab.camera.save.LookStore
import com.xlab.camera.save.SaveService
import com.xlab.camera.save.SettingsStore
import com.xlab.camera.save.hideOldFiles
import com.xlab.core.NativeImage
import com.xlab.core.diag.appendTrimmed
import com.xlab.core.job.ProcessingQueue
import java.io.File
import java.time.LocalDateTime
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow

/** A log kept on the phone, so problems can be shared from a device we cannot see. */
object Diagnostics {
    private var file: File? = null

    fun init(context: Context) {
        file = File(context.filesDir, "diagnostics.log")
    }

    @Synchronized
    fun log(message: String, error: Throwable? = null) {
        Log.i("Xlab", message, error)
        val target = file ?: return
        val line = "${LocalDateTime.now()} $message" + (error?.let { "\n" + it.stackTraceToString() } ?: "")
        runCatching {
            target.writeText(appendTrimmed(if (target.exists()) target.readText() else "", line, 60_000))
        }
    }

    fun read(): String = file?.takeIf { it.exists() }?.readText().orEmpty()
}

fun Context.shareText(subject: String, text: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_SUBJECT, subject)
        .putExtra(Intent.EXTRA_TEXT, text)
    startActivity(Intent.createChooser(send, subject))
}

/** What the last-photo button shows. */
data class SavedPhoto(val uri: Uri, val thumbnail: Bitmap)

class App : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var looks: LookStore
        private set

    val pending = MutableStateFlow(0)
    val lastPhoto = MutableStateFlow<SavedPhoto?>(null)

    /** Counts up when old originals changed place, so an open photo list looks again. */
    val filesMoved = MutableStateFlow(0)

    /** Problems that happened after the shutter, shown on the camera screen. */
    val saveError = MutableStateFlow<String?>(null)

    private val queue = ProcessingQueue(
        maxPending = 3,
        onError = {
            Diagnostics.log("Saving failed", it)
            saveError.value = if (it is OutOfMemoryError) "Not enough memory to finish that photo" else "That photo was not saved: ${it.message}"
        },
        onChange = { pending.value = it },
    )

    override fun onCreate() {
        super.onCreate()
        Diagnostics.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Diagnostics.log("CRASH on ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
        NativeImage.problem?.let { Diagnostics.log("The fast image code is missing, photos will be slow", it) }
        settings = SettingsStore(this)
        looks = LookStore(this)
        thread(name = "hide old files", priority = Thread.MIN_PRIORITY) {
            runCatching { hideOldFiles() }.onFailure { Diagnostics.log("Could not hide old files", it) }.onSuccess { count ->
                if (count > 0) {
                    Diagnostics.log("Moved $count originals and test files out of the gallery")
                    filesMoved.value++
                }
            }
        }
    }

    fun enqueue(job: () -> Unit): Boolean = queue.offer(job).also { if (it) SaveService.start(this) }

    fun photoSaved(uri: Uri, picture: Bitmap, rotation: Int) {
        val side = minOf(picture.width, picture.height)
        val scale = 160f / side
        val turn = Matrix().apply {
            postScale(scale, scale)
            postRotate(rotation.toFloat())
        }
        val small = Bitmap.createBitmap(picture, (picture.width - side) / 2, (picture.height - side) / 2, side, side, turn, true)
        lastPhoto.value = SavedPhoto(uri, small)
    }
}
