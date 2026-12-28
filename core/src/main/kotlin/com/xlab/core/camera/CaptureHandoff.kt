package com.xlab.core.camera

/**
 * Takes every frame a reader already has. A Camera2 callback can stand for more than one image; leaving the rest
 * occupies reader slots and the next burst then drops frames.
 */
fun <T> drainAvailable(take: () -> T?, onEach: (T) -> Unit) {
    while (true) onEach(take() ?: return)
}

/**
 * Timestamps that have a result and every requested image. Anything incomplete is left out, as after a lost buffer.
 */
fun keptTimes(resultTimes: Collection<Long?>, yuvTimes: Collection<Long>?, rawTimes: Collection<Long>?): List<Long> {
    val yuv = yuvTimes?.toSet()
    val raw = rawTimes?.toSet()
    return resultTimes.filterNotNull().filter { t -> (yuv == null || t in yuv) && (raw == null || t in raw) }.sorted()
}

/** As many RAW frames of a burst are copied at most. Each copy takes about 25 MB of the app's own memory. */
private const val COPIED = 6

/**
 * The frames of a burst, ready to be put together. A few are copied by [copy], which gives the camera its room back for the next photo.
 * Of a long burst, like Night, the copies could be more than the app may use, so [read] takes them where the camera left them, and
 * they have to stay open until the last one is read.
 */
fun <H, F> handedOver(held: List<H>, copy: (H) -> F, read: (H) -> F): List<F> = held.map(if (held.size <= COPIED) copy else read)
