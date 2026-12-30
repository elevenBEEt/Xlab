package com.xlab.camera.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.os.Build
import android.util.Size
import com.xlab.camera.App
import com.xlab.camera.BuildConfig
import com.xlab.camera.Diagnostics
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.renderBitmap
import com.xlab.camera.save.saveDng
import com.xlab.camera.save.jpegOf
import com.xlab.camera.save.saveJpeg
import com.xlab.core.NativeImage
import com.xlab.core.camera.Crop
import com.xlab.core.camera.FocusWait
import com.xlab.core.camera.Manual
import com.xlab.core.camera.keepsThePhonesPicture
import com.xlab.core.camera.meteringFor
import com.xlab.core.camera.handedOver
import com.xlab.core.camera.photoFrames
import com.xlab.core.camera.planManual
import com.xlab.core.camera.readingFor
import com.xlab.core.camera.skinOf
import com.xlab.core.camera.zoomCrop
import com.xlab.core.face.Area
import com.xlab.core.face.FaceFinder
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.night.Shot
import com.xlab.core.night.SmallPicture
import com.xlab.core.night.Stillness
import com.xlab.core.night.frameLights
import com.xlab.core.night.fullShare
import com.xlab.core.night.isDim
import com.xlab.core.night.leftOut
import com.xlab.core.night.mergeBurst
import com.xlab.core.night.nightLampOutcome
import com.xlab.core.night.nightWantsMore
import com.xlab.core.night.planBracket
import com.xlab.core.night.planBurst
import com.xlab.core.night.planNight
import com.xlab.core.night.shutterForPeople
import com.xlab.core.night.strengthIn
import com.xlab.core.raw.DevelopParams
import com.xlab.core.raw.PHOTO_TONE
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.RawSource
import com.xlab.core.raw.Spot
import com.xlab.core.raw.autoFor
import com.xlab.core.raw.develop
import com.xlab.core.raw.dimFor
import com.xlab.core.raw.measuredFor
import com.xlab.core.raw.keepWarm
import com.xlab.core.raw.warmthKept
import com.xlab.core.raw.part
import com.xlab.core.raw.smallCopy
import com.xlab.core.render.Frame
import com.xlab.core.render.Extras
import com.xlab.core.render.frameFor
import com.xlab.core.render.smallSquare
import com.xlab.core.render.yuvToPacked
import com.xlab.core.save.uprightRotation
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import kotlin.math.log2
import kotlin.math.pow
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

private val ORIGINAL_LOOK = Look("original", "Original")
private val ORIGINAL_LUT = CubeLut.identity(2)
/** No film at all: the picture as it is. */
private val NATURAL_LOOK = Look("normal", "Normal")

/** How long to look whether everything is still, at most. A photo is for the moment, Night for what can wait. */
private const val PHOTO_WAIT_MS = 250L
private const val NIGHT_WAIT_MS = 700L

/** How long Night waits for the live picture once the camera has metered. It is almost always there by then. */
private const val LAMP_WAIT_MS = 40L

/** Without any local tone nothing makes room for highlights brighter than white. */
private const val LEAST_TONE = 0.1f

/** Everything that decides how a photo turns out, fixed at the moment of the shutter press. */
data class Recipe(
    val look: Look, val lut: CubeLut, val settings: Settings, val deviceDegrees: Int, val zoom: Float = 1f,
    /** Used only by [Shooter.manual]. */
    val manual: Manual = Manual(),
    val pressedAt: Long = System.nanoTime(),
)

/** Takes a photo, then hands the slow part to the queue. */
class Shooter(private val app: App, private val camera: CameraController) {
    /** Gives a tiny copy of the next live picture while there is one. */
    @Volatile var peek: (suspend () -> SmallPicture?)? = null

    /** Last HDR spare and noise, filled only while test mode is on. */
    @Volatile var testingShot: TestingShot? = null

    private val phone = app.phone

