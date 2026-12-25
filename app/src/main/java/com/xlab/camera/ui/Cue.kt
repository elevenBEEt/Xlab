package com.xlab.camera.ui

import android.media.MediaActionSound
import android.os.Build
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** What a photo tells someone who cannot see the screen, each with a sound and a vibration of its own. */
enum class Cue(val sound: Int) {
    /** One more second of the timer is over. */
    COUNT(MediaActionSound.FOCUS_COMPLETE),

    /** Hold still from now on. */
    START(MediaActionSound.START_VIDEO_RECORDING),

    /** Every frame is in, so moving does no harm anymore. The rest happens without the camera. */
    DONE(MediaActionSound.SHUTTER_CLICK),
    FAILED(MediaActionSound.STOP_VIDEO_RECORDING),
}

/** Null where a vibration would only disturb. */
fun Cue.vibration(): Int? = when (this) {
    Cue.COUNT -> null
    Cue.START -> HapticFeedbackConstants.LONG_PRESS
    Cue.DONE -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS
    Cue.FAILED -> if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.REJECT else HapticFeedbackConstants.LONG_PRESS
}

/** Runs [take], which has to return as soon as the last frame is in, and says when it starts and how it ended. */
suspend fun signalled(cue: (Cue) -> Unit, take: suspend () -> Unit) {
    cue(Cue.START)
    try {
        take()
    } catch (e: Throwable) {
        // whoever left the camera wants to hear nothing more, but no answer in time is a failure
        if (e !is CancellationException || e is TimeoutCancellationException) cue(Cue.FAILED)
        throw e
    }
    cue(Cue.DONE)
}
