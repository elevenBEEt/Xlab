package com.xlab.core.camera

/** What the camera gives beside the live picture, the best first. */
enum class Streams { YUV_AND_RAW, YUV, JPEG }

/** In which order to ask a camera that lists sizes for these. RAW alone is not enough, as a normal photo is the phone's own picture. */
fun streamsToTry(yuv: Boolean, jpeg: Boolean, raw: Boolean): List<Streams> = Streams.entries.filter {
    when (it) {
        Streams.YUV_AND_RAW -> yuv && raw
        Streams.YUV -> yuv
        Streams.JPEG -> jpeg
    }
}

/** The longest burst, 15 frames of Night, and two more for what comes right after it. */
private const val MOST_RAW = 17

/** HDR with its spare frame, and a photo in the dark. */
private const val FEWEST_RAW = 5

/** The camera may fill a tenth of the phone's memory with sensor frames. */
private const val SHARE = 10
private const val BYTES_PER_PIXEL = 2

/** How many sensor frames of so many [pixels] the camera may hold, or 0 where too few would fit. [memory] is the phone's, in bytes. */
fun rawRoom(pixels: Long, memory: Long): Int {
    if (memory <= 0) return MOST_RAW
    val room = memory / SHARE / (pixels * BYTES_PER_PIXEL)
    return if (room < FEWEST_RAW) 0 else minOf(room, MOST_RAW.toLong()).toInt()
}