    /** The camera chip's own picture. */
    suspend fun photo(recipe: Recipe) = phonePhoto(recipe, "photo")

    /** The sensor's own 12 MP file, with the camera chip's picture beside it so there is something to see. */
    suspend fun raw(recipe: Recipe) {
        check(camera.hasRaw.value) { "This camera gives no sensor files" }
        check(camera.hasRoomFor(1)) { "Still saving earlier photos" }
        phonePhoto(recipe, "raw")
    }

    /** What the camera measured, and where. They belong together: a tap ends by itself, maybe before the frames are taken. */
    private class Reading(val result: CaptureResult, val spot: Spot?, val before: Shot?, val locked: Boolean, val face: Area?, val faceFocus: String?, val wait: FocusWait?, val tap: String?, asRead: Boolean) {
        private val ns = checkNotNull(result.get(CaptureResult.SENSOR_EXPOSURE_TIME)) { "The camera gave no exposure reading" }
        private val sensitivity = checkNotNull(result.get(CaptureResult.SENSOR_SENSITIVITY)) { "The camera gave no ISO reading" } * (result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100

        /** What the photo is planned by. [asRead] keeps it as bright as the live picture, which is what counts when something is set by hand. */
        val shot = Shot(ns, sensitivity).let { if (asRead) it else readingFor(it, before) }
        val exposureNs get() = shot.exposureNs
        val iso get() = shot.iso
    }

    private suspend fun meter(asRead: Boolean = false) =
        camera.metered().let { Reading(it, camera.spot, camera.readingBefore, camera.isLocked, camera.liveFace(it), camera.faceFocus, camera.focusWait, camera.tapFacts(it), asRead) }

    /** What passed between pressing the button and the first frame. Looking whether everything holds still is told of by itself. */
    private fun waited(recipe: Recipe, focus: FocusWait?, facts: MutableMap<String, Any?>) {
        facts["from the button to the first frame"] = "${camera.firstFrameAt?.let { (it - recipe.pressedAt) / 1_000_000 } ?: "?"} ms"
        facts["waited for the focus"] = focus
        Diagnostics.log("The first frame came ${facts["from the button to the first frame"]} after the button, focus: $focus")
    }

    private suspend fun ordinary(recipe: Recipe, kind: String, facts: MutableMap<String, Any?>) {
        val m = meter()
        // in the dark two more frames are needed to stay clean
        val frames = photoFrames(m.iso)
        bracket(recipe, m, frames, 2f, PHOTO_TONE, kind, facts)
    }

    /** As a normal photo, but with whatever the person set by hand. */
    suspend fun manual(recipe: Recipe) {
        val m = recipe.manual
        val facts = linkedMapOf<String, Any?>("phone" to phone.read().facts, "set by hand" to m)
        if (!m.fixesBrightness) return ordinary(recipe, "Manual", facts)
        val r = meter(asRead = true)
        val plan = planManual(m, r.exposureNs, r.iso, camera.limits)
        burst(recipe, r, plan, 1.0, PHOTO_TONE, "Manual", facts, chosen = plan.maxBy { it.light })
    }

