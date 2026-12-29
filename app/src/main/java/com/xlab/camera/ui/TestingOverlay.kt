package com.xlab.camera.ui

import com.xlab.camera.camera.ShortFrame
import com.xlab.camera.camera.TestingShot
import com.xlab.core.face.Area
import com.xlab.core.raw.noiseFor
import com.xlab.core.render.sensorToView
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.transform

/** What the testing overlay draws. Built only while [Keys.TEST_MODE] is on. */
data class TestingHud(
    val faces: List<Area>,
    val short: ShortFrame,
    val iso: Int?,
    val noiseS: Float?,
    val noiseO: Float?,
)

/**
 * Overlay data for the live picture, or null when test mode is off. Callers must not gather faces, noise or the last
 * shot when this would return null: that is the whole cost of the overlay.
 */
fun testingHud(
    settings: Settings,
    faces: List<Area>,
    sensorOrientation: Int,
    zoom: Float,
    shot: TestingShot?,
    liveIso: Int?,
    claimedS: Float = 0f,
    claimedO: Float = 0f,
): TestingHud? {
    if (!settings.on(Keys.TEST_MODE)) return null
    val iso = shot?.iso ?: liveIso
    val noise = when {
        shot?.noiseS != null && shot.noiseO != null -> shot.noiseS to shot.noiseO
        iso != null -> noiseFor(iso, claimedS, claimedO)
        else -> null
    }
    return TestingHud(
        faces = faces.map { faceOnView(it, sensorOrientation, zoom) },
        short = shot?.short ?: ShortFrame.NONE,
        iso = iso,
        noiseS = noise?.first,
        noiseO = noise?.second,
    )
}

/** The newest one a few times a second. Nobody reads faster, and working it out for every live picture would only make heat. */
fun <T> Flow<T>.calmly(): Flow<T> = conflate().transform {
    emit(it)
    delay(300)
}

/** A sensor face, 0..1, onto the upright preview, including the current zoom around the middle. */
fun faceOnView(face: Area, sensorOrientation: Int, zoom: Float): Area {
    val corners = listOf(
        sensorToView(face.left, face.top, sensorOrientation),
        sensorToView(face.right, face.top, sensorOrientation),
        sensorToView(face.left, face.bottom, sensorOrientation),
        sensorToView(face.right, face.bottom, sensorOrientation),
    )
    fun zoomed(v: Float) = ((v - 0.5f) * zoom + 0.5f)
    val xs = corners.map { zoomed(it.first) }
    val ys = corners.map { zoomed(it.second) }
    return Area(xs.min(), ys.min(), xs.max(), ys.max())
}

fun testingLines(hud: TestingHud): List<String> = listOf(
    "faces ${hud.faces.size}",
    "short ${shortWord(hud.short)}",
    noiseLine(hud.iso, hud.noiseS, hud.noiseO),
)

fun shortWord(short: ShortFrame): String = when (short) {
    ShortFrame.NONE -> "—"
    ShortFrame.KEPT -> "kept"
    ShortFrame.REPLACED -> "replaced"
    ShortFrame.LOST -> "lost"
}

fun noiseLine(iso: Int?, noiseS: Float?, noiseO: Float?): String {
    if (iso == null && noiseS == null && noiseO == null) return "noise —"
    val isoText = iso?.let { "ISO $it" } ?: "ISO —"
    val s = noiseS?.let { String.format(Locale.US, "%.4g", it) } ?: "—"
    val o = noiseO?.let { String.format(Locale.US, "%.4g", it) } ?: "—"
    return "noise $s $o  $isoText"
}
