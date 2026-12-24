package com.xlab.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import com.xlab.camera.App
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.ORIGINALS
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.renderBitmap
import com.xlab.camera.save.saveDng
import com.xlab.camera.save.saveJpeg
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.night.clippedFraction
import com.xlab.core.night.mergeBurst
import com.xlab.core.night.planBurst
import com.xlab.core.night.planHdrBurst
import com.xlab.core.raw.DevelopParams
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.develop
import com.xlab.core.render.frameFor
import com.xlab.core.render.yuvToPacked
import com.xlab.core.save.uprightRotation
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import kotlin.math.pow

/** Everything that decides how a photo turns out, fixed at the moment of the shutter press. */
data class Recipe(val look: Look, val lut: CubeLut, val settings: Settings, val deviceDegrees: Int)

/** Takes a photo, then hands the slow part to the queue. */
class Shooter(private val app: App, private val camera: CameraController) {

    suspend fun photo(recipe: Recipe) {
        val s = recipe.settings
        val shot = camera.capturePhoto(s.on(Keys.SAVE_RAW), s.text(Keys.PHONE_SHARPEN), s.text(Keys.PHONE_NOISE))
        val meta = describe(shot.results.first(), recipe)
        enqueue(shot) {
            // a RAW problem must never cost the photo itself
            val rawProblem = shot.raw.firstOrNull()?.let { held ->
                runCatching { app.saveDng(meta.name, ImageRaw(held.image), rawMeta(camera.characteristics, shot.results.first()), meta) }.exceptionOrNull()
            }
            val image = shot.yuv.first().image
            val (y, u, v) = image.planes
            val start = System.nanoTime()
            val packed = yuvToPacked(image.width, image.height, y.buffer, y.rowStride, u.buffer, v.buffer, u.rowStride, u.pixelStride)
            shot.close()
            Diagnostics.log("Photo: ${packed.width}x${packed.height}, colors ${since(start)} ms")
            finish(packed, meta, recipe)
            if (rawProblem != null) {
                Diagnostics.log("RAW was not saved", rawProblem)
                app.saveError.value = "The photo was saved, but not its RAW file"
            }
        }
    }

