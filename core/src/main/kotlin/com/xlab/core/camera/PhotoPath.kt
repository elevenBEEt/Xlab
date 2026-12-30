package com.xlab.core.camera

/** Frames of a normal photo in good light. */
const val PHOTO_FRAMES = 3

/** Extra frames when the metered ISO is [DARK_ISO] or higher. */
const val DARK_FRAMES = 2

/** From this ISO a normal photo takes [DARK_FRAMES] more frames, so the dark stays clean. */
const val DARK_ISO = 800

/**
 * Sensor frames for a normal photo: [PHOTO_FRAMES], or [DARK_FRAMES] more from ISO [DARK_ISO].
 * Heat never changes this count.
 */
fun photoFrames(iso: Int): Int = PHOTO_FRAMES + if (iso >= DARK_ISO) DARK_FRAMES else 0

/**
 * Whether the next still would fire the flash. [mode] is the setting (`off`, `auto`, `on`). [flashRequired] is true
 * when the camera's last auto-exposure state asked for flash.
 */
fun wantsFlash(mode: String, flashRequired: Boolean): Boolean =
    mode == "on" || mode == "auto" && flashRequired

/**
 * Whether [mode] saves the camera chip's own picture with no film on it: a normal photo (`photo`) and `raw`. HDR, Night
 * and Manual are developed by Xlab from sensor frames.
 */
fun keepsThePhonesPicture(mode: String): Boolean = mode == "photo" || mode == "raw"
