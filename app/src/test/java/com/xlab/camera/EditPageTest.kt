package com.xlab.camera

import androidx.compose.ui.test.onAllNodesWithContentDescription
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
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.saveAgain
import com.xlab.camera.save.dateOf
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.editOf
import com.xlab.camera.save.pictureOf
import com.xlab.camera.save.jpegOf
import com.xlab.camera.save.photos
import com.xlab.camera.save.saveJpeg
import com.xlab.camera.ui.CameraModel
import com.xlab.camera.ui.PhotosPage
import com.xlab.camera.ui.correction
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
import androidx.compose.ui.test.onRoot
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
        media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        // the timer of the editor waits for frames to be drawn, and here they are only for a picture
        app.settings.set(com.xlab.core.settings.Keys.TEST_MODE, "false")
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

    private fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }

    private fun save(expect: Int) {
        rule.onNodeWithContentDescription("Save copy").performClick()
        rule.waitUntil(20_000) { app.photos().size == expect && rule.onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() && rule.onAllNodesWithContentDescription("Close the editor").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun aCopyIsSavedAsShownAndCanBeChangedAgain() {
        shoot("Photo")
        val first = app.photos().single()
        open()
        rule.openTool("Light")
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
        rule.openTool("Light")
        rule.onNodeWithText("+1.00").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").assertDoesNotExist()
        slide("Exposure", 0f)
        save(3)
        val back = app.photos().first { it.uri != first.uri && it.uri != copy.uri }
        colorOf(back.uri, 0.8f).zip(before).forEach { (a, b) -> assertEquals("$before", b.toFloat(), a.toFloat(), 2f) }
    }

    /** In Test mode a drag leaves one entry in the log, with every step it took. Without it there is none. */
    @Test fun testModeSaysHowFastTheEditorFollows() {
        shoot("Photo")
        fun entries(): List<String> {
            // written beside the screen
            Thread.getAllStackTraces().keys.filter { it.name == "editor speed" }.forEach { it.join() }
            return Diagnostics.readSpeeds()
        }
        fun pull() {
            rule.onNodeWithContentDescription("Exposure").performTouchInput {
                down(center)
            }
            // here nothing is drawn but for a picture, and without one the timer would wait for ever
            rule.mainClock.autoAdvance = false
            fun frame() { rule.mainClock.advanceTimeByFrame(); Thread.sleep(10); rule.onRoot().captureToImage().asAndroidBitmap().recycle() }
            repeat(12) { rule.onNodeWithContentDescription("Exposure").performTouchInput { moveBy(androidx.compose.ui.geometry.Offset(width * 0.02f, 0f)) }; frame() }
            repeat(40) { frame() }
            rule.onNodeWithContentDescription("Exposure").performTouchInput { up() }
            repeat(40) { frame() }
            rule.mainClock.autoAdvance = true
            rule.waitForIdle()
        }
        val model = open()
        val was = entries().size
        rule.openTool("Light")
        pull()
        assertEquals(was, entries().size)
        model.set(com.xlab.core.settings.Keys.TEST_MODE, "true")
        rule.waitUntil(5_000) { model.settings.value.on(com.xlab.core.settings.Keys.TEST_MODE) }
        rule.waitForIdle()
        pull()
        assertEquals(was + 1, entries().size)
        val said = entries().last()
        for (part in listOf("exposure, 0 masks", "photo 120x160", "photo behind the finger", "handles behind the finger", "making: masks and detail ", "making: color table ", "making: drawing ", "making: histogram ")) assertTrue("$part in $said", part in said)
        assertTrue(said, "red behind" !in said && ", 0 pictures" !in said && "did not come" !in said)
    }

    @Test fun shadowsAreSavedAsShown() {
        shoot("Photo")
        val first = app.photos().single()
        open()
        rule.openTool("Light")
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
    /** Detail and the vignette come before the photo is cut, so a cut and turned one is the harder test. */
    @Test fun effectsAndDetailAreSavedAsShown() {
        val w = 640
        val h = 480
        fun original() = PackedImage(w, h, IntArray(w * h) { i -> (0.25f + 0.3f * ((i % w / 9 + i / w / 13) % 2) + 0.1f * (i % w) / w).let { PackedImage.pack(it, it * 0.9f, it * 0.8f) } })
        val a = com.xlab.core.edit.Adjust(highlights = -0.4f, shadows = 0.5f, texture = 0.4f, clarity = 0.3f, haze = 0.2f, vignette = -0.8f, grain = 0.3f, sharpness = 0.6f, noise = 0.3f, colorNoise = 0.4f)
        for (cut in listOf(Edit(), Edit(quarter = 1, angle = 2f, shape = "1:1", zoom = 1.2f), Edit(quarter = 3, shape = "5:4", vertical = 0.3f, distortion = -0.4f, scale = 1.1f))) {
            val e = PhotoEdit(adjust = a, cut = cut)
            val table = com.xlab.core.edit.bakeEdit(e, com.xlab.core.edit.Films(null, null))
            val once = com.xlab.core.edit.workedOnce(original(), e)
            val kept = once.data.copyOf()
            val whole = com.xlab.camera.save.showEdited(once, null, table, e, 77L)
            // the same picture is drawn from again with the next change
            assertTrue("$cut", kept.contentEquals(once.data))
            val close = showCloseUp(once, null, table, e, 77L, 0f, Part(0.2f, 0.3f, 1f, 1f))!!
            val left = Math.round(close.part.left * whole.width)
            val top = Math.round(close.part.top * whole.height)
            for (y in 0 until close.bitmap.height step 3) for (x in 0 until close.bitmap.width step 3) assertEquals("$x $y", whole.getPixel(left + x, top + y), close.bitmap.getPixel(x, y))
            fun light(x: Float, y: Float) = List(400) { whole.getPixel((x * whole.width).toInt() + it % 20, (y * whole.height).toInt() + it / 20) shr 8 and 255 }.average()
            assertTrue("$cut ${light(0f, 0f)} ${light(0.5f, 0.5f)}", light(0f, 0f) < 0.6 * light(0.5f, 0.5f))
        }
    }

    @Test fun aVignetteAndSharpeningLastUntilTheCopyIsOpenedAgain() {
        shoot("Photo")
        open()
        rule.openTool("Vignette")
        slide("Vignette", -1f)
        rule.openTool("Detail")
        slide("Sharpening", 0.5f)
        slide("Radius", 2f)
        save(2)
        val copy = app.photos().single { it.name.contains("Edited") }
        val back = app.editOf(copy.uri)!!.adjust
        assertEquals(listOf(-1f, 0.5f, 2f), listOf(back.vignette, back.sharpness, back.sharpRadius))
        val saved = app.contentResolver.openInputStream(copy.uri)!!.use { BitmapFactory.decodeStream(it) }
        fun light(x: Int, y: Int) = saved.getPixel(x, y).let { maxOf(it shr 16 and 255, it shr 8 and 255, it and 255) }
        val start = app.contentResolver.openInputStream(app.photos().single { it.uri != copy.uri }.uri)!!.use { BitmapFactory.decodeStream(it) }
        fun before(x: Int, y: Int) = start.getPixel(x, y).let { maxOf(it shr 16 and 255, it shr 8 and 255, it and 255) }
        assertTrue("${before(2, 2)} ${light(2, 2)}", light(2, 2) < 0.6 * before(2, 2))
        assertEquals(before(120, 160).toDouble(), light(120, 160).toDouble(), 6.0)
    }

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
        rule.openTool("Light")
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun closer() = photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Look closer" || it.label == "Show all of it" }
        rule.runOnIdle { closer().action() }
        rule.waitUntil(5_000) { closer().label == "Show all of it" }
        slide("Exposure", 0.5f)
        rule.waitForIdle()
        save(2)
        assertEquals(1, app.photos().count { it.name.endsWith("_Edited.jpg") })
    }

    @Test fun hidingAFilmKeepsOthersHidden() {
        shoot("Photo")
        val model = open()
        val films = model.looks.value.filter { it.group.isEmpty() }
        model.set(com.xlab.core.settings.Keys.HIDDEN_LOOKS, films[3].id)
        rule.openTool("Presets")
        rule.onNodeWithText(films[0].name).performScrollTo().performClick()
        rule.onNodeWithContentDescription("More about ${films[0].name}").performScrollTo().performClick()
        rule.onNodeWithText("Hide").performClick()
        rule.waitForIdle()
        assertEquals(setOf(films[0].id, films[3].id), model.settings.value.text(com.xlab.core.settings.Keys.HIDDEN_LOOKS).split(",").toSet())
    }

    @Test fun aPresetOfMyOwnShowsItsShadowsInItsTile() {
        shoot("Photo")
        val before = colorOf(app.photos().single().uri, 0.8f)
        open()
        rule.openTool("Light")
        slide("Shadows", 1f)
        rule.openTool("Presets")
        rule.onNodeWithText("+ Save").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Soft")
        rule.onNodeWithText("Save").performClick()
        // brown is below in this photo, and in the picture above the name
        fun tile() = rule.onNodeWithText("Soft").captureToImage().asAndroidBitmap().let { b -> b.getPixel(b.width / 2, (84 * rule.density.density).toInt()).let { listOf(it shr 16 and 255, it shr 8 and 255, it and 255) } }
        rule.waitUntil(20_000) { tile().let { it[0] > it[2] } }
        assertTrue("${tile()} $before", tile()[1] > before[1] * 1.2f)
    }

    @Test fun settingsGoFromPhotoToPhoto() {
        shoot("Photo")
        val model = open()
        fun menu(what: String) { rule.onNodeWithContentDescription("More").performClick(); rule.onNodeWithText(what).performClick(); rule.waitForIdle() }
        rule.openTool("Light")
        slide("Contrast", 0.5f)
        rule.openTool("Crop")
        // the shape the camera gave it is no change, and another one is
        rule.onNodeWithContentDescription("Shape is changed").assertDoesNotExist()
        rule.onNodeWithText("1:1").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Shape is changed").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").performClick()
        slide("Straighten", 4f)
        menu("Copy settings")
        rule.onNodeWithText("Copy").performClick()
        assertEquals(0.5f, app.copied.value!!.first.adjust.contrast, 0f)
        save(2)
        // the crop belongs to that one photo
        val last = com.xlab.core.edit.parsePhotoEdit(model.settings.value.text(com.xlab.core.settings.Keys.LAST_EDIT))!!
        assertEquals(PhotoEdit(adjust = com.xlab.core.edit.Adjust(contrast = 0.5f)), last)
        // the copy opens as it was saved, and goes back to that
        edit()
        rule.openTool("Light")
        rule.waitUntil(20_000) { rule.onAllNodesWithText("+50").fetchSemanticsNodes().isNotEmpty() }
        menu("Back to how it was taken")
        rule.onNodeWithText("+50").assertDoesNotExist()
        // the crop was of the copy, not of the photo
        rule.openTool("Crop")
        rule.onNodeWithText("0.0°").assertIsDisplayed()
        rule.openTool("Light")
        // what the photo has of its own stays
        rule.openTool("Color")
        slide("Vibrance", 0.3f)
        rule.openTool("Light")
        menu("Paste settings")
        rule.onNodeWithText("+50").assertIsDisplayed()
        rule.openTool("Color")
        rule.onNodeWithText("+30").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        // the cut and the border are its own as well, whatever the last one had
        rule.openTool("Crop")
        slide("Straighten", 2f)
        rule.openTool("Extras")
        rule.onNodeWithText("White").performScrollTo().performClick()
        rule.openTool("Light")
        for (from in listOf("Paste settings", "Same as last photo")) {
            menu(from)
            rule.openTool("Crop")
            rule.onNodeWithText("2.0°").assertIsDisplayed()
            rule.openTool("Extras")
            rule.onNodeWithText("White").assertIsSelected()
            rule.openTool("Light")
            rule.onNodeWithText("+50").assertIsDisplayed()
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("+50").assertDoesNotExist()
        }
        // the page itself says what comes back
        rule.openTool("Light")
        slide("Blacks", 0.2f)
        slide("Whites", 0.2f)
        repeat(2) { rule.onNodeWithContentDescription("Undo").performClick(); rule.waitForIdle() }
        rule.onNodeWithText("Blacks undone").assertIsDisplayed()
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Blacks redone").assertIsDisplayed()
        // it is asked for again the next time
        menu("Show histogram")
        rule.onNodeWithContentDescription("Histogram").assertIsDisplayed()
        // the colors are counted from now on, without anything else changing
        rule.waitUntil(20_000) { rule.onAllNodes(androidx.compose.ui.test.hasStateDescription("Red, green and blue")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(model.settings.value.on(com.xlab.core.settings.Keys.EDIT_HISTOGRAM))
        app.copied.value = null
    }

    private lateinit var media: FakeMedia
    private val own get() = app.photos().single { it.name.endsWith("_Normal.jpg") }
    private fun leave() {
        rule.onNodeWithContentDescription("Close the editor").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Close the editor").assertDoesNotExist()
    }
    private fun editAgain() {
        rule.onNodeWithText("Keep editing").performClick()
        rule.waitUntil(20_000) { runCatching { rule.onNodeWithContentDescription("The photo as it will be saved").assertIsDisplayed() }.isSuccess }
    }
    /** What a new start of the app finds. */
    private fun inFiles(photo: Uri): PhotoEdit? { app.edits.settle(); return com.xlab.camera.save.EditStore(app).of(photo) }

    @Test fun leavingKeepsWhatWasDone() {
        shoot("Photo")
        open()
        rule.openTool("Color")
        slide("Warmth", 0.5f)
        leave()
        assertEquals(0.5f, inFiles(own.uri)!!.adjust.temperature, 0f)
        editAgain()
        rule.openTool("Color")
        rule.onNodeWithText("+50").assertIsDisplayed()
        // it goes on from there, and the photo itself is as it was
        slide("Warmth", 0.7f)
        leave()
        assertEquals(0.7f, inFiles(own.uri)!!.adjust.temperature, 0f)
        assertEquals(1, app.photos().size)
    }

    @Test fun whatIsTakenBackIsNoEdit() {
        shoot("Photo")
        open()
        rule.openTool("Color")
        leave()
        rule.onNodeWithText("Edit").assertIsDisplayed()
        edit()
        rule.openTool("Color")
        slide("Warmth", 0.5f)
        leave()
        editAgain()
        rule.openTool("Color")
        slide("Warmth", 0f)
        leave()
        rule.onNodeWithText("Edit").assertIsDisplayed()
        assertEquals(null, inFiles(own.uri))
    }

    /** The app can be ended at any time, without a word to the editor. */
    @Test fun whatWasDoneIsKeptWhileTheEditorIsOpen() {
        shoot("Photo")
        open()
        rule.openTool("Color")
        slide("Warmth", 0.5f)
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0.5f, inFiles(own.uri)!!.adjust.temperature, 0f)
        rule.onNodeWithContentDescription("Close the editor").assertIsDisplayed()
    }

    @Test fun theAppInTheBackgroundHasKeptItAlready() {
        shoot("Photo")
        open()
        rule.openTool("Color")
        rule.mainClock.autoAdvance = false
        slide("Warmth", 0.5f)
        rule.mainClock.advanceTimeByFrame()
        (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activityRule.let { it as androidx.test.ext.junit.rules.ActivityScenarioRule<*> }.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        assertEquals(0.5f, inFiles(own.uri)!!.adjust.temperature, 0f)
    }

    /** A copy opens with its own changes, which are read from its file first. */
    @Test fun leavingBeforeItIsOpenLosesNothing() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        save(2)
        val copy = app.photos().first { it.uri != own.uri }
        val more = app.editOf(copy.uri)!!.let { it.copy(adjust = it.adjust.copy(exposure = 2f)) }
        app.edits.keep(copy, more)
        waitFor("Keep editing")
        val gate = java.util.concurrent.CountDownLatch(1)
        media.gate = gate
        rule.onNodeWithText("Keep editing").performClick()
        rule.mainClock.advanceTimeBy(1_000)
        leave()
        gate.countDown()
        media.gate = null
        rule.waitForIdle()
        assertEquals(more, inFiles(copy.uri))
        editAgain()
        rule.openTool("Light")
        rule.onNodeWithText("+2.00").assertIsDisplayed()
    }

    @Test fun aPhotoAndItsCopyEachHaveTheirOwn() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        save(2)
        // the copy is on the screen, and nothing was changed about it since
        assertEquals(setOf(own.uri), app.edits.edits.value.keys)
        edit()
        rule.openTool("Light")
        slide("Exposure", 2f)
        leave()
        val copy = app.photos().first { it.uri != own.uri }
        assertEquals(1f to 2f, inFiles(own.uri)!!.adjust.exposure to inFiles(copy.uri)!!.adjust.exposure)
    }

    private fun pixel(name: String): Int = rule.onNodeWithContentDescription(name).captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height * 3 / 4) }
    private fun bright(v: Int) = (v shr 16 and 255) + (v shr 8 and 255) + (v and 255)
    private fun waitForPicture(name: String) = rule.waitUntil(20_000) { runCatching { rule.onNodeWithContentDescription(name).assertIsDisplayed() }.isSuccess }

    @Test fun editsHaveATabAndShowWhatWasDone() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        // the clear picture comes, and is the one that is left behind
        rule.mainClock.advanceTimeBy(1_000)
        repeat(10) { Thread.sleep(60); rule.waitForIdle() }
        leave()
        app.edits.settle()
        assertTrue(app.edits.edits.value.getValue(own.uri).let { it.drawn == it.changed })
        waitForPicture("Photo 1 of 1")
        val before = bright(pixel("Photo 1 of 1"))
        rule.onNodeWithText("See your edit").performClick()
        waitForPicture("Edit 1 of 1")
        val after = bright(pixel("Edit 1 of 1"))
        assertTrue("$before $after", after > before * 1.25f)
        rule.onNodeWithText("Edited just now").assertIsDisplayed()
        // held, it is the photo as it was
        val photo = rule.onNodeWithContentDescription("Edit 1 of 1")
        photo.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(800)
        rule.waitUntil(20_000) { rule.onNodeWithContentDescription("Edit 1 of 1").captureToImage().asAndroidBitmap().let { bright(it.getPixel(it.width / 2, it.height * 3 / 4)) } < after / 1.2f }
        assertEquals(before.toFloat(), bright(pixel("Edit 1 of 1")).toFloat(), 12f)
        photo.performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(after.toFloat(), bright(pixel("Edit 1 of 1")).toFloat(), 3f)
        // from its photo it leads back there
        rule.onNodeWithContentDescription("Back").performClick()
        waitForPicture("Photo 1 of 1")
        rule.onNodeWithContentDescription("All photos").performClick()
        rule.onNodeWithText("Edits").performClick()
        rule.onNodeWithContentDescription("Edit, Just now").performClick()
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Edits").assertIsSelected()
        rule.onNodeWithContentDescription("Edit, Just now").performClick()
        editAgain()
        rule.openTool("Light")
        rule.onNodeWithText("+1.00").assertIsDisplayed()
        leave()
        rule.onNodeWithText("Edited just now").assertIsDisplayed()
        // the photo stays when its edit is deleted
        rule.onNodeWithText("Delete edit").performClick()
        rule.onNodeWithText("Delete").performClick()
        waitFor("No edits yet")
        assertEquals(1, app.photos().size)
        assertEquals(null, inFiles(own.uri))
        rule.onNodeWithText("Xlab").performClick()
        rule.onNodeWithContentDescription("Photo 1").assertIsDisplayed()
    }

    /** As after a crash, or with an edit of a version that made no pictures. It is the same as the one of the editor. */
    @Test fun anEditWithoutAPictureIsDrawn() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        rule.mainClock.advanceTimeBy(1_000)
        repeat(10) { Thread.sleep(60); rule.waitForIdle() }
        leave()
        app.edits.settle()
        fun kept() = app.edits.edits.value.getValue(own.uri)
        val left = app.edits.picture(kept(), 1800)!!
        app.filesDir.resolve("edits").listFiles { f -> f.extension == "jpg" }!!.single().delete()
        assertEquals(null, app.edits.picture(kept(), 1800))
        val drawn = app.pictureOf(kept(), app.settings.settings.value.correction(), 1800)!!
        assertEquals(left.width to left.height, drawn.width to drawn.height)
        for (y in listOf(0.2f, 0.8f)) assertEquals(bright(left.getPixel(left.width / 2, (left.height * y).toInt())).toFloat(), bright(drawn.getPixel(left.width / 2, (left.height * y).toInt())).toFloat(), 6f)
        app.edits.settle()
        assertTrue("and kept from then on", app.edits.picture(kept(), 1800) != null)
    }

    /** After a restart Android gives this right only as long as it is kept, and never again. */
    @Test fun aPhotoFromElsewhereIsNotGivenBackWhileItIsOpen() {
        val file = java.io.File(app.filesDir, "holiday.png").apply { outputStream().use { Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val own = Uri.fromFile(file)
        fun held() = app.contentResolver.persistedUriPermissions.map { it.uri }
        app.contentResolver.takePersistableUriPermission(own, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val whole = PhotoEdit(cut = Edit(shape = "full"), extras = Extras(glow = app.settings.settings.value.number(com.xlab.core.settings.Keys.GLOW)))
        app.edits.keep(com.xlab.camera.save.Photo(own, "", own, foreign = true), whole.copy(adjust = whole.adjust.copy(exposure = 1f)))
        tab("Edits")
        rule.onNodeWithContentDescription("Edit, Just now").performClick()
        editAgain()
        rule.openTool("Light")
        slide("Exposure", 0f)
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("nothing is left of it", null, inFiles(own))
        assertEquals(listOf(own), held())
        slide("Exposure", 2f)
        leave()
        assertEquals(listOf(own), held())
        assertEquals(2f, inFiles(own)!!.adjust.exposure, 0f)
        editAgainFromTab()
        rule.openTool("Light")
        slide("Exposure", 0f)
        leave()
        assertEquals("now it is over", emptyList<Uri>(), held())
    }

    private fun editAgainFromTab() {
        if (rule.onAllNodesWithText("Keep editing").fetchSemanticsNodes().isEmpty()) rule.onNodeWithContentDescription("Edit, Just now").performClick()
        editAgain()
    }

    @Test fun thePictureOfAnEarlierChangeIsNotLeftBehind() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        rule.mainClock.advanceTimeBy(1_000)
        repeat(10) { Thread.sleep(60); rule.waitForIdle() }
        // left at once, while the clear picture is still the one of the change before
        rule.mainClock.autoAdvance = false
        val change = rule.onNodeWithContentDescription("Exposure").fetchSemanticsNode().config[SemanticsActions.SetProgress].action!!
        val close = rule.onNodeWithContentDescription("Close the editor").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnUiThread { change(2f); close() }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        app.edits.settle()
        val kept = app.edits.edits.value.getValue(own.uri)
        assertEquals(2f, app.edits.of(own.uri)!!.adjust.exposure, 0f)
        assertEquals(null, app.edits.picture(kept, 1800))
        rule.mainClock.autoAdvance = true
    }

    @Test fun theNewestEditIsFirstAndAfterADeletedOneComesTheNext() {
        for (kind in listOf("Photo", "HDR", "Night")) shoot(kind)
        fun edit(kind: String, exposure: Float) = app.edits.keep(app.photos().single { "_${kind}_" in it.name }, PhotoEdit(adjust = com.xlab.core.edit.Adjust(exposure = exposure)))
        edit("HDR", 1f)
        Thread.sleep(5)
        edit("Photo", 2f)
        Thread.sleep(5)
        edit("Night", 3f)
        tab("Edits")
        rule.onAllNodesWithContentDescription("Edit, Just now")[0].performClick()
        waitForPicture("Edit 1 of 3")
        rule.onNodeWithContentDescription("Edit 1 of 3").performTouchInput { swipeLeft() }
        waitForPicture("Edit 2 of 3")
        rule.onNodeWithText("Delete edit").performClick()
        rule.onNodeWithText("Delete").performClick()
        waitForPicture("Edit 2 of 2")
        assertEquals(setOf(1f, 3f), app.edits.edits.value.keys.map { app.edits.of(it)!!.adjust.exposure }.toSet())
        editAgain()
        rule.openTool("Light")
        rule.onNodeWithText("+1.00").assertIsDisplayed()
    }

    /** Nothing else would ever find it again. */
    @Test fun deletingTheEditOfAPhotoThatIsGoneDeletesItsOriginal() {
        shoot("Photo")
        fun originals() = media.names("downloads").count { "Original" in it }
        app.edits.keep(own, PhotoEdit(adjust = com.xlab.core.edit.Adjust(exposure = 1f)))
        app.contentResolver.delete(own.uri, null, null)
        assertEquals(1, originals())
        tab("Edits")
        rule.onNodeWithContentDescription("Edit, Just now").performClick()
        rule.onNodeWithText("Delete edit").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(20_000) { originals() == 0 }
    }

    /** Only with one that is really deleted. */
    @Test fun deletingSeveralDeletesTheirEdits() {
        shoot("Photo")
        shoot("HDR")
        val all = app.photos()
        for (p in all) app.edits.keep(p, PhotoEdit(adjust = com.xlab.core.edit.Adjust(exposure = 1f)))
        media.stuck = all[0].uri
        val model = CameraModel(app)
        rule.setContent { XlabTheme { val looks by model.looks.collectAsState(); val settings by model.settings.collectAsState(); PhotosPage(model, settings, looks) {} } }
        waitFor("Keep editing")
        rule.onNodeWithContentDescription("All photos").performClick()
        rule.onNodeWithContentDescription("Photo 1").performSemanticsAction(SemanticsActions.OnLongClick)
        rule.onNodeWithText("All").performClick()
        rule.onNodeWithText("Delete (2)").performClick()
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(20_000) { app.photos().size == 1 && app.edits.edits.value.size == 1 }
        rule.waitForIdle()
        assertEquals(setOf(all[0].uri), app.edits.edits.value.keys)
    }

    @Test fun aKeptEditWithAFilmThatIsGoneStillOpens() {
        shoot("Photo")
        val was = PhotoEdit(film = "gone", adjust = com.xlab.core.edit.Adjust(exposure = 1f))
        app.edits.keep(own, was)
        val model = CameraModel(app)
        rule.setContent { XlabTheme { val looks by model.looks.collectAsState(); val settings by model.settings.collectAsState(); PhotosPage(model, settings, looks) {} } }
        waitFor("Keep editing")
        editAgain()
        rule.onNodeWithText("The film of this photo is no longer in the app").assertIsDisplayed()
        // only looking changes nothing
        leave()
        assertEquals(was, inFiles(own.uri))
        editAgain()
        rule.openTool("Light")
        slide("Exposure", 2f)
        leave()
        assertEquals("" to 2f, inFiles(own.uri)!!.let { it.film to it.adjust.exposure })
    }

    /** What a copy began with is what was done to it before. */
    @Test fun aCopySetBackToNothingIsStillAnEdit() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        save(2)
        edit()
        rule.openTool("Light")
        slide("Exposure", 0f)
        leave()
        val copy = app.photos().first { it.uri != own.uri }.uri
        assertEquals(0f, inFiles(copy)!!.adjust.exposure, 0f)
        editAgain()
        rule.openTool("Light")
        slide("Exposure", 1f)
        leave()
        assertEquals("as it was saved", null, inFiles(copy))
    }

    @Test fun anEditIsNotShownOnAnotherPhotoWithItsAddress() {
        shoot("Photo")
        app.edits.keep(own.copy(name = "XLAB_20200101_070000_000_Photo_Normal.jpg"), PhotoEdit(adjust = com.xlab.core.edit.Adjust(exposure = 1f)))
        open()
        rule.openTool("Light")
        rule.onNodeWithText("+1.00").assertDoesNotExist()
        leave()
        assertEquals("it is not lost", 1, app.edits.edits.value.size)
    }

    @Test fun theEditGoesWithItsPhoto() {
        shoot("Photo")
        val photo = own.uri
        open()
        rule.openTool("Color")
        slide("Warmth", 0.5f)
        leave()
        rule.onNodeWithText("Delete").performClick()
        rule.onNodeWithText("What you changed in the editor is deleted too.", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Delete photo").performClick()
        waitFor("No photos yet")
        assertEquals(null, inFiles(photo))
    }

    /** A mask lies where it was put, in the copy as well as when that is opened again. */
    @Test fun aMaskIsSavedAndCanBeChangedAgain() {
        shoot("Photo")
        val before = colorOf(app.photos().single().uri, 0.1f) to colorOf(app.photos().single().uri, 0.9f)
        open()
        rule.openTool("Masks")
        rule.onNodeWithContentDescription("New mask").performClick()
        rule.onNodeWithText("Gradient").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Light").performClick()
        rule.waitForIdle()
        slide("Exposure", -2f)
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Done").performClick()
        rule.waitForIdle()
        save(2)
        val copy = app.photos().maxBy { it.uri.lastPathSegment!!.toLong() }.uri
        assertTrue("${colorOf(copy, 0.1f)} ${before.first}", colorOf(copy, 0.1f)[2] < before.first[2] - 60)
        for ((a, b) in colorOf(copy, 0.9f).zip(before.second)) assertEquals(b.toFloat(), a.toFloat(), 4f)
        edit()
        rule.openTool("Masks")
        rule.onNodeWithContentDescription("Mask 1").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Light").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("-2.00").assertIsDisplayed()
    }

    @Test fun theBackGestureKeepsItToo() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        rule.runOnUiThread { (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity.let { it as androidx.activity.ComponentActivity }.onBackPressedDispatcher.onBackPressed() }
        waitFor("Keep editing")
        assertEquals(1f, inFiles(own.uri)!!.adjust.exposure, 0f)
    }

    @Test fun aTouchFindsTheColorAtThatPlaceOfThePhoto() {
        shoot("HDR")
        open()
        rule.openTool("Mixer")
        for ((y, name) in listOf(0.2f to "Blue", 0.8f to "Orange")) {
            rule.onNodeWithContentDescription("The photo as it will be saved").performTouchInput { click(Offset(width * 0.5f, height * y)) }
            rule.waitUntil(20_000) { runCatching { rule.onNodeWithContentDescription(name).assertIsSelected() }.isSuccess }
        }
    }

    /** The page itself has to tell the tool which color it found. */
    @Test fun aDragOnThePhotoChangesTheColorThatIsThere() {
        shoot("Photo")
        open()
        rule.openTool("Mixer")
        rule.onNodeWithText("Drag on photo").performScrollTo().performClick()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        photo.performTouchInput { down(Offset(width * 0.5f, height * 0.4f)) }
        rule.waitUntil(20_000) { Thread.sleep(30); rule.waitForIdle(); rule.onNodeWithContentDescription("Blue").fetchSemanticsNode().config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Selected) { false } }
        repeat(5) { photo.performTouchInput { moveBy(Offset(0f, -height * 0.04f)) }; rule.waitForIdle() }
        photo.performTouchInput { up() }
        save(2)
        val mixer = app.photos().firstNotNullOf { app.editOf(it.uri) }.adjust.mixer
        assertEquals(0.44f, mixer[5].saturation, 0.03f)
        assertTrue("$mixer", mixer.filterIndexed { i, _ -> i != 5 }.all { it == com.xlab.core.edit.Mix() })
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
        rule.openTool("Presets")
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

    /** The clear picture comes a quarter of a second after the last change. Until then a small copy has to show what the finger does. */
    @Test fun thePhotoFollowsTheFinger() {
        shoot("Photo")
        open()
        rule.openTool("Light")
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun light() = photo.captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height * 3 / 4) shr 8 and 255 }
        val before = light()
        rule.mainClock.autoAdvance = false
        slide("Exposure", 2f)
        val start = rule.mainClock.currentTime
        var now = before
        repeat(10) {
            if (now > before * 1.3f) return@repeat
            Thread.sleep(150)
            rule.mainClock.advanceTimeByFrame()
            now = light()
        }
        assertTrue("$before $now", now > before * 1.3f)
        assertTrue("before the clear one can be there", rule.mainClock.currentTime - start < 240)
        rule.mainClock.autoAdvance = true
    }

    @Test fun comparingKeepsTheCut() {
        shoot("Photo")
        open()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun shape() = photo.fetchSemanticsNode().size.let { it.width / it.height.toFloat() }
        rule.openTool("Crop")
        rule.onNodeWithText("1:1").performClick()
        rule.openTool("Light")
        rule.waitUntil(20_000) { shape() > 0.98f }
        slide("Exposure", 2f)
        rule.runOnUiThread { photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first().action() }
        rule.waitUntil(20_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1f, shape(), 0.02f)
    }

    /** All of the photo is there while it is cut, also as it was, and without the dark corners a film gives the finished frame. */
    @Test fun cropShowsAllOfItWithoutDarkCorners() {
        val film = app.looks.looks.value.first { it.id == "leica" }.copy(vignette = 0.9f, grain = 0f)
        app.looks.save(film)
        shoot("Photo", film.fullName, film)
        open()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun shape() = photo.fetchSemanticsNode().size.let { it.width / it.height.toFloat() }
        /** How light the corner is beside the middle of that side. */
        fun corner() = photo.captureToImage().asAndroidBitmap().let { b -> (b.getPixel(b.width / 50, b.height / 50) shr 8 and 255) / (b.getPixel(b.width / 2, b.height / 3) shr 8 and 255).toFloat() }
        fun settle() { repeat(12) { Thread.sleep(60); rule.waitForIdle() } }
        settle()
        assertTrue("${corner()}", corner() < 0.9f)
        rule.openTool("Crop")
        rule.onNodeWithText("1:1").performClick()
        settle()
        assertEquals(0.75f, shape(), 0.02f)
        // the frame lies in the dark around it, so without it
        rule.runOnUiThread { photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first().action() }
        rule.waitUntil(20_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isNotEmpty() }
        settle()
        assertEquals("as it was", 0.75f, shape(), 0.02f)
        assertTrue("${corner()}", corner() > 0.95f)
    }

    /** The small copy that follows a finger is a little wider or narrower than the clear one, which must not end the touch. */
    @Test fun cuttingByHandGoesAsFarAsTheFinger() = cuttingByHand(turned = false)
    /** Here a side of the photo is no longer the side of the original. */
    @Test fun cuttingATurnedPhotoGoesAsFarAsTheFinger() = cuttingByHand(turned = true)

    private fun cuttingByHand(turned: Boolean) {
        shoot("Photo", w = 1530, h = 2040)
        open()
        rule.openTool("Crop")
        if (turned) { rule.onNodeWithContentDescription("Turn").performClick(); rule.onNodeWithText("1:1").performScrollTo().performClick() }
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun settle() { repeat(4) { Thread.sleep(60); rule.waitForIdle() } }
        fun touch(what: androidx.compose.ui.test.TouchInjectionScope.() -> Unit) { photo.performTouchInput(what); settle() }
        // all of it is there, lying on its side after a turn
        rule.waitUntil(20_000) { Thread.sleep(50); photo.fetchSemanticsNode().size.let { kotlin.math.abs(it.width / it.height.toFloat() - if (turned) 4f / 3 else 3f / 4) < 0.02f } }
        settle()
        // the corner at the left and top comes half way, so half as much is kept in both directions
        val from = if (turned) 0.125f else 0f
        touch { down(Offset(width * from, 0f)) }
        for (k in 1..6) touch { moveTo(Offset(width * (from + (0.5f - from) * k / 6), height * 0.5f * k / 6)) }
        touch { up() }
        touch { down(Offset(width * 0.7f, height * 0.75f)) }
        repeat(6) { touch { moveBy(Offset(0f, -height * 0.05f)) } }
        touch { up() }
        save(2)
        val cut = app.photos().firstNotNullOf { app.editOf(it.uri) }.cut
        assertEquals("$cut", 2f, cut.zoom, 0.05f)
        assertEquals("$cut", if (turned) 0.6875f else 0.75f, cut.x, 0.02f)
        assertEquals("$cut", 0.45f, cut.y, 0.02f)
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
        rule.openTool("Light")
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
        rule.onNodeWithContentDescription("Save copy").performClick()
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
        rule.openTool("Extras")
        rule.onNodeWithText("White").performScrollTo().performClick()
        rule.waitUntil(20_000) { kotlin.math.abs(shape() - plain) > 0.005f }
        photo.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitUntil(20_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isNotEmpty() }
        repeat(4) { Thread.sleep(60); rule.waitForIdle() }
        photo.performTouchInput { up() }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("As it was").fetchSemanticsNodes().isEmpty() }
    }

    private fun png(w: Int, h: Int, color: Int? = null) = java.io.ByteArrayOutputStream().also { out -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { if (color != null) eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, out) }.toByteArray()
    private val seeAll = android.Manifest.permission.READ_MEDIA_IMAGES
    private val seeSome = android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
    private val permissions get() = org.robolectric.Shadows.shadowOf(app)

    /** Opens the photos, and goes to one of the tabs. */
    private fun tab(name: String): CameraModel {
        val model = CameraModel(app)
        rule.setContent { XlabTheme { val looks by model.looks.collectAsState(); val settings by model.settings.collectAsState(); PhotosPage(model, settings, looks) {} } }
        // with photos there, all of them are seen first
        rule.waitUntil(20_000) { rule.onAllNodesWithText("Gallery").fetchSemanticsNodes().isNotEmpty() || rule.onAllNodesWithContentDescription("All photos").fetchSemanticsNodes().isNotEmpty() }
        if (app.photos().isNotEmpty()) rule.onNodeWithContentDescription("All photos").performClick()
        rule.onNodeWithText(name).performClick()
        rule.waitForIdle()
        return model
    }

    /** Opens the newest photo of the gallery in the editor. */
    private fun fromGallery() {
        permissions.grantPermissions(seeAll)
        tab("Gallery")
        waitForPicture("Photo 1")
        rule.onNodeWithContentDescription("Photo 1").performClick()
        edit()
    }

    /** A copy of Xlab's that is chosen as a photo already has its edits in it, and must not get them twice. */
    @Test fun anyPhotoIsOpenedAsItIsAndItsCopyCanBeChangedAgain() {
        val file = java.io.File(app.filesDir, "holiday.png").apply { writeBytes(png(300, 200, 0xff406080.toInt())) }
        androidx.exifinterface.media.ExifInterface(file).apply { setAttribute(androidx.exifinterface.media.ExifInterface.TAG_USER_COMMENT, com.xlab.core.edit.PhotoEdit(adjust = com.xlab.core.edit.Adjust(exposure = 2f)).toText()); saveAttributes() }
        val own = media.elsewhere("holiday.png", file.readBytes())
        assertEquals(2f, app.editOf(own)!!.adjust.exposure, 0f)
        fromGallery()
        rule.onNodeWithContentDescription("Undo").assertDoesNotExist()
        rule.openTool("Light")
        slide("Contrast", 0.1f)
        slide("Contrast", 0f)
        save(1)
        val copy = app.photos().single()
        assertTrue(copy.foreign && copy.original == own)
        colorOf(copy.uri, 0.5f).zip(listOf(0x40, 0x60, 0x80)).forEach { (a, b) -> assertEquals(b.toFloat(), a.toFloat(), 3f) }
        assertEquals("all of it is kept", 300 to 200, app.contentResolver.openInputStream(copy.uri)!!.use { BitmapFactory.decodeStream(it) }.let { it.width to it.height })
        // the copy is on the screen now
        edit()
        rule.openTool("Light")
        slide("Exposure", 1f)
        save(2)
        assertEquals(1f, app.editOf(app.photos().first { it.uri != copy.uri }.uri)!!.adjust.exposure, 0f)
        // without the photo it came from, a copy says why it cannot be changed
        app.contentResolver.delete(own, null, null)
        rule.onNodeWithText("Edit").performClick()
        waitFor("The photo this copy was made from is gone")
    }

    /** Something else made it, and sharpened it already. */
    @Test fun aPhotoFromElsewhereIsNotSharpenedASecondTime() {
        val file = java.io.File(app.filesDir, "stripes.png").apply {
            outputStream().use { Bitmap.createBitmap(IntArray(600 * 800) { (if (it % 600 / 12 % 2 == 0) 90 else 160).let { v -> android.graphics.Color.rgb(v, v, v) } }, 600, 800, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        app.settings.set(com.xlab.core.settings.Keys.SHARPEN, "1.0")
        media.elsewhere("stripes.png", file.readBytes())
        fromGallery()
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        rule.openTool("Light")
        rule.runOnIdle { photo.fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Look closer" }.action() }
        // the clear one comes a moment later
        repeat(20) { Thread.sleep(60); rule.mainClock.advanceTimeBy(100); rule.waitForIdle() }
        photo.captureToImage().asAndroidBitmap().let { b -> List(b.width / 2) { b.getPixel(b.width / 4 + it, b.height / 2) and 255 } }.let { assertTrue("close up ${it.min()} ${it.max()}", it.min() >= 86 && it.max() <= 164) }
        save(1)
        val saved = app.contentResolver.openInputStream(app.photos().single().uri)!!.use { BitmapFactory.decodeStream(it) }
        List(600) { saved.getPixel(it, 400) and 255 }.let { assertTrue("saved ${it.min()} ${it.max()}", it.min() >= 86 && it.max() <= 164) }
    }

    /** A screenshot has no date. What the screen writes on it has to be what is saved, and a later copy has that of the first. */
    @Test fun aPhotoWithoutADateKeepsThatOfItsFirstCopy() {
        val file = java.io.File(app.filesDir, "undated.png").apply { outputStream().use { Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val own = Uri.fromFile(file)
        fun date(uri: Uri) = app.contentResolver.openInputStream(uri)!!.use { androidx.exifinterface.media.ExifInterface(it).getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL)!! }
        val now = System.currentTimeMillis()
        assertTrue(app.dateOf(own, null) in now..now + 60_000)
        val first = app.saveAgain(own, null, CubeLut.identity(2), com.xlab.core.settings.Settings(), PhotoEdit(cut = Edit(shape = "full")), foreign = true, dated = 1_000_000_000_000)
        assertTrue(date(first), date(first).startsWith("2001:09:0"))
        open()
        rule.openTool("Light")
        slide("Exposure", 1f)
        save(2)
        assertEquals(date(first), date(app.photos().first { it.uri != first }.uri))
    }

    @Test fun aNewCopyIsShownAlsoWhenTheGalleryWasOpen() {
        shoot("Photo")
        media.elsewhere("other.png", png(300, 200))
        fromGallery()
        save(2)
        // it has a name once it is loaded
        rule.waitUntil(20_000) { runCatching { rule.onNodeWithContentDescription("Photo 1 of 2").assertIsDisplayed() }.isSuccess }
    }

    @Test fun aPhotoOfTheGalleryIsEditedAndNeverDeleted() {
        val before = png(300, 200, 0xff406080.toInt())
        val own = media.elsewhere("holiday.png", before, taken = 1_700_000_000_000)
        media.elsewhere("older.png", png(300, 200), folder = "Pictures/Old", taken = 1_600_000_000_000)
        permissions.grantPermissions(seeAll)
        tab("Gallery")
        waitForPicture("Photo 2")
        rule.onNodeWithContentDescription("Photo 1").performClick()
        waitForPicture("Photo 1 of 2")
        rule.onNodeWithText("Camera").assertIsDisplayed()
        rule.onNodeWithText("Delete").assertDoesNotExist()
        edit()
        rule.openTool("Light")
        slide("Exposure", 1f)
        leave()
        // back at the photo, which leads to its edit and that back again
        waitForPicture("Photo 1 of 2")
        rule.onNodeWithText("Keep editing").assertIsDisplayed()
        rule.onNodeWithText("See your edit").performClick()
        waitForPicture("Edit 1 of 1")
        rule.onNodeWithContentDescription("Back").performClick()
        waitForPicture("Photo 1 of 2")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Gallery").assertIsSelected()
        assertEquals(1f, inFiles(own)!!.adjust.exposure, 0f)
        org.junit.Assert.assertArrayEquals(before, app.contentResolver.openInputStream(own)!!.use { it.readBytes() })
        // one album, and what is open belongs to it
        rule.onNodeWithContentDescription("Album: All albums").performClick()
        rule.onNodeWithText("Old").performClick()
        waitForPicture("Photo 1")
        rule.onNodeWithContentDescription("Photo 2").assertDoesNotExist()
        rule.onNodeWithContentDescription("Photo 1").performClick()
        waitForPicture("Photo 1 of 1")
        rule.onNodeWithText("Old").assertIsDisplayed()
        rule.onNodeWithText("See your edit").assertDoesNotExist()
    }

    /** After two times no Android no longer asks, and the next tap has to lead somewhere. */
    @Test fun theSettingsOpenOnlyWhenAndroidNoLongerAsks() {
        permissions.denyPermissions(seeAll, seeSome)
        val activity = (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity as android.app.Activity
        val shadow = org.robolectric.Shadows.shadowOf(activity)
        val system = org.robolectric.Shadows.shadowOf(app.packageManager)
        fun answer(reasonAfter: Boolean) {
            val question = shadow.lastRequestedPermission
            system.setShouldShowRequestPermissionRationale(seeAll, reasonAfter)
            // as Android does with an answer, or it takes the next question for one too many
            org.robolectric.util.ReflectionHelpers.setField(android.app.Activity::class.java, activity, "mHasCurrentPermissionsRequest", false)
            rule.runOnUiThread { activity.onRequestPermissionsResult(question.requestCode, question.requestedPermissions, IntArray(2) { android.content.pm.PackageManager.PERMISSION_DENIED }) }
            rule.waitForIdle()
        }
        // the question itself is one of them
        fun opened() = generateSequence { shadow.nextStartedActivity }.map { it.action }.find { it == android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS }
        tab("Gallery")
        answer(reasonAfter = false)
        assertEquals("it was only closed", null, opened())
        rule.onNodeWithText("Allow access").performClick()
        answer(reasonAfter = true)
        assertEquals("the first no", null, opened())
        rule.onNodeWithText("Allow access").performClick()
        answer(reasonAfter = false)
        assertEquals("the second no", null, opened())
        rule.onNodeWithText("Allow access").performClick()
        answer(reasonAfter = false)
        assertEquals(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened())
        // some are allowed now. Android asks again for that, and the same answer is an answer
        permissions.grantPermissions(seeSome)
        (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activityRule.let { it as androidx.test.ext.junit.rules.ActivityScenarioRule<*> }.scenario.let {
            it.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            it.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        }
        rule.waitForIdle()
        rule.onNodeWithText("Allow all").performClick()
        answer(reasonAfter = false)
        assertEquals(null, opened())
    }

    @Test fun theGalleryIsAskedForAndSaysWhenItSeesOnlySome() {
        media.elsewhere("holiday.png", png(300, 200))
        permissions.denyPermissions(seeAll, seeSome)
        tab("Gallery")
        rule.onNodeWithText("See all your photos here").assertIsDisplayed()
        // without a tap, but only the first time
        val activity = org.robolectric.Shadows.shadowOf((rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity as android.app.Activity)
        fun asked() = activity.lastRequestedPermission
        val first = asked()
        assertEquals(listOf(seeAll, seeSome), first.requestedPermissions.toList())
        rule.onNodeWithText("Edits").performClick()
        rule.onNodeWithText("Gallery").performClick()
        rule.waitForIdle()
        assertTrue(first === asked())
        rule.onNodeWithText("Allow access").assertIsDisplayed()
        fun comeBack() = (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activityRule.let { it as androidx.test.ext.junit.rules.ActivityScenarioRule<*> }.scenario.let {
            it.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            it.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            rule.waitForIdle()
        }
        // changed in the settings of the phone meanwhile
        permissions.grantPermissions(seeSome)
        comeBack()
        waitForPicture("Photo 1")
        rule.onNodeWithText("Xlab only sees some of your photos").assertIsDisplayed()
        rule.onNodeWithText("Allow all").assertIsDisplayed()
        permissions.grantPermissions(seeAll)
        media.elsewhere("new.png", png(300, 200))
        comeBack()
        waitForPicture("Photo 2")
        rule.onNodeWithText("Xlab only sees some of your photos").assertDoesNotExist()
        // another app added one meanwhile
        media.elsewhere("newer.png", png(300, 200))
        comeBack()
        waitForPicture("Photo 3")
        permissions.denyPermissions(seeAll, seeSome)
        comeBack()
        rule.onNodeWithText("Allow access").assertIsDisplayed()
        rule.onNodeWithContentDescription("Photo 1").assertDoesNotExist()
    }
}