    private suspend fun phonePhoto(recipe: Recipe, mode: String) {
        check(keepsThePhonesPicture(mode))
        val s = recipe.settings
        val withRaw = mode == "raw"
        // heat is no reason to change anything, here or in any other mode: it only slows the work down, see Heat.kt
        val facts = linkedMapOf<String, Any?>("phone" to phone.read().facts, "asked for" to if (withRaw) "RAW and normal" else "normal")
        if (recipe.zoom > 1f) facts["zoom"] = "${recipe.zoom}, by the camera"
        val natural = recipe.copy(look = NATURAL_LOOK, lut = ORIGINAL_LUT)
        val shot = camera.capturePhoto(withRaw, s.text(Keys.PHONE_SHARPEN), s.text(Keys.PHONE_NOISE))
        waited(recipe, camera.focusWait, facts)
        val meta = describe(shot.results.first(), natural, "Photo")
        enqueue(shot) {
            // copying and describing the sensor frame can fail too, and must not cost the photo beside it
            val rawProblem = if (!withRaw) null else runCatching {
                val frame = checkNotNull(shot.raw.firstOrNull()) { "The camera gave no sensor frame" }.copiedRaw()
                app.saveDng(meta.copy(note = "RAW").name, frame, rawMeta(camera.characteristics, shot.results.first()), meta)
            }.exceptionOrNull()
            val yuv = shot.yuv.first().copiedYuv()
            shot.close()
            val start = System.nanoTime()
            val packed = yuvToPacked(yuv.width, yuv.height, yuv.y, yuv.yStride, yuv.u, yuv.v, yuv.uvStride, yuv.uvStep)
            facts["work"] = "${packed.width}x${packed.height}, colors ${since(start)} ms"
            Diagnostics.log("Photo: ${facts["work"]}, asked for ${facts["asked for"]}")
            finish(packed, meta, natural, facts) { withDetails(natural, shot, null, facts) }
            tell(rawProblem)
        }
    }

    /** A RAW problem must never cost the photo itself, so it is returned and told later. */
    private fun saveRaw(frame: RawSource, raw: RawMeta, meta: ShotMeta) =
        runCatching { app.saveDng(meta.copy(note = "RAW").name, frame, raw, meta) }.exceptionOrNull()

    private fun tell(rawProblem: Throwable?) {
        if (rawProblem == null) return
        Diagnostics.log("RAW was not saved", rawProblem)
        app.saveError.value = "The photo was saved, but not its RAW file"
    }

    suspend fun hdr(recipe: Recipe) {
        val s = recipe.settings
        val condition = phone.read()
        val frames = s.number(Keys.HDR_FRAMES).toInt()
        bracket(recipe, meter(), frames, 2.5f, s.number(Keys.HDR_STRENGTH), "HDR", linkedMapOf("phone" to condition.facts), spare = if (camera.hasRoomFor(frames + 1)) 2f else 0f)
    }

    suspend fun night(recipe: Recipe) = coroutineScope {
        val s = recipe.settings
        val condition = phone.read()
        // looked at while the camera meters, so it costs no time of its own
        val look = peek
        val looking = look != null && s.on(Keys.NIGHT_LAMP)
        val small = if (looking) async { look() } else null
        val r = meter()
        val picture = small?.let { withTimeoutOrNull(LAMP_WAIT_MS) { it.await() } }
        small?.cancel()
        val limits = camera.limits
        val frames = s.number(Keys.NIGHT_FRAMES).toInt()
        val facts = linkedMapOf<String, Any?>("phone" to condition.facts)
        // before looking whether everything holds still, which only counts right before the frames
        camera.lookFar(r.shot.light, r.face)?.let { facts["looked far away"] = it }
        val chosen = s.text(Keys.NIGHT_EXPOSURE).toLongOrNull()
        val plain = if (chosen != null) planBurst(r.exposureNs, r.iso, limits.minIso, limits.maxIso, chosen * 1_000_000L, frames, minOf(15, frames * 3 / 2))
        else planNight(r.exposureNs, r.iso, limits, frames, if (nightWantsMore(r.shot.light)) holdsStill(NIGHT_WAIT_MS, facts) else Stillness(null, null))
        val brighter = 2.0.pow(s.number(Keys.NIGHT_BRIGHTNESS).toDouble())
        val (plan, lampFact) = nightLampOutcome(looking, picture, plain, r.shot.light, brighter, limits.minIso, limits.minNs)
        facts["lamp in view"] = lampFact
        burst(recipe, r, List(plan.frames) { Shot(plan.exposureNs, plan.iso) }, brighter, 0.6f * s.number(Keys.HDR_STRENGTH), "Night", facts)
    }

