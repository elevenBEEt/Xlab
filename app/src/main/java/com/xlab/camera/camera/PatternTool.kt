package com.xlab.camera.camera

import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.core.night.DarkSum
import com.xlab.core.night.SensorPattern
import com.xlab.core.night.Shot
import com.xlab.core.night.checkDark
import com.xlab.core.night.patternFrom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val AT_ONCE = 16
private const val DARK_NS = 50_000_000L

/** Measures with the lens covered what every pixel of this phone's sensor reads too high or too low. */
class PatternTool(private val app: App, private val camera: CameraController) {
    suspend fun measure(progress: (String) -> Unit) = withContext(Dispatchers.Default) {
        check(camera.lens === camera.catalog.usual) { "Only the main camera can be measured" }
        val start = System.nanoTime()
        // both halves are taken in turn, so that a sensor that gets warmer meanwhile does so in both
        val order = listOf(0, 1, 2, 0, 1, 2, 0, 1, 2, 0, 1, 2)
        var sums: List<DarkSum>? = null
        var black = FloatArray(4)
        order.forEachIndexed { step, which ->
            progress("Keep the lens covered: ${100 * step / order.size} %")
            val iso = if (which == 2) SensorPattern.SECOND_ISO else SensorPattern.ISO
            // where there is less room, the same number of frames takes more bursts
            List(AT_ONCE) { Shot(DARK_NS, iso) }.chunked(camera.fitting(AT_ONCE)).forEach { shots ->
                camera.captureBurst(shots).use { shot ->
                    check(shot.raw.isNotEmpty()) { "The camera gave no frames" }
                    val frames = shot.raw.map { ImageRaw(it.image) }
                    val all = sums ?: List(3) { DarkSum(frames[0].width, frames[0].height) }.also { sums = it }
                    black = rawMeta(shot.lens.characteristics, shot.results[0]).black
                    frames.forEach(all[which]::add)
                    // told at once, not after half a minute
                    if (step == 0) checkDark(all[0], black)
                }
            }
        }
        progress("Working it out")
        val (a, b, low) = checkNotNull(sums)
        val found = patternFrom(a, b, low, black)
        app.pattern.set(found.pattern)
        Diagnostics.log("Sensor pattern: strength ${found.strength}, ${found.share} of the average, grows with ISO to the power of ${found.pattern.slope}, ${a.frames} + ${b.frames} + ${low.frames} frames, ${(System.nanoTime() - start) / 1_000_000} ms")
        progress("Done. The sensor was measured.")
    }
}
