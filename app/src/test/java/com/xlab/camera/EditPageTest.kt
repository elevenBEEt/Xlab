package com.xlab.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.editOf
import com.xlab.camera.save.jpegOf
import com.xlab.camera.save.photos
import com.xlab.camera.save.saveJpeg
import com.xlab.camera.ui.CameraModel
import com.xlab.camera.ui.PhotosPage
import com.xlab.camera.ui.XlabTheme
import com.xlab.core.look.Correction
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import com.xlab.camera.save.bitmapOf
import com.xlab.camera.save.showCloseUp
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.render.Part
import com.xlab.core.render.turned
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import com.xlab.camera.save.saveAgain
import com.xlab.core.edit.Join
import com.xlab.core.edit.Mask
import com.xlab.core.edit.Patch
import com.xlab.core.edit.PatchKind
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.edit.Spot
import com.xlab.core.edit.Stroke
import com.xlab.core.edit.textWithin
import com.xlab.core.edit.thinned
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** The editor with real files behind it: open, change, save, and change the copy again. */
@RunWith(RobolectricTestRunner::class)
class EditPageTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    @Before fun library() {
        Thread.getAllStackTraces().keys.filter { it.name == "hide old files" }.forEach { it.join() }
        Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
    }

    /** Blue above, brown below. */
    private fun shoot(kind: String, note: String = "Normal", film: Look? = null, w: Int = 240, h: Int = 320) {
        val picture = PackedImage(w, h, IntArray(w * h) { if (it / w < h / 2) PackedImage.pack(0.25f, 0.42f, 0.75f) else PackedImage.pack(0.42f, 0.3f, 0.2f) })
        val file = jpegOf(picture, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, w, h), 0f, 1, 97)
        val meta = ShotMeta(1_700_000_000_000, 0, note = note, kind = kind)
        val saved = if (film == null) file else jpegOf(picture, bakeLook(film, Correction(), app.looks.table(film)), Look("x", "X"), Frame(0, 0, w, h), 0f, 1, 97)
        app.saveJpeg(saved, meta)
        app.saveJpeg(file, meta.copy(note = "Original"), original = true)
    }

    private fun colorOf(photo: Uri, y: Float): List<Int> = app.contentResolver.openInputStream(photo)!!.use { BitmapFactory.decodeStream(it) }.let { b: Bitmap ->
        b.getPixel(b.width / 2, (b.height * y).toInt()).let { listOf(it shr 16 and 255, it shr 8 and 255, it and 255) }
    }

    private fun open(): CameraModel {
        val model = CameraModel(app)
        rule.setContent { XlabTheme { val looks by model.looks.collectAsState(); val settings by model.settings.collectAsState(); PhotosPage(model, settings, looks) {} } }
        waitFor("Edit")
        edit()
        return model
    }

    private fun waitFor(text: String) = rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun edit() {
        rule.onNodeWithText("Edit").performClick()
        rule.waitUntil(20_000) { runCatching { rule.onNodeWithContentDescription("The photo as it will be saved").assertIsDisplayed() }.isSuccess }
    }

    /** The tools are a row that can be scrolled, and some of their names are also inside of a tool. */
    private fun tool(name: String) = rule.onNode(androidx.compose.ui.test.hasText(name) and androidx.compose.ui.test.SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Tab)).performScrollTo()

    private fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }

    private fun save(expect: Int) {
        rule.onNodeWithText("Save copy").performClick()
        rule.waitUntil(20_000) { app.photos().size == expect && rule.onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aCopyIsSavedAsShownAndCanBeChangedAgain() {
        shoot("Photo")
        val first = app.photos().single()
        open()
        tool("Light").performClick()
        slide("Exposure", 1f)
        save(2)
        val copy = app.photos().first { it.uri != first.uri }
        assertEquals(1f, app.editOf(copy.uri)!!.adjust.exposure, 0f)
        assertTrue(copy.name, copy.name.endsWith("_Photo_Edited.jpg"))
        val before = colorOf(first.uri, 0.8f)
        val after = colorOf(copy.uri, 0.8f)
        assertTrue("$before $after", after[1] > before[1] * 1.25f)

        // the copy opens with what was changed about it
        edit()
        tool("Light").performClick()
        rule.onNodeWithText("+1.00").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        slide("Exposure", 0f)
        save(3)
        val back = app.photos().first { it.uri != first.uri && it.uri != copy.uri }
        colorOf(back.uri, 0.8f).zip(before).forEach { (a, b) -> assertEquals("$before", b.toFloat(), a.toFloat(), 2f) }
    }

    @Test fun shadowsAreSavedAsShown() {
        shoot("Photo")
        val first = app.photos().single()
        open()
        tool("Light").performClick()
        slide("Shadows", 1f)
        val before = colorOf(first.uri, 0.8f)
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun shown() = photo.captureToImage().asAndroidBitmap().let { b -> b.getPixel(b.width / 2, (b.height * 0.75f).toInt()).let { listOf(it shr 16 and 255, it shr 8 and 255, it and 255) } }
        rule.waitUntil(20_000) { shown()[1] > before[1] * 1.2f }
        val seen = shown()
        save(2)
        val saved = colorOf(app.photos().first { it.uri != first.uri }.uri, 0.75f)
        saved.zip(seen).forEach { (a, b) -> assertEquals("saved $saved, shown $seen, before $before", b.toFloat(), a.toFloat(), 3f) }
    }

    /** What someone sees close up has to be what is saved, with every pixel, its sharpening, grain, cut and border. */
    @Test fun aCloseUpHasThePixelsThatAreSaved() {
        val w = 400
        val h = 300
        val original = PackedImage(w, h, IntArray(w * h) { i -> (0.3f + 0.4f * ((i % w / 5 + i / w / 7) % 2)).let { PackedImage.pack(it, it * 0.8f, 0.5f) } })
        val film = app.looks.looks.value.first { it.grain > 0f }
        for (cut in listOf(Edit(), Edit(quarter = 1, zoom = 1.4f, x = 0.4f), Edit(angle = 4f))) for (border in listOf("none", "white")) {
            val e = PhotoEdit(film.id, cut = cut, extras = Extras(border = border, date = true))
            val table = bakeLook(film, Correction(), app.looks.table(film))
            val whole = turned(original, cut.quarter, cut.angle)
            val saved = bitmapOf(whole, table, e.finish(film), cut.frame(whole.width, whole.height), 0.25f, 77, e.extras, 77L)
            val close = showCloseUp(original, film, table, e, 77L, 0.25f, Part(0.3f, 0.4f, 0.8f, 1f))!!
            val left = Math.round(close.part.left * saved.width)
            val top = Math.round(close.part.top * saved.height)
            for (y in 0 until close.bitmap.height step 3) for (x in 0 until close.bitmap.width step 3) assertEquals("$cut $border at $x $y", saved.getPixel(left + x, top + y), close.bitmap.getPixel(x, y))
        }
    }

    @Test fun lookingCloserAndSavingWorkTogether() {
        shoot("Photo")
        open()
        tool("Light").performClick()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun closer() = photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Look closer" || it.label == "Show all of it" }
        rule.runOnIdle { closer().action() }
        rule.waitUntil(5_000) { closer().label == "Show all of it" }
        slide("Exposure", 0.5f)
        rule.waitForIdle()
        save(2)
        assertEquals(1, app.photos().count { it.name.endsWith("_Edited.jpg") })
    }

    @Test fun aPresetOfMyOwnShowsItsShadowsInItsTile() {
        shoot("Photo")
        val before = colorOf(app.photos().single().uri, 0.8f)
        open()
        tool("Light").performClick()
        slide("Shadows", 1f)
        tool("Presets").performClick()
        rule.onNodeWithText("+ Save").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Soft")
        rule.onNodeWithText("Save").performClick()
        // brown is below in this photo, and in the picture above the name
        fun tile() = rule.onNodeWithText("Soft").captureToImage().asAndroidBitmap().let { b -> b.getPixel(b.width / 2, (50 * rule.density.density).toInt()).let { listOf(it shr 16 and 255, it shr 8 and 255, it and 255) } }
        rule.waitUntil(20_000) { tile().let { it[0] > it[2] } }
        assertTrue("${tile()} $before", tile()[1] > before[1] * 1.2f)
    }

    @Test fun nothingIsLostWithoutAQuestion() {
        shoot("Photo")
        open()
        tool("Color").performClick()
        slide("Warmth", 0.5f)
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Leave without saving?").assertIsDisplayed()
        rule.onNodeWithText("Keep editing").performClick()
        rule.onNodeWithText("+50").assertIsDisplayed()
        // nothing changed any more, so there is nothing to ask
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Edit").assertIsDisplayed()
        assertEquals(1, app.photos().size)
    }

    @Test fun aTouchFindsTheColorAtThatPlaceOfThePhoto() {
        shoot("HDR")
        open()
        tool("Mixer").performClick()
        for ((y, name) in listOf(0.2f to "Blue", 0.8f to "Orange")) {
            rule.onNodeWithContentDescription("The photo as it will be saved").performTouchInput { click(Offset(width * 0.5f, height * y)) }
            rule.waitUntil(20_000) { runCatching { rule.onNodeWithContentDescription(name).assertIsSelected() }.isSuccess }
        }
    }

    @Test fun aPhotoXlabDevelopedStartsAsItWasSavedAndNotAsItsPlainOriginal() {
        shoot("HDR")
        val first = app.photos().single()
        open()
        save(2)
        val copy = app.photos().first { it.uri != first.uri }
        val neutral = app.looks.looks.value.first { it.id == "neutral" }
        for (y in listOf(0.2f, 0.8f)) {
            val p = colorOf(first.original!!, y).map { it / 255f }.toFloatArray()
            bakeLook(neutral, Correction(), null).sample(p[0], p[1], p[2], p)
            colorOf(copy.uri, y).forEachIndexed { c, v -> assertEquals("$y $c", p[c] * 255, v.toFloat(), 2.5f) }
        }
    }

    @Test fun photosFromBeforeTheChoiceOfKindsKeepTheLookTheyWereSavedWith() {
        val velvia = app.looks.looks.value.first { it.id == "velvia" }
        shoot("Photo", velvia.fullName, velvia)
        val first = app.photos().single()
        open()
        rule.onNodeWithText("Velvia").assertIsSelected()
        save(2)
        val copy = app.photos().first { it.uri != first.uri }
        for (y in listOf(0.2f, 0.8f)) colorOf(first.uri, y).zip(colorOf(copy.uri, y)).forEach { (a, b) -> assertEquals("$y", a.toFloat(), b.toFloat(), 4f) }
    }

    @Test fun anOlderPhotoWithoutFilmStartsFromNeutralAndSoDoItsCopies() {
        val neutral = app.looks.looks.value.first { it.id == "neutral" }
        shoot("Photo", "Neutral", neutral)
        val first = app.photos().single()
        open()
        save(2)
        val copy = app.photos().first { it.uri != first.uri }
        // the name of the copy no longer tells what it came from
        edit()
        save(3)
        val again = app.photos().first { it.uri != first.uri && it.uri != copy.uri }
        for (y in listOf(0.2f, 0.8f)) for (made in listOf(copy, again)) {
            colorOf(first.uri, y).zip(colorOf(made.uri, y)).forEach { (a, b) -> assertEquals("${made.name} $y", a.toFloat(), b.toFloat(), 2.5f) }
        }
    }

    @Test fun comparingKeepsTheCut() {
        shoot("Photo")
        open()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun shape() = photo.fetchSemanticsNode().size.let { it.width / it.height.toFloat() }
        tool("Crop").performClick()
        rule.onNodeWithText("1:1").performClick()
        rule.waitUntil(20_000) { shape() > 0.98f }
        tool("Light").performClick()
        slide("Exposure", 2f)
        rule.runOnUiThread { photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first().action() }
        rule.waitUntil(20_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1f, shape(), 0.02f)
    }

    /** The small copy that follows a finger is a little wider or narrower than the clear one, which must not end the touch. */
    @Test fun cuttingByHandGoesAsFarAsTheFingers() {
        shoot("Photo", w = 1530, h = 2040)
        open()
        rule.onNodeWithText("Crop").performScrollTo().performClick()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun settle() { repeat(4) { Thread.sleep(60); rule.waitForIdle() } }
        fun touch(what: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) { photo.performTouchInput(what); settle() }
        val size = photo.fetchSemanticsNode().size
        touch { down(0, center - Offset(100f, 0f)); down(1, center + Offset(100f, 0f)) }
        repeat(10) { touch { updatePointerBy(0, Offset(-10f, 0f)); updatePointerBy(1, Offset(10f, 0f)); move() } }
        touch { up(0); up(1) }
        touch { down(center) }
        repeat(6) { touch { moveBy(Offset(0f, size.height * 0.05f)) } }
        touch { up() }
        save(2)
        val cut = app.photos().firstNotNullOf { app.editOf(it.uri) }.cut
        assertEquals("$cut", 2f, cut.zoom, 0.05f)
        assertEquals("$cut", 0.35f, cut.y, 0.02f)
    }

    /** Close up it has to be every pixel of the original, sharpened as the saved photo is. */
    @Test fun aCloseUpOnThePageIsAsFineAndSharpAsTheOriginal() {
        // squares of 3 x 5 pixels, too fine for the smaller copy
        val w = 2448
        val h = 3264
        val fine = PackedImage(w, h, IntArray(w * h) { i -> (if ((i % w / 3 + i / w / 5) % 2 == 0) 0.4f else 0.6f).let { PackedImage.pack(it, it, it) } })
        val file = jpegOf(fine, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, w, h), 0f, 1, 97)
        val meta = ShotMeta(1_700_000_000_000, 0, note = "Normal", kind = "Photo")
        app.saveJpeg(file, meta)
        app.saveJpeg(file, meta.copy(note = "Original"), original = true)
        val model = open()
        model.set(com.xlab.core.settings.Keys.SHARPEN, "0.0")
        tool("Light").performClick()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        rule.runOnIdle { photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Look closer" }.action() }
        // the pixels of a square in the middle, away from the words on the photo
        fun contrast(): Double = photo.captureToImage().asAndroidBitmap().let { b ->
            val v = List(3600) { b.getPixel(b.width / 2 - 30 + it % 60, b.height / 2 - 30 + it / 60) and 255 }
            v.average().let { m -> kotlin.math.sqrt(v.sumOf { (it - m) * (it - m) } / v.size) }
        }
        var plain = 0.0
        rule.waitUntil(30_000) { Thread.sleep(50); plain = contrast(); plain > 15 }
        model.set(com.xlab.core.settings.Keys.SHARPEN, "1.0")
        rule.waitUntil(30_000) { Thread.sleep(50); contrast() > plain * 1.15 }
        // a photo that is being finished gets the memory, and the smaller copy stands in
        val sharp = contrast()
        app.pending.value = 1
        rule.waitUntil(30_000) { Thread.sleep(50); contrast() < sharp * 0.85 }
        app.pending.value = 0
        rule.waitUntil(30_000) { Thread.sleep(50); contrast() > sharp * 0.95 }
    }

    @Test fun savingWaitsForAPhotoThatIsBeingFinished() {
        shoot("Photo")
        open()
        app.pending.value = 1
        rule.onNodeWithText("Save copy").performClick()
        repeat(20) { Thread.sleep(50); rule.waitForIdle() }
        assertEquals(1, app.photos().size)
        app.pending.value = 0
        rule.waitUntil(20_000) { app.photos().size == 2 }
    }

    /** A border makes the photo another shape, and comparing takes it away while the finger is still down. */
    @Test fun comparingEndsWithTheFingerAlsoWithABorder() {
        shoot("Photo")
        open()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun shape() = photo.fetchSemanticsNode().size.let { it.width / it.height.toFloat() }
        val plain = shape()
        rule.onNodeWithText("Extras").performScrollTo().performClick()
        rule.onNodeWithText("White").performScrollTo().performClick()
        rule.waitUntil(20_000) { kotlin.math.abs(shape() - plain) > 0.005f }
        photo.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitUntil(20_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isNotEmpty() }
        repeat(4) { Thread.sleep(60); rule.waitForIdle() }
        photo.performTouchInput { up() }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isEmpty() }
    }

    private fun line(vararg at: Pair<Float, Float>, size: Float = 0.08f, erase: Boolean = false) = Stroke(at.map { Spot(it.first, it.second) }, size, erase = erase)

    /** One of everything, so nothing can be on the screen and missing in the file. */
    private val everything = PhotoEdit(
        "", 1f,
        com.xlab.core.edit.Adjust(
            exposure = 0.3f, highlights = -0.4f, shadows = 0.5f, texture = 0.4f, clarity = 0.3f, haze = 0.2f, vignette = -0.5f, sharpness = 0.6f, noise = 0.3f, colorNoise = 0.4f,
            regions = com.xlab.core.edit.Regions(darks = -0.3f), grading = com.xlab.core.edit.Grading(shadows = com.xlab.core.edit.Shade(220f, 0.4f)),
        ),
        Edit(angle = 2f, vertical = 0.2f, zoom = 1.1f),
        patches = listOf(Patch(PatchKind.HEAL, line(0.3f to 0.7f), 0.2f, 0.05f), Patch(PatchKind.REMOVE, line(0.7f to 0.3f, size = 0.03f))),
        masks = listOf(
            Mask("Below", listOf(Piece(PieceKind.LINEAR, listOf(0.5f, 1f, 0.5f, 0.5f)), Piece(PieceKind.BRUSH, strokes = listOf(line(0.2f to 0.8f, 0.4f to 0.8f)), join = Join.SUBTRACT)), com.xlab.core.edit.Adjust(exposure = 0.8f, saturation = -0.5f)),
            Mask("Sky", listOf(Piece(PieceKind.COLOR, listOf(0.2f, 0.25f, 0.42f, 0.75f))), com.xlab.core.edit.Adjust(temperature = 0.4f, clarity = 0.4f)),
        ),
        blur = com.xlab.core.edit.Blur(0.4f, sharp = listOf(line(0.5f to 0.5f))),
    )

    @Test fun whatIsSavedIsWhatTheScreenShowedWithEveryTool() {
        val w = 640
        val h = 480
        fun original() = PackedImage(w, h, IntArray(w * h) { i -> val x = i % w; val y = i / w; (0.25f + 0.3f * ((x / 9 + y / 13) % 2) + 0.1f * x / w).let { if (y < h / 2) PackedImage.pack(0.25f, 0.42f + 0.1f * it, 0.75f) else PackedImage.pack(it, it * 0.8f, 0.4f) } })
        val table = com.xlab.core.edit.bakeEdit(everything, com.xlab.core.edit.Films(null, null))
        val source = original()
        val fillings = com.xlab.core.edit.Fillings(original())
        val once = com.xlab.core.edit.workedOnce(original(), everything, fillings)
        for (lean in listOf(false, true)) {
            val seen = com.xlab.core.edit.Worked(source, fillings, lean).of(everything)
            assertTrue("lean $lean", seen.data.contentEquals(once.data))
        }
        // the photo itself was only read
        assertTrue(source.data.contentEquals(original().data))
        val whole = com.xlab.camera.save.showEdited(once, null, table, everything, 77L)
        val close = showCloseUp(once, null, table, everything, 77L, 0f, Part(0.2f, 0.3f, 0.8f, 0.9f))!!
        val left = Math.round(close.part.left * whole.width)
        val top = Math.round(close.part.top * whole.height)
        for (y in 0 until close.bitmap.height step 3) for (x in 0 until close.bitmap.width step 3) assertEquals("$x $y", whole.getPixel(left + x, top + y), close.bitmap.getPixel(x, y))
    }

    @Test fun everyChangeIsStillThereWhenTheCopyOpens() {
        shoot("Photo")
        val first = app.photos().single { !it.name.contains("Edited") }
        // a name in other letters, with those that separate the notes
        val e = everything.copy(masks = everything.masks + Mask("\u0633\u0645\u0627\u0621 | a;b=c,d:e", everything.masks[0].pieces))
        val settings = com.xlab.core.settings.Settings()
        val copy = app.saveAgain(first.uri, null, com.xlab.core.edit.bakeEdit(e, com.xlab.core.edit.Films(null, null)), settings, e)
        val back = app.editOf(copy)!!
        assertEquals(e.toText(), back.toText())
        assertEquals(e.masks.map { it.name }, back.masks.map { it.name })
    }

    /** Told while painting, and not first when it is saved. */
    @Test fun moreStrokesThanAPhotoHoldsAreToldAtOnce() {
        shoot("Photo")
        val e = PhotoEdit(masks = listOf(Mask("m", listOf(Piece(PieceKind.BRUSH, strokes = List(2_500) { Stroke(listOf(Spot(0.1f, 0.2f), Spot(0.3f, 0.4f)), 0.03f) })))))
        assertEquals(null, e.textWithin(com.xlab.camera.save.MOST_NOTES))
        app.copied.value = e to setOf(com.xlab.core.edit.Share.MASKS)
        open()
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Paste settings").performClick()
        waitFor("Too many brush strokes to save. Undo the last ones.")
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Too many brush strokes to save. Undo the last ones.").fetchSemanticsNodes().isEmpty() }
        app.copied.value = null
    }

    /** Someone who paints a lot must find all of it again. */
    @Test fun aPhotoWithVeryManyStrokesKeepsThemAll() {
        shoot("Photo")
        val first = app.photos().single()
        val strokes = List(220) { k -> Stroke(List(120) { Spot(0.1f + it * 0.006f, 0.1f + k * 0.003f + 0.02f * kotlin.math.sin(it * 0.3f)) }, 0.03f).thinned() }
        val e = PhotoEdit(masks = listOf(Mask("m", listOf(Piece(PieceKind.BRUSH, strokes = strokes)), com.xlab.core.edit.Adjust(exposure = 1f))), adjust = com.xlab.core.edit.Adjust(contrast = 0.2f))
        assertTrue("${e.toText().length}", e.toText().length > com.xlab.camera.save.MOST_NOTES)
        val copy = app.saveAgain(first.uri, null, com.xlab.core.edit.bakeEdit(e, com.xlab.core.edit.Films(null, null)), com.xlab.core.settings.Settings(), e)
        val back = app.editOf(copy)!!
        assertEquals(0.2f, back.adjust.contrast, 0f)
        assertEquals(220, back.masks.single().pieces.single().strokes.size)
        for ((a, b) in strokes.zip(back.masks[0].pieces[0].strokes)) {
            assertEquals(a.points.first().x, b.points.first().x, 0.001f)
            assertEquals(a.points.last().x, b.points.last().x, 0.001f)
        }
    }
}