    private suspend fun holdsStill(waitMs: Long, facts: MutableMap<String, Any?>): Stillness {
        val start = System.nanoTime()
        val look = peek
        val looks = ArrayList<String>()
        fun tell(s: Stillness) { looks += "${since(start)} ms: ${s.shake} rad/s, ${s.moved} pixels/s" }
        return (if (look == null) Stillness(null, null) else withGyroscope(app) { shake -> stillness(waitMs, shake, ::tell, look) }).also {
            facts["held still"] = "${if (it.propped) "propped up" else if (it.still) "yes" else "no"}, shake ${it.shake} rad/s, fastest movement ${it.moved} pixels/s, looked for ${since(start)} ms"
            facts["each look"] = looks.joinToString("; ").ifEmpty { "none in time" }
        }
    }

    private suspend fun bracket(recipe: Recipe, metered: Reading, frames: Int, stops: Float, localTone: Float, kind: String, facts: MutableMap<String, Any?>, spare: Float = 0f) {
        val l = camera.limits
        val forPeople = metered.face?.let { shutterForPeople(metered.shot.light, l.maxIso) }
        if (forPeople != null) facts["shutter for people"] = "at most $forPeople ns"
        // only where a longer shutter would help, so other photos start at once
        val still = forPeople == null && isDim(metered.shot.light) && holdsStill(PHOTO_WAIT_MS, facts).still
        val plan = planBracket(metered.exposureNs, metered.iso, l.minIso, l.maxIso, l.minNs, frames, stops, spare = spare, still = still, longest = forPeople)
        burst(recipe, metered, plan, 1.0, localTone, kind, facts, hasSpare = plan.size > frames)
    }

