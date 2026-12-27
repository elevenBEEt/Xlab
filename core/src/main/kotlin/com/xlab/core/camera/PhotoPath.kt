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
 * RAW slots a normal photo reserves, even in good light: the extra dark frames are kept free so a later dark shot
 * still has room. [hasRoom] for Fast 8 MP is this many slots, not [photoFrames] of the current ISO.
 */
fun photoRawSlots(): Int = PHOTO_FRAMES + DARK_FRAMES

/**
 * Whether the next still would fire the flash. [mode] is the setting (`off`, `auto`, `on`). [flashRequired] is true
 * when the camera's last auto-exposure state asked for flash.
 */
fun wantsFlash(mode: String, flashRequired: Boolean): Boolean =
    mode == "on" || mode == "auto" && flashRequired

/**
 * Why Photo uses the camera chip's own 8 MP picture, or null when a full sensor burst is taken.
 * Heat is never a reason: it only slows the work, see [heatFor].
 *
 * The reasons are checked in this order, and the first that applies is the one told:
 * Fast chosen in the settings, low memory, no room for sensor frames, flash, nothing measured yet.
 */
fun fastPhotoWhy(
    detail: String,
    lowMemory: Boolean,
    hasRaw: Boolean,
    hasRoom: Boolean,
    wantsFlash: Boolean,
    measured: Boolean,
): String? = when {
    detail == "fast" -> "chosen in the settings"
    lowMemory -> "the phone is low on memory"
    !hasRaw || !hasRoom -> "no room for sensor frames"
    wantsFlash -> "flash"
    !measured -> "nothing measured yet"
    else -> null
}
