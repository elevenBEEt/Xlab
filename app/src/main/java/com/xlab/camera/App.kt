package com.xlab.camera

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import com.xlab.core.diag.appendTrimmed
import java.io.File
import java.time.LocalDateTime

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

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.init(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            Diagnostics.log("CRASH on ${thread.name}", error)
            previous?.uncaughtException(thread, error)
        }
    }
}