    /**
     * @param chosen the exposure set by hand, which the photo has to be exactly as bright as
     * @param hasSpare whether the plan starts with a frame that is only used when the short one after it is not dark enough
     */
    private suspend fun burst(
        recipe: Recipe, metered: Reading, plan: List<Shot>, brighter: Double, localTone: Float, kind: String, facts: MutableMap<String, Any?>, chosen: Shot? = null, hasSpare: Boolean = false,
    ) {
        val pressed = System.nanoTime()
        val now = metered.shot
        val before = metered.before
        val tapped = metered.spot
        val locked = metered.locked
        val live = metered.face
        facts["the camera's own face"] = if (!camera.knowsFaces) "it cannot look for faces" else live?.let { "%.2f %.2f to %.2f %.2f".format(java.util.Locale.ROOT, it.left, it.top, it.right, it.bottom) } ?: "none"
        metered.faceFocus?.let { facts["focus corrected"] = it }
        val correction = camera.characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        val slider = (metered.result.get(CaptureResult.CONTROL_AE_EXPOSURE_COMPENSATION) ?: 0) * correction
        val asked = slider + log2(brighter).toFloat()
        val all = camera.captureBurst(plan)
        waited(recipe, metered.wait, facts)
        val testing = recipe.settings.on(Keys.TEST_MODE)
        val (shot, counted) = if (hasSpare) withoutSpare(all, facts, testing) else all to 1f
        if (testing && !hasSpare) testingShot = TestingShot(ShortFrame.NONE)
        facts["measured"] = "${metered.exposureNs} ns, ISO ${metered.iso}"
        metered.tap?.let { facts["last tap"] = it }
        facts["plan"] = plan.groupingBy { it }.eachCount().entries.joinToString(" + ") { (s, n) -> "$n of ${s.exposureNs} ns ISO ${s.iso}" }
        facts["taking the frames"] = "${since(pressed)} ms"
        shot.raw.firstOrNull()?.image?.let { facts["the camera's own pace"] = rawPace(camera.characteristics, Size(it.width, it.height)) }
        // what the camera really did, which is not always what it was asked
        val taken = shot.results.mapIndexed { i, r -> Shot(r.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: plan[minOf(i, plan.lastIndex)].exposureNs, r.get(CaptureResult.SENSOR_SENSITIVITY) ?: plan[minOf(i, plan.lastIndex)].iso) }
        val darkest = taken.indices.minBy { taken[it].light }
        val main = taken.indices.maxBy { taken[it].light }
        Diagnostics.log("$kind: ${facts["plan"]}, taking the frames took ${facts["taking the frames"]}, ${facts["phone"]}")
        val meta = describe(shot.results[main], recipe, kind)
        val s = recipe.settings
        enqueue(shot) {
            val start = System.nanoTime()
            val metas = shot.results.map { rawMeta(camera.characteristics, it) }
            // copies are closed right away, the others once the last one is read
            val frames = handedOver(shot.raw, copy = { it.copiedRaw() }, read = { ImageRaw(it.image) })
            val whole = Crop(0, 0, frames[0].width, frames[0].height)
            // the phone may have cut these frames itself, although it is asked not to
            val cut = if (cutByThePhone(shot.results[main])) whole else zoomCrop(whole.width, whole.height, recipe.zoom)
            facts["zoom"] = "${recipe.zoom}, ${cut.width}x${cut.height} of ${whole.width}x${whole.height}${if (locked) ", locked" else ""}"
            // a white balance chosen by hand is meant as it is
            val byItself = shot.results[main].get(CaptureResult.CONTROL_AWB_MODE) == CaptureResult.CONTROL_AWB_MODE_AUTO
            val white = metas[main].wbGains.let { if (s.on(Keys.WARM) && byItself) keepWarm(it) else it }
            if (!white.contentEquals(metas[main].wbGains)) facts["warmth kept"] = "red %.2f, blue %.2f".format(java.util.Locale.ROOT, white[0], white[3])
            val raw = metas[main].copy(metas[main].shading?.part(cut, whole.width, whole.height), metas[darkest].noiseS, metas[darkest].noiseO, white)
            if (s.on(Keys.TEST_MODE)) testingShot = (testingShot ?: TestingShot()).copy(noiseS = raw.noiseS, noiseO = raw.noiseO, iso = taken[darkest].iso)
            val lights = frameLights(taken) { metas[it].noiseS to metas[it].noiseO }.takeIf { l -> l.any { it.ratio > 1.02f } }
            // looked for while the frames are put together, so it takes no extra time
            val seeing = if (s.on(Keys.FACES) && chosen == null) faceIn(frames[main].part(cut), raw, meta.rotation) else null
            var face: Pair<Area?, Long>? = null
            val pattern = if (s.on(Keys.PATTERN)) app.pattern.get()?.takeIf { it.width == whole.width && it.height == whole.height }?.part(cut) else null
            val expected = pattern?.amount(taken[main].iso) ?: 0
            val seen = if (pattern == null || expected == 0) null else
                runCatching { strengthIn(frames[main].part(cut), pattern, metas[main]) }.onFailure { Diagnostics.log("The sensor pattern could not be looked for", it) }.getOrNull()
            val amounts = pattern?.amounts(taken.map { it.iso }, taken[main].iso, seen)
            facts["sensor pattern"] = if (!s.on(Keys.PATTERN)) "switched off" else if (pattern == null) "not measured" else if (expected == 0) "too light to matter" else
                "${seen ?: "nothing"} seen, ${expected / 256f} expected at this ISO, ${if (amounts == null) "left in" else "taken out"}"
            val merged = try {
                mergeBurst(frames.map { it.part(cut) }, raw, light = lights, pattern = pattern.takeIf { amounts != null }, amounts = amounts)
            } finally {
                // it reads a frame too, so the frames may only be given back once it is done
                // in the dark, or against the light, the camera sees faces that Xlab misses
                face = seeing?.get()?.let { (found, ms) -> (found ?: live?.let(::skinOf)) to ms }
            }
            val between = System.nanoTime()
            val merging = steps()
            shot.close()
            val (light, spot) = meteringFor(now, before, tapped, face?.first)
            val auto = autoFor(light.exposureNs, light.iso, slider)
            val dim = dimFor(light.exposureNs, light.iso, slider)
            // the phone brightens its own pictures after the sensor; RAW needs the same help
            val gain = ((chosen ?: light).light / taken[darkest].light * brighter).toFloat().coerceIn(0.5f, 32f)
            // not part of the time that developing takes, and a problem with it must never cost the photo
            val test = if (s.on(Keys.TEST_MODE) && kind != "Photo") runCatching { smallCopy(merged, raw) }.onFailure { Diagnostics.log("No small copy for the test file", it) }.getOrNull() else null
            val developing = System.nanoTime()
            val picture = develop(merged, raw, DevelopParams(gain, maxOf(localTone, LEAST_TONE), s.number(Keys.DENOISE), s.number(Keys.RAW_CONTRAST), auto, asked, spot, fixed = chosen != null, face = face?.first, dim = dim, measured = measuredFor(light.exposureNs, light.iso) * brighter.toFloat(), rotation = meta.rotation, counted = counted, warm = warmthKept(metas[main].wbGains, white), forShade = log2(brighter).toFloat()))
            merged.releaseDirect(keepPixels = false)
            facts["work"] = "${shot.raw.size} frames, merge ${(between - start) / 1_000_000} ms$merging, develop ${since(developing)} ms${steps()}, average kept ${merged.frames}, gain $gain, own exposure $auto, dim $dim, asked $asked stops, tapped ${tapped?.let { "%.2f %.2f".format(java.util.Locale.ROOT, it.x, it.y) } ?: "nowhere"}${if (tapped != null && spot == null) ", on the face, so lit as measured before: ${light.exposureNs} ns, ISO ${light.iso}" else ""}"
            if (face != null) facts["face"] = (face.first?.let { "%.2f %.2f to %.2f %.2f".format(java.util.Locale.ROOT, it.left, it.top, it.right, it.bottom) } ?: "none") + ", ${face.second} ms"
            Diagnostics.log("$kind: ${facts["work"]}, face ${facts["face"]}")
            finish(picture, meta, recipe, facts) { withDetails(recipe, shot, raw, facts) }
            // a problem with the test file must never look like a problem with the photo
            if (test != null) runCatching { app.saveDng(meta.copy(note = "TEST").name, test.first, test.second, meta, test = true) }
                .onFailure { Diagnostics.log("The test file was not saved", it) }
        }
    }

