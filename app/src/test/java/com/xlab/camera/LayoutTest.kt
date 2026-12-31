package com.xlab.camera

import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.render.Edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The two rows of the editor, what folds away, and what stays in its place. */
@RunWith(RobolectricTestRunner::class)
class LayoutTest : EditorOnScreen() {
    private fun tab(name: String) = rule.onNode((hasText(name).let { t -> SemanticsMatcher(name) { t.matches(it) || hasContentDescription(name).matches(it) } }) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))
    private fun there(name: String) = rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty()

    @Test fun aSecondTapFoldsAToolAwayAndThePhotoGetsItsRoom() {
        show()
        val whole = photo.getBoundsInRoot().bottom
        tab("Edit").performClick()
        assertTrue(there("Exposure"))
        assertTrue("${photo.getBoundsInRoot().bottom} $whole", photo.getBoundsInRoot().bottom < whole)
        // its sliders fold, and its row stays
        tab("Light").performClick()
        assertTrue(!there("Exposure"))
        tab("Color").performClick()
        assertTrue(there("Warmth"))
        tab("Edit").performClick()
        assertTrue(!there("Warmth"))
        assertEquals(whole, photo.getBoundsInRoot().bottom)
        // it opens where it was
        tab("Edit").performClick()
        assertTrue(there("Warmth"))
        // and the same for whoever cannot see it
        tab("Color").performSemanticsAction(SemanticsActions.Collapse)
        rule.waitForIdle()
        assertTrue(!there("Warmth"))
        tab("Light").assertIsDisplayed()
        tab("Edit").performSemanticsAction(SemanticsActions.Collapse)
        rule.waitForIdle()
        tab("Light").assertDoesNotExist()
        tool("Presets")
        assertTrue(photo.getBoundsInRoot().bottom < whole)
        tab("Presets").performSemanticsAction(SemanticsActions.Collapse)
        rule.waitForIdle()
        assertEquals(whole, photo.getBoundsInRoot().bottom)
    }

    @Test fun thePhotoStaysWhereItIsFromToolToTool() = still()
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun thePhotoStaysOnASmallScreen() = still()
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun thePhotoStaysWithTheLargestText() = still()

    private fun still() {
        show()
        tool("Presets")
        val at = photo.getBoundsInRoot()
        for (name in listOf("Light", "Color", "Mixer", "Grading", "Vignette", "Noise", "Extras")) {
            tool(name)
            val now = photo.getBoundsInRoot()
            assertTrue("$name $now was $at", listOf(now.left - at.left, now.top - at.top, now.bottom - at.bottom).all { it in (-1.5).dp..1.5.dp })
        }
        // below the buttons at the top and a little smaller, so a finger finds the corners
        tool("Crop")
        val now = photo.getBoundsInRoot()
        assertTrue("$now was $at", now.top >= 38.dp + 52.dp && now.left >= 23.dp && now.right - now.left > (at.right - at.left) * 0.8f)
    }

    @Test fun aCropIsKeptOrLeftAsIfNothingWasTried() {
        show(PhotoEdit(adjust = Adjust(contrast = 0.2f), cut = Edit(zoom = 1.3f)))
        tool("Crop")
        slide("Straighten", 3f)
        tap("Turn")
        rule.onNodeWithContentDescription("Leave it as it was").performClick()
        rule.waitForIdle()
        assertEquals(PhotoEdit(adjust = Adjust(contrast = 0.2f), cut = Edit(zoom = 1.3f)), edit)
        assertTrue(!there("Straighten"))
        tool("Crop")
        slide("Straighten", 3f)
        rule.onNodeWithContentDescription("Done").performClick()
        rule.waitForIdle()
        assertEquals(3f, edit.cut.angle, 0f)
        // looking and leaving is no step
        val before = steps
        tool("Crop")
        rule.onNodeWithContentDescription("Leave it as it was").performClick()
        assertEquals(before, steps)
    }

    @Test fun backKeepsTheCropAndDoesNotLeaveTheEditor() {
        show()
        tool("Crop")
        slide("Straighten", 3f)
        back()
        rule.waitForIdle()
        assertTrue(!there("Straighten"))
        assertEquals(3f, edit.cut.angle, 0f)
    }

    private fun back() = rule.runOnUiThread { (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity.let { it as androidx.activity.ComponentActivity }.onBackPressedDispatcher.onBackPressed() }

    @Test fun backAndTheButtonOfEditLeadOutOfTheMixer() {
        show()
        for (button in listOf(false, true)) {
            tool("Mixer")
            if (button) tab("Edit").performClick() else back()
            rule.waitForIdle()
            assertTrue(there("Warmth") && !there("Hue"))
        }
    }

    /** A finger still holds a slider while another one opens a tool. */
    @Test fun aSliderThatIsCutOffIsAStepOfItsOwn() {
        show()
        tool("Light")
        rule.onNodeWithContentDescription("Exposure").performTouchInput { down(center); repeat(8) { moveBy(Offset(width * 0.03f, 0f)) } }
        rule.waitForIdle()
        assertEquals(1, steps)
        tab("Color").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        photo.performTouchInput { up() }
        tool("Light")
        slide("Exposure", -1f)
        assertEquals(2, steps)
    }

    private fun menu(what: String) {
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText(what).performClick()
        rule.waitForIdle()
    }

    @Test fun copyingOffersTheShapeAndTheExtrasOnceTheyWereChanged() {
        taken = PhotoEdit(cut = Edit(shape = "4:3"))
        show(PhotoEdit(cut = Edit(shape = "1:1"), extras = com.xlab.core.render.Extras(border = "white")))
        menu("Copy settings")
        for (name in listOf("Crop", "Extras")) rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertIsDisplayed()
        rule.onNodeWithText("Light").assertDoesNotExist()
    }

    @Test fun aStepBackSaysWhatItChanged() {
        show()
        tool("Light")
        slide("Contrast", 0.5f)
        tool("Crop")
        slide("Straighten", 3f)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Straighten undone").assertIsDisplayed()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Contrast undone").assertIsDisplayed()
        rule.onNodeWithContentDescription("Redo").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Contrast redone").assertIsDisplayed()
        // and then it leaves the photo free
        rule.mainClock.advanceTimeBy(2_000)
        rule.waitForIdle()
        rule.onNodeWithText("Contrast redone").assertDoesNotExist()
    }

    @Test fun theMenuCopiesGoesBackAndShowsTheHistogram() {
        show()
        rule.onNodeWithContentDescription("More").performClick()
        // only what there is something for
        for (name in listOf("Paste settings", "Same as last photo", "Back to how it opened", "Back to how it was taken")) rule.onNodeWithText(name).assertDoesNotExist()
        rule.onNodeWithText("Show histogram").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Histogram").assertIsDisplayed()
        tool("Light")
        slide("Contrast", 0.5f)
        tool("Crop")
        slide("Straighten", 3f)
        picture("menu-histogram")
        menu("Copy settings")
        picture("menu-copy")
        // the crop is offered, but only taken when someone says so
        rule.onNode(hasText("Crop") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).assertIsOff()
        rule.onNodeWithText("Copy").performClick()
        rule.waitForIdle()
        assertEquals(setOf(com.xlab.core.edit.Share.LIGHT), copied)
        menu("Paste settings")
        assertEquals(1, pasted)
        menu("Back to how it opened")
        assertEquals(PhotoEdit(), edit)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(3f, edit.cut.angle, 0f)
        menu("Hide histogram")
        assertTrue(!there("Histogram"))
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theTopFitsTheLargestText() {
        show(PhotoEdit(adjust = Adjust(contrast = 0.3f)))
        change(PhotoEdit())
        for (name in listOf("Close the editor", "Undo", "Redo", "More", "Save copy")) rule.onNodeWithContentDescription(name).assertIsDisplayed()
        assertTrue(rule.onNodeWithContentDescription("Save copy").getBoundsInRoot().right <= 360.dp)
        rule.onNodeWithContentDescription("More").performClick()
        for (name in listOf("Copy settings", "Show histogram")) rule.onNodeWithText(name).assertIsDisplayed()
        picture("menu-largest")
    }

    @Test fun oneAutoForLightAndColorIsOneStep() {
        show()
        tool("Light")
        slide("Contrast", 0.3f)
        rule.onNode(hasText("Auto") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        rule.waitForIdle()
        assertTrue("${edit.adjust}", edit.adjust.temperature != 0f && edit.adjust.copy(temperature = 0f, tint = 0f, contrast = 0f) != Adjust())
        assertEquals(2, steps)
    }

    @Test fun dotsTellWhatWasChanged() {
        show(PhotoEdit("gold", adjust = Adjust(grain = 0.3f, curves = com.xlab.core.edit.Curves(red = listOf(0f to 0.1f, 1f to 1f))), cut = Edit(vertical = 0.2f)))
        for (name in listOf("Presets", "Crop", "Edit")) assertTrue(name, there("$name is changed"))
        tool("Effects")
        assertEquals(listOf(true, false, true, false), listOf("Light", "Color", "Effects", "Detail").map { there("$it is changed") })
        assertEquals(listOf(false, false, true), listOf("Look", "Vignette", "Grain").map { there("$it is changed") })
        tool("Crop")
        assertEquals(listOf(false, true), listOf("Shape", "Perspective").map { there("$it is changed") })
    }

    /** The open one has none, as it shows what was changed itself. */
    private fun dots() = listOf("Presets", "Crop", "Edit", "Light", "Color", "Effects", "Detail", "Extras").filter { there("$it is changed") }

    /** The camera can already have given the photo a shape and a border. */
    @Test fun aShapeAndABorderHaveTheirDots() {
        taken = PhotoEdit(cut = Edit(shape = "16:9"), extras = com.xlab.core.render.Extras(border = "white"))
        show(taken)
        tool("Light")
        assertEquals(emptyList<String>(), dots())
        change(edit.copy(extras = com.xlab.core.render.Extras()))
        assertEquals(listOf("Extras"), dots())
        change(taken)
        tool("Crop")
        assertTrue(!there("Shape is changed"))
        tap("1:1")
        rule.waitForIdle()
        assertTrue(there("Shape is changed") && !there("Perspective is changed"))
        rule.onNodeWithContentDescription("Done").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Crop"), dots())
    }

    @Test fun theDotIsWhereTheToolIs() {
        show()
        tool("Light")
        for ((name, a) in listOf(
            "Color" to Adjust(grading = com.xlab.core.edit.Grading(all = com.xlab.core.edit.Shade(100f, 0.4f))),
            "Color" to Adjust(grey = true),
            "Light" to Adjust(regions = com.xlab.core.edit.Regions(darks = 0.2f)),
            "Detail" to Adjust(noise = 0.2f),
        )) {
            change(PhotoEdit(adjust = a))
            assertEquals("$a", listOf(name), dots())
        }
    }

    private fun change(to: PhotoEdit) {
        rule.runOnUiThread { history = history.put(to, "test").settled() }
        rule.waitForIdle()
    }

    @Test fun drawingALineEndsWithItsPage() {
        show()
        tool("Crop")
        tap("Draw a line")
        tool("Perspective")
        tool("Shape")
        rule.waitForIdle()
        // the finger moves the frame again, and draws nothing
        on { down(centerRight); repeat(8) { moveBy(Offset(-width * 0.03f, width * 0.01f)) }; up() }
        assertEquals(0f, edit.cut.angle, 0f)
        assertEquals(0.76f, edit.cut.wide, 0.01f)
    }

    @Test fun nothingMovesWhileThePhotoIsSaved() {
        show()
        tool("Light")
        fun swipe() = on { down(center); repeat(10) { moveBy(Offset(width * 0.03f, 0f)) }; up() }
        swipe()
        assertTrue(edit.adjust.exposure > 0f)
        val was = edit
        working = true
        rule.waitForIdle()
        swipe()
        assertEquals(was, edit)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun everyButtonIsSeenWithoutScrolling() {
        show()
        for (name in listOf("Presets", "Crop", "Edit")) tab(name).assertIsDisplayed()
        tool("Light")
        for (name in listOf("Light", "Color", "Effects", "Detail", "Extras")) assertTrue(name, tab(name).getBoundsInRoot().let { it.left >= 0.dp && it.right <= 360.dp })
        rule.onNodeWithText("Auto").assertIsDisplayed()
        // the whole wheel, not half of it
        tool("Grading")
        rule.onNodeWithContentDescription("Shadows color wheel").let { w -> assertTrue("${w.getBoundsInRoot()}", w.getBoundsInRoot().let { it.bottom - it.top > 90.dp }) }
    }

    /** Who taps Undo quickly must not hit Redo, which comes with the first step back. */
    @Test fun undoStaysUnderTheFinger() {
        show()
        assertTrue(!there("Undo") && !there("Redo"))
        change(PhotoEdit(adjust = Adjust(contrast = 0.3f)))
        val place = rule.onNodeWithContentDescription("Undo").getBoundsInRoot()
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.waitForIdle()
        assertEquals(place, rule.onNodeWithContentDescription("Undo").getBoundsInRoot())
        assertTrue(there("Redo"))
    }

    /** Behind the three dots, and only when there is something to set back. It takes back its own tool and nothing else. */
    @Test fun resetIsForTheOpenToolOnly() {
        val all = Adjust(
            exposure = 0.5f, temperature = 0.3f, texture = 0.2f, sharpness = 0.4f, mixer = Adjust().mixer.mapIndexed { i, m -> if (i == 0) m.copy(hue = 0.2f) else m },
            grading = com.xlab.core.edit.Grading(all = com.xlab.core.edit.Shade(100f, 0.4f)), curves = com.xlab.core.edit.Curves(all = listOf(0f to 0.1f, 1f to 1f)),
        )
        val start = PhotoEdit("gold", adjust = all, cut = Edit(angle = 3f))
        show(start)
        fun offered(): Boolean {
            rule.onNodeWithContentDescription("More").performClick()
            rule.waitForIdle()
            return rule.onAllNodes(hasText("Reset")).fetchSemanticsNodes().isNotEmpty()
        }
        val left = mapOf(
            "Light" to start.copy(adjust = all.copy(exposure = 0f)), "Color" to start.copy(adjust = all.copy(temperature = 0f)), "Effects" to start.copy(adjust = all.copy(texture = 0f)),
            "Detail" to start.copy(adjust = all.copy(sharpness = Adjust().sharpness)), "Mixer" to start.copy(adjust = all.copy(mixer = Adjust().mixer)), "Grading" to start.copy(adjust = all.copy(grading = Adjust().grading)),
            "Curve" to start.copy(adjust = all.copy(curves = Adjust().curves)), "Crop" to start.copy(cut = Edit()), "Presets" to PhotoEdit(cut = start.cut),
        )
        for ((name, to) in left) {
            change(start)
            tool(name)
            assertTrue(name, offered())
            rule.onNodeWithText("Reset").performClick()
            rule.waitForIdle()
            assertEquals(name, to, edit)
            assertTrue("$name has nothing left to set back", !offered())
            rule.onNodeWithText("Copy settings").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Cancel").performClick()
            rule.waitForIdle()
        }
    }
}
