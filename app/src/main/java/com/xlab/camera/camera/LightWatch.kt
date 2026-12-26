package com.xlab.camera.camera

import com.xlab.core.camera.settled
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The [light] each picture was measured at, and whether it had [settled] by the end. */
class LightSeen(val light: List<Double>, val settled: Boolean)

/** Watches the live [pictures] until their brightness stays the same and the camera is [calm], for [limitMs] at most. */
suspend fun watchLight(pictures: Flow<*>, limitMs: Long, light: () -> Double?, calm: () -> Boolean): LightSeen {
    val seen = ArrayList<Double>()
    val done = withTimeoutOrNull(limitMs) {
        pictures.first {
            light()?.let(seen::add)
            settled(seen) && calm()
        }
        true
    }
    return LightSeen(seen, done != null)
}