    /** Looks for a face in the background and tells how long it took. The photo never depends on it. */
    private fun faceIn(frame: RawSource, raw: RawMeta, rotation: Int): Future<Pair<Area?, Long>> = FutureTask {
        val start = System.nanoTime()
        val found = runCatching { FaceFinder.skinIn(frame, raw, rotation) }.onFailure { Diagnostics.log("Looking for a face failed", it) }.getOrNull()
        found to since(start)
    }.also { Thread(it, "faces").start() }

    /**
     * Of the two dark frames only the one that is needed stays, so the spare costs neither work nor heat. Also tells how much light the
     * one that stays got, compared with the short one, see [DevelopParams.counted].
     */
    private fun withoutSpare(all: Captured, facts: MutableMap<String, Any?>, testing: Boolean): Pair<Captured, Float> {
        val lights = all.results.map { (it.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0).toDouble() * (it.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0) }
        val seen = sortedMapOf<Int, Float>()
        val drop = leftOut(lights) { i -> fullShare(ImageRaw(all.raw[i].image), rawMeta(camera.characteristics, all.results[i])).also { seen[i] = it } }
        facts["too bright for the sensor"] = if (drop == null) "a frame got lost" else
            seen.entries.joinToString { (i, share) -> "%.2f %% of the frame with %.0f %% light%s".format(java.util.Locale.ROOT, share * 100, 100 * lights[i] / lights.max(), if (i == drop) ", left out" else "") }
        if (testing) testingShot = TestingShot(shortFrameOf(drop, lights))
        if (drop == null) return all to 1f
        all.raw[drop].close()
        fun <T> List<T>.rest() = filterIndexed { i, _ -> i != drop }
        return Captured(all.results.rest(), all.yuv, all.raw.rest()) to minOf(1.0, lights.rest().min() / lights[drop]).toFloat()
    }

