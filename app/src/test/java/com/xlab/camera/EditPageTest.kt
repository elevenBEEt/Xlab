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
    private fun shoot(kind: String) {
        val w = 240
        val h = 320
        val picture = PackedImage(w, h, IntArray(w * h) { if (it / w < h / 2) PackedImage.pack(0.25f, 0.42f, 0.75f) else PackedImage.pack(0.42f, 0.3f, 0.2f) })
        val file = jpegOf(picture, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, w, h), 0f, 1, 97)
        val meta = ShotMeta(1_700_000_000_000, 0, note = "Normal", kind = kind)
        app.saveJpeg(file, meta)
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

    private fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }

    private fun save(expect: Int) {
        rule.onNodeWithText("Save copy").performClick()
        rule.waitUntil(20_000) { app.photos().size == expect && rule.onAllNodesWithText("Edit").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aCopyIsSavedAsShownAndCanBeChangedAgain() {
        shoot("Photo")
        val first = app.photos().single()
        open()
        rule.onNodeWithText("Light").performClick()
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
        rule.onNodeWithText("Light").performClick()
        rule.onNodeWithText("+1.00").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        slide("Exposure", 0f)
        save(3)
        val back = app.photos().first { it.uri != first.uri && it.uri != copy.uri }
        colorOf(back.uri, 0.8f).zip(before).forEach { (a, b) -> assertEquals("$before", b.toFloat(), a.toFloat(), 2f) }
    }

    @Test fun nothingIsLostWithoutAQuestion() {
        shoot("Photo")
        open()
        rule.onNodeWithText("Color").performClick()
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
        rule.onNodeWithText("Mixer").performClick()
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
}
