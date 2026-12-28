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