    private fun cutByThePhone(r: CaptureResult): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val shown = r.get(CaptureResult.SCALER_RAW_CROP_REGION) ?: return false
        val all = camera.characteristics.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE) ?: return false
        return shown.width() < 0.95f * all.width()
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

    private fun steps() = if (NativeImage.available) " (${NativeImage.timing()})" else ""

    /** Applies the look and saves. [details] adds the test record, once everything it tells about has happened. */
    private fun finish(picture: PackedImage, meta: ShotMeta, recipe: Recipe, facts: MutableMap<String, Any?>, details: ShotMeta.() -> ShotMeta) {
        val s = recipe.settings
        val seed = meta.timeMillis.toInt()
        val start = System.nanoTime()
        val frame = frameFor(picture.width, picture.height, s.text(Keys.ASPECT))
        // glow, leak, border and date are added when a photo is edited, never by the camera
        val extras = Extras(glow = 0f)
        val file = jpegOf(picture, recipe.lut, recipe.look, frame, s.number(Keys.SHARPEN), seed, s.number(Keys.QUALITY).toInt(), extras, meta.timeMillis, meta.rotation)
        (recipe.look.glow * extras.glow).let { if (it > 0f) facts["film glow"] = it }
        facts["look and JPEG"] = "${since(start)} ms"
        // the original is another JPEG of the same developed picture, so it can be written while the finished file is saved
        val original = if (!s.on(Keys.KEEP_ORIGINAL)) null else FutureTask {
            val whole = frameFor(picture.width, picture.height, "4:3")
            jpegOf(picture, ORIGINAL_LUT, ORIGINAL_LOOK, whole, 0f, seed, 97)
        }.also { Thread(it, "original").start() }
        val written = System.nanoTime()
        val uri = app.saveJpeg(file, meta.details())
        val small = smallSquare(picture, 160)
        app.photoSaved(uri, renderBitmap(small, recipe.lut, recipe.look.copy(grain = 0f, vignette = 0f), Frame(0, 0, small.width, small.height), 0f, seed), meta.rotation)
        Diagnostics.log("Finished: look and JPEG ${facts["look and JPEG"]}, saving ${since(written)} ms, ${file.size shr 10} KB")
        if (original == null) return
        val again = System.nanoTime()
        app.saveJpeg(original.get(), meta.copy(note = "Original").details(), original = true)
        Diagnostics.log("The original took ${since(again)} ms")
    }

    private fun ShotMeta.withDetails(recipe: Recipe, shot: Captured, raw: RawMeta?, facts: Map<String, Any?>): ShotMeta {
        if (!recipe.settings.on(Keys.TEST_MODE)) return this
        return runCatching { copy(details = testInfo(BuildConfig.VERSION_NAME, kind, note, recipe.settings, shot.results, raw, facts)) }
            .onFailure { Diagnostics.log("No test details for this photo", it) }.getOrDefault(this)
    }

    private fun since(start: Long) = (System.nanoTime() - start) / 1_000_000

    private fun describe(r: CaptureResult, recipe: Recipe, kind: String) = ShotMeta(
        timeMillis = System.currentTimeMillis(),
        rotation = uprightRotation(camera.sensorOrientation, recipe.deviceDegrees),
        exposureNs = r.get(CaptureResult.SENSOR_EXPOSURE_TIME),
        iso = r.get(CaptureResult.SENSOR_SENSITIVITY),
        aperture = r.get(CaptureResult.LENS_APERTURE),
        focalLength = r.get(CaptureResult.LENS_FOCAL_LENGTH),
        note = recipe.look.fullName,
        kind = kind,
    )
}
