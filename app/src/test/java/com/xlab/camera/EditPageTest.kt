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
    private fun shoot(kind: String, note: String = "Normal", film: Look? = null) {
        val w = 240
        val h = 320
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

    private fun open() {
        val model = CameraModel(app)
        rule.setContent { XlabTheme { val looks by model.looks.collectAsState(); val settings by model.settings.collectAsState(); PhotosPage(model, settings, looks) {} } }
        waitFor("Edit")
        edit()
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
}
