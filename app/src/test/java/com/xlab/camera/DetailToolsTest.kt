package com.xlab.camera

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.showEdited
import com.xlab.camera.ui.XlabTheme
import com.xlab.camera.ui.edit.EditActions
import com.xlab.camera.ui.edit.EditPhoto
import com.xlab.camera.ui.edit.EditUi
import com.xlab.core.edit.Films
import com.xlab.core.edit.History
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Worked
import com.xlab.core.edit.bakeEdit
import com.xlab.core.raw.PackedImage
import java.io.File
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tools Effects and Detail by their touches, on a drawn picture that really changes. */
@RunWith(RobolectricTestRunner::class)
class DetailToolsTest {
    @get:Rule val rule = createComposeRule()

    /** A house under a sky with a sun, and a dark spot on its wall. */
    private val source = PackedImage(600, 450, IntArray(270_000) { i ->
        val x = i % 600
        val y = i / 600
        when {
            hypot(x - 480f, y - 70f) < 16f -> PackedImage.pack(1f, 1f, 0.9f)
            hypot(x - 300f, y - 300f) < 8f -> PackedImage.pack(0.1f, 0.05f, 0.05f)
            x in 180..420 && y in 180..400 -> (0.6f + 0.03f * sin(y * 0.8f)).let { PackedImage.pack(it, it * 0.85f, it * 0.6f) }
            y < 260 -> PackedImage.pack(0.35f + y / 1500f, 0.55f + y / 1500f, 0.85f)
            else -> (0.3f + 0.05f * sin(x * 0.7f) * sin(y * 0.6f)).let { PackedImage.pack(it, it * 1.3f, it * 0.5f) }
        }
    })

    private var history by mutableStateOf(History(PhotoEdit()))
    private val now get() = history.now.adjust

    private fun show() {
        val worked = Worked(source)
        // a copy of its own, as in the app, where two pictures can be drawn at once
        val small = Worked(source)
        rule.setContent {
            XlabTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.padding(top = 38.dp, bottom = 16.dp)) {
                        val edit = history.now
                        val picture = remember(edit) { showEdited(worked.of(edit), null, bakeEdit(edit, Films(null, null), 17), edit, 1L) }
                        EditPhoto(
                            EditUi(picture, edit, emptyList(), canUndo = history.canUndo, source = small),
                            EditActions(change = { e, key -> history = history.put(e, key) }, done = { history = history.settled() }, undo = { history = history.undo() }),
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    private fun picture(name: String) {
        // what lies over the photo is made beside the screen
        repeat(3) { Thread.sleep(60); rule.waitForIdle() }
        File("build/screens/tool-$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tool(name: String) = rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performScrollTo().performClick()
    private fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
    private fun missing(name: String) = rule.onNodeWithContentDescription(name).assertDoesNotExist()
    private fun reached(name: String) = rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed()

    @Test fun finerSlidersComeWithTheirMainOneAndLeaveWithIt() = finerSliders("")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun theyFitASmallScreen() = finerSliders("-small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theyFitTheLargestText() = finerSliders("-largest")

    private fun finerSliders(size: String) {
        show()
        tool("Detail")
        for ((main, finer) in listOf("Sharpening" to listOf("Radius", "Masking"), "Noise" to listOf("Contrast"), "Color noise" to listOf("Smoothness"))) {
            for (f in finer) missing(f)
            slide(main, 0.5f)
            for (f in finer) reached(f)
        }
        slide("Radius", 2f)
        reached("Radius")
        rule.onNodeWithText("2.00", useUnmergedTree = true).assertExists()
        picture("detail$size")
        slide("Sharpening", 0f)
        missing("Radius")
        // it is remembered for the next time
        assertEquals(2f, now.sharpRadius, 0.01f)
        tool("Effects")
        for (f in listOf("Midpoint", "Roughness")) missing(f)
        slide("Vignette", -0.6f)
        reached("Highlights")
        // a brighter edge has nothing to spare
        slide("Vignette", 0.4f)
        missing("Highlights")
        slide("Vignette", -0.6f)
        slide("Grain", 0.4f)
        reached("Roughness")
        slide("Dehaze", 0.3f)
        assertEquals(listOf(-0.6f, 0.4f, 0.3f), now.let { listOf(it.vignette, it.grain, it.haze) })
        picture("effects$size")
    }

    @Test fun holdingMaskingShowsWhatIsSharpened() {
        show()
        tool("Detail")
        slide("Sharpening", 0.5f)
        slide("Masking", 0.6f)
        val photo = rule.onNodeWithContentDescription("The photo as it will be saved")
        fun seen() = photo.captureToImage().asAndroidBitmap().let { b -> List(4800) { b.getPixel(b.width * (it % 80 + 5) / 90, b.height * (it / 80 + 5) / 70) } }
        fun colored(p: List<Int>) = p.count { val r = it shr 16 and 255; val b = it and 255; kotlin.math.abs(r - b) > 24 }
        val before = seen()
        assertTrue(colored(before) > 1000)
        val masking = reached("Masking")
        // a quick swipe is no wish to look
        masking.performTouchInput { down(center) }
        assertTrue(colored(seen()) > 1000)
        rule.mainClock.advanceTimeBy(400)
        picture("masking")
        val held = seen()
        assertEquals(0, colored(held))
        // the sky is plain and stays black, the edge of the wall is white
        assertTrue(held.count { it and 255 < 20 } > 800 && held.count { it and 255 > 200 } > 20)
        val was = now.sharpMasking
        masking.performTouchInput { repeat(5) { moveBy(Offset(width * 0.03f, 0f)) } }
        assertTrue(now.sharpMasking > was)
        assertEquals(0, colored(seen()))
        masking.performTouchInput { up() }
        repeat(3) { Thread.sleep(60); rule.waitForIdle() }
        assertTrue(colored(seen()) > 1000)
        // the other sliders show the photo as ever
        rule.onNodeWithContentDescription("Sharpening").performScrollTo().performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(400)
        repeat(3) { Thread.sleep(60); rule.waitForIdle() }
        assertTrue(colored(seen()) > 1000)
        rule.onNodeWithContentDescription("Sharpening").performTouchInput { up() }
    }
}