    suspend fun hdr(recipe: Recipe) {
        val s = recipe.settings
        val c = camera.characteristics
        val iso = isoRange()
        val plan = camera.captureMeteringRaw().use { m ->
            val r = m.results.first()
            val white = (r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toFloat()
            val clipped = clippedFraction(ImageRaw(m.raw.first().image), white)
            // the phone brightens its own pictures after the sensor; RAW needs the same help
            planHdrBurst(exposureOf(r), isoOf(r), clipped, iso.first, iso.second, s.number(Keys.HDR_FRAMES).toInt())
                .also { Diagnostics.log("HDR $it, clipped $clipped") }
        }
        val b = plan.burst
        burst(recipe, b.exposureNs, b.iso, b.frames, plan.gain, s.number(Keys.HDR_STRENGTH), "HDR")
    }

    suspend fun night(recipe: Recipe) {
        val s = recipe.settings
        val r = checkNotNull(camera.lastResult) { "Wait for the picture to settle" }
        val iso = isoRange()
        val frames = s.number(Keys.NIGHT_FRAMES).toInt()
        val metered = exposureOf(r).toDouble() * isoOf(r)
        val plan = planBurst(exposureOf(r), isoOf(r), iso.first, iso.second, s.number(Keys.NIGHT_EXPOSURE).toLong() * 1_000_000L, frames, minOf(15, frames * 3 / 2))
        val gain = metered / (plan.exposureNs.toDouble() * plan.iso) * 2.0.pow(s.number(Keys.NIGHT_BRIGHTNESS).toDouble())
        Diagnostics.log("Night $plan, gain $gain")
        burst(recipe, plan.exposureNs, plan.iso, plan.frames, gain.toFloat().coerceIn(0.5f, 8f), 0.6f * s.number(Keys.HDR_STRENGTH), "Night")
    }

    private suspend fun burst(recipe: Recipe, exposureNs: Long, iso: Int, frames: Int, gain: Float, localTone: Float, kind: String) {
        val pressed = System.nanoTime()
        val shot = camera.captureBurst(exposureNs, iso, frames)
        Diagnostics.log("$kind: taking the frames took ${since(pressed)} ms")
        val first = shot.results.first()
        val meta = describe(first, recipe)
        val s = recipe.settings
        enqueue(shot) {
            val start = System.nanoTime()
            val raw = rawMeta(camera.characteristics, first)
            val merged = mergeBurst(shot.raw.map { ImageRaw(it.image) }, raw)
            shot.close()
            val between = System.nanoTime()
            val picture = develop(merged, raw, DevelopParams(gain, localTone, s.number(Keys.DENOISE), s.number(Keys.RAW_CONTRAST)))
            val end = System.nanoTime()
            Diagnostics.log("$kind: ${shot.raw.size} frames, merge ${(between - start) / 1_000_000} ms, develop ${(end - between) / 1_000_000} ms, average kept ${merged.frames}")
            finish(picture, meta, recipe)
        }
    }

    private fun enqueue(shot: Captured, job: () -> Unit) {
        val accepted = app.enqueue {
            try {
                job()
            } finally {
                shot.close()
            }
        }
        if (!accepted) {
            shot.close()
            error("Still saving earlier photos")
        }
    }

    private fun finish(picture: PackedImage, meta: ShotMeta, recipe: Recipe) {
        val s = recipe.settings
        val quality = s.number(Keys.QUALITY).toInt()
        val seed = meta.timeMillis.toInt()
        val start = System.nanoTime()
        val frame = frameFor(picture.width, picture.height, s.text(Keys.ASPECT))
        val bitmap = renderBitmap(picture, recipe.lut, recipe.look, frame, s.number(Keys.SHARPEN), seed)
        val drawn = System.nanoTime()
        try {
            app.photoSaved(app.saveJpeg(bitmap, meta, quality), bitmap, meta.rotation)
            Diagnostics.log("Finished: look ${(drawn - start) / 1_000_000} ms, saving ${since(drawn)} ms")
        } finally {
            bitmap.recycle()
        }
        if (s.on(Keys.KEEP_ORIGINAL)) {
            val whole = frameFor(picture.width, picture.height, "4:3")
            val plain = renderBitmap(picture, CubeLut.identity(2), Look("original", "Original"), whole, 0f, seed)
            try {
                app.saveJpeg(plain, meta.copy(note = "Original"), 97, ORIGINALS)
            } finally {
                plain.recycle()
            }
        }
    }

    private fun since(start: Long) = (System.nanoTime() - start) / 1_000_000

    private fun describe(r: CaptureResult, recipe: Recipe) = ShotMeta(
        timeMillis = System.currentTimeMillis(),
        rotation = uprightRotation(camera.sensorOrientation, recipe.deviceDegrees),
        exposureNs = r.get(CaptureResult.SENSOR_EXPOSURE_TIME),
        iso = r.get(CaptureResult.SENSOR_SENSITIVITY),
        aperture = r.get(CaptureResult.LENS_APERTURE),
        focalLength = r.get(CaptureResult.LENS_FOCAL_LENGTH),
        note = recipe.look.fullName,
    )

    private fun exposureOf(r: CaptureResult) = checkNotNull(r.get(CaptureResult.SENSOR_EXPOSURE_TIME)) { "The camera gave no exposure reading" }

    private fun isoOf(r: CaptureResult): Int {
        val boost = r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
        return checkNotNull(r.get(CaptureResult.SENSOR_SENSITIVITY)) { "The camera gave no ISO reading" } * boost / 100
    }

    private fun isoRange(): Pair<Int, Int> =
        camera.characteristics.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { it.lower to it.upper } ?: (100 to 3200)
}
