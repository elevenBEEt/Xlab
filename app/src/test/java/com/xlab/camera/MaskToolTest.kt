package com.xlab.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Join
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.render.Edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Masks: the strips at both edges of the photo, the handles on it, and the sliders below. */
@RunWith(RobolectricTestRunner::class)
class MaskToolTest : EditorOnScreen() {
    private fun there(name: String) = rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty()
    private fun button(name: String) = rule.onNodeWithContentDescription(name)
    private fun press(name: String) { button(name).performScrollTo().performClick(); rule.waitForIdle() }
    private fun choose(name: String) { rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab).not()).performClick(); rule.waitForIdle() }
    private fun add(kind: String) { press("New mask"); choose(kind) }
    private fun part(how: String, kind: String) { press("Add or take away"); choose(how); choose(kind) }
    private fun more(what: String) { press(rule.onNode(hasContentDescription("More about", substring = true)).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].first()); rule.onNodeWithText(what).performScrollTo().performClick(); rule.waitForIdle() }
    private fun section(name: String) { rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performScrollTo().performClick(); rule.waitForIdle() }
    private fun action(name: String) = rule.runOnUiThread { photo.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == name }.action() }.also { rule.waitForIdle() }
    private val mask get() = edit.masks.single()
    private fun TouchInjectionScope.at(x: Float, y: Float) = Offset(width * x, height * y)
    private fun TouchInjectionScope.go(from: Offset, to: Offset) { down(from); for (k in 1..8) moveTo(from + (to - from) * (k / 8f)); up() }
    private fun undo() { button("Undo").performClick(); rule.waitForIdle() }

    @Test fun aMaskIsMadeShapedAndChangesOnlyItsPart() {
        show()
        tool("Masks")
        rule.onNodeWithText("Tap the plus to add one", substring = true).assertIsDisplayed()
        // nothing to change yet
        rule.onNodeWithText("Light").assertIsNotEnabled()
        add("Radial")
        assertEquals(listOf("Mask 1"), edit.masks.map { it.name })
        assertEquals(1, steps)
        picture("mask-radial")
        section("Light")
        assertTrue(!there("New piece") && !there("Feather"))
        slide("Exposure", -1.5f)
        rule.waitForIdle()
        assertEquals(-1.5f, mask.adjust.exposure, 0f)
        assertEquals(Adjust(), edit.adjust)
        picture("mask-light")
        // a swipe over the photo belongs to the mask as well
        on { go(at(0.3f, 0.5f), at(0.4f, 0.5f)) }
        assertTrue("${mask.adjust.exposure}", mask.adjust.exposure > -1.45f && mask.adjust.exposure < 0f)
        assertEquals(Adjust(), edit.adjust)
        section("Color")
        slide("Hue", 0.5f)
        assertEquals(0.5f, mask.adjust.hue, 0f)
        section("Color")
        assertTrue(there("Color is changed") && there("Light is changed") && !there("Detail is changed"))
        button("Done").performClick()
        rule.waitForIdle()
        assertTrue(there("Masks is changed"))
    }

    @Test fun theHandlesOfARadial() {
        show()
        tool("Masks")
        add("Radial")
        val v = mask.pieces[0].v
        assertEquals(0.5f, v[0], 0.001f)
        // its middle, its right edge, its lower edge and the arrow between them. The photo is 4 to 3
        on { go(at(0.5f, 0.5f), at(0.6f, 0.5f)) }
        assertEquals(0.6f, mask.pieces[0].v[0], 0.01f)
        assertEquals(0.5f, mask.pieces[0].v[1], 0.01f)
        undo()
        assertEquals(v, mask.pieces[0].v)
        on { go(at(0.7f, 0.5f), at(0.8f, 0.6f)) }
        assertEquals(listOf(0.3f, 0.2f, 0f), mask.pieces[0].v.slice(2..4).map { Math.round(it * 100) / 100f })
        undo()
        on { val q = if (width > height) height.toFloat() / width else 1f; go(at(0.5f, 0.5f + 0.2f / q), at(0.5f, 0.5f + 0.3f / q)) }
        assertEquals(listOf(0.2f, 0.3f, 0f), mask.pieces[0].v.slice(2..4).map { Math.round(it * 100) / 100f })
        undo()
        on { val q = if (width > height) height.toFloat() / width else 1f; val r = 0.28f * 0.7071f; go(at(0.5f + r, 0.5f + r / q), at(0.5f - r, 0.5f + r / q)) }
        assertEquals(90f, mask.pieces[0].v[4], 3f)
        assertEquals(0.2f, mask.pieces[0].v[2], 0f)
        undo()
        // a second finger looks closer, and is no change
        val before = steps
        on { down(0, at(0.45f, 0.5f)); down(1, at(0.55f, 0.5f)); for (k in 1..5) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(20f, 0f)) }; up(0); up(1) }
        assertEquals(before, steps)
        assertTrue(part != null)
    }

    @Test fun aLinearAndItsStepsForTalkBack() {
        show(PhotoEdit(cut = Edit(quarter = 1)))
        tool("Masks")
        add("Linear")
        picture("mask-linear")
        // it goes from top to bottom on the screen, also when the photo was turned
        val v = mask.pieces[0].v
        assertEquals(v[1], v[3], 0.01f)
        assertTrue(kotlin.math.abs(v[0] - v[2]) > 0.3f)
        for (name in listOf("Move it left", "Move it right", "Move it up", "Move it down", "Make it larger", "Make it smaller", "Turn it")) {
            val was = mask.pieces[0].v
            val n = steps
            action(name)
            assertTrue(name, was != mask.pieces[0].v)
            assertEquals(name, n + 1, steps)
        }
    }

    @Test fun aBrushPaintsErasesAndItsNumbersAreDragged() {
        show()
        tool("Masks")
        add("Brush")
        fun strokes() = mask.pieces[0].strokes
        on { go(at(0.3f, 0.4f), at(0.7f, 0.4f)) }
        assertEquals(1, strokes().size)
        assertEquals(0.3f, strokes()[0].points.first().x, 0.01f)
        assertEquals(0.7f, strokes()[0].points.last().x, 0.01f)
        assertEquals(0.06f, strokes()[0].size, 1e-4f)
        // up is more, and it says so meanwhile
        button("Size").performTouchInput { down(center); moveBy(Offset(0f, -viewConfiguration.touchSlop - 1f)); moveBy(Offset(0f, -40.dp.toPx())) }
        rule.waitForIdle()
        assertTrue(rule.onAllNodes(hasText("Size  ", substring = true)).fetchSemanticsNodes().isNotEmpty())
        picture("mask-brush")
        button("Size").performTouchInput { up() }
        rule.waitForIdle()
        press("Eraser")
        on { go(at(0.5f, 0.3f), at(0.5f, 0.6f)) }
        assertTrue(strokes()[1].erase && strokes()[1].size > 0.07f)
        undo()
        assertEquals(1, strokes().size)
        slide("Flow", 0.5f)
        more("Stay on one color")
        press("Eraser")
        on { click(at(0.2f, 0.2f)) }
        assertTrue(strokes()[1].auto && !strokes()[1].erase && strokes()[1].flow == 0.5f)
        action("Paint the middle of the photo")
        assertEquals(3, strokes().size)
        // a finger that only looks closer paints nothing
        on { down(0, at(0.4f, 0.5f)); down(1, at(0.6f, 0.5f)); for (k in 1..5) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(20f, 0f)) }; up(0); up(1) }
        assertEquals(3, strokes().size)
    }

    /** It is as large under the finger as before, so it paints finer in the photo. */
    @Test fun lookingCloserMakesTheBrushFiner() {
        show()
        tool("Masks")
        add("Brush")
        on { down(0, at(0.45f, 0.5f)); down(1, at(0.55f, 0.5f)); for (k in 1..10) { moveBy(0, Offset(-width * 0.02f, 0f)); moveBy(1, Offset(width * 0.02f, 0f)) }; up(0); up(1) }
        on { go(at(0.45f, 0.5f), at(0.55f, 0.5f)) }
        val s = mask.pieces[0].strokes.single()
        assertTrue("${s.size}", s.size < 0.03f)
        // the way is shorter in the photo by as much as the brush is smaller
        assertEquals(0.1f * s.size / 0.06f, s.points.last().x - s.points.first().x, 0.01f)
    }

    @Test fun aNewMaskTakesTheFirstFreeName() {
        show()
        tool("Masks")
        repeat(3) { add("Radial") }
        press("Mask 2")
        more("Delete the mask")
        add("Linear")
        assertEquals(listOf("Mask 1", "Mask 3", "Mask 2"), edit.masks.map { it.name })
    }

    /** The notes of a photo hold only so much. A stroke that would never be saved is not taken, and it says why. */
    @Test fun aPhotoFullOfStrokesTakesNoMore() {
        val points = List(1_500) { com.xlab.core.edit.Spot((it % 50) / 50f, (it / 50) / 30f) }
        val many = List(12) { com.xlab.core.edit.Stroke(points, 0.005f) }
        show(PhotoEdit(masks = listOf(Mask("Full", listOf(Piece(PieceKind.BRUSH, strokes = many))))))
        tool("Masks")
        press("Full")
        on { go(at(0.3f, 0.4f), at(0.7f, 0.4f)) }
        assertEquals(12, mask.pieces[0].strokes.size)
        rule.onNodeWithText("no room for more brush strokes", substring = true).assertIsDisplayed()
    }

    @Test fun brightnessAndColorAreTapped() {
        show()
        tool("Masks")
        add("Brightness")
        on { click(at(0.5f, 0.1f)) }
        val v = mask.pieces[0].v
        assertTrue("$v", v[0] < v[1] && v[1] < v[2] && v[2] < v[3])
        slide("From", 0.9f)
        rule.waitForIdle()
        assertTrue("${mask.pieces[0].v}", mask.pieces[0].v[1] == 0.9f && mask.pieces[0].v[2] >= 0.9f)
        add("Color")
        assertEquals(2, edit.masks.size)
        repeat(7) { k -> on { click(at(0.1f + 0.1f * k, 0.2f + 0.1f * k)) } }
        // the first number is the range, and then at most five colors
        assertEquals(1 + 5 * 3, edit.masks[1].pieces[0].v.size)
        picture("mask-color")
        slide("Range", 0.6f)
        assertEquals(0.6f, edit.masks[1].pieces[0].v[0], 0f)
    }

    @Test fun partsAreAddedTakenAwayInvertedAndDeleted() {
        show()
        tool("Masks")
        add("Linear")
        part("Take away from it", "Radial")
        part("Keep only where both are", "Brightness")
        assertEquals(listOf(Join.ADD, Join.SUBTRACT, Join.INTERSECT), mask.pieces.map { it.join })
        picture("mask-parts")
        press("Part 2, Radial, taken away")
        press("Invert this part")
        assertEquals(listOf(false, true, false), mask.pieces.map { it.inverted })
        press("Delete this part")
        assertEquals(listOf(PieceKind.LINEAR, PieceKind.LIGHT), mask.pieces.map { it.kind })
        // a second tap on the mask folds its parts away
        press("Mask 1")
        assertTrue(!there("Part 1, Linear"))
        press("Mask 1")
        assertTrue(there("Part 1, Linear"))
        press("Part 1, Linear")
        press("Delete this part")
        press("Delete this part")
        // nothing was left of it
        assertEquals(emptyList<Mask>(), edit.masks)
        rule.onNodeWithText("Light").assertIsNotEnabled()
        undo()
        assertEquals(1, edit.masks.size)
    }

    @Test fun theMenuOfAMask() {
        show(PhotoEdit(masks = listOf(Mask("Sky", listOf(Piece(PieceKind.LINEAR, listOf(0.5f, 0.2f, 0.5f, 0.6f))), Adjust(exposure = -1f)))))
        tool("Masks")
        press("Sky")
        fun names() = edit.masks.map { it.name }
        more("Duplicate and invert")
        assertEquals(listOf("Sky", "Sky copy"), names())
        assertEquals(listOf(false, true), edit.masks.map { it.inverted })
        more("Move up")
        assertEquals(listOf("Sky copy", "Sky"), names())
        more("Hide")
        assertEquals(listOf(false, true), edit.masks.map { it.shown })
        more("Show again")
        more("Delete the mask")
        assertEquals(listOf("Sky"), names())
        press("Sky")
        more("Rename")
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Sky"), names())
        section("Light")
        slide("Amount", 0.4f)
        assertEquals(0.4f, mask.amount, 0f)
        tap("Reset")
        rule.waitForIdle()
        // the amount is no slider of the light
        assertEquals(0f, mask.adjust.exposure, 0f)
        assertEquals(0.4f, mask.amount, 0f)
    }

    @Test fun theCrossLeavesTheMasksAsTheyWere() {
        val one = PhotoEdit(masks = listOf(Mask("Sky", listOf(Piece(PieceKind.LINEAR, listOf(0.5f, 0.2f, 0.5f, 0.6f))), Adjust(exposure = -1f))))
        show(one)
        tool("Masks")
        add("Radial")
        button("Leave it as it was").performClick()
        rule.waitForIdle()
        assertEquals(one, edit)
        undo()
        assertEquals(2, edit.masks.size)
        // a step back can take away the mask that is open
        tool("Masks")
        press("Mask 1")
        section("Light")
        undo()
        assertEquals(one, edit)
        assertTrue(!there("Exposure"))
    }

    /** Red shows what is covered while a finger shapes it, and is gone once the photo is looked at. */
    @Test fun theRedComesAndGoes() {
        fun red(): Float {
            repeat(4) { Thread.sleep(60); rule.waitForIdle() }
            val b = photo.getBoundsInRoot()
            val pixels = rule.onRoot().captureToImage().asAndroidBitmap()
            val scale = pixels.width / rule.onRoot().getBoundsInRoot().right.value
            val v = pixels.getPixel(((b.left + (b.right - b.left) * 0.5f).value * scale).toInt() + 40, ((b.top + (b.bottom - b.top) * 0.45f).value * scale).toInt())
            return ((v shr 16 and 255) - (v and 255)) / 255f
        }
        show()
        tool("Masks")
        val plain = red()
        add("Radial")
        assertTrue("it changes nothing yet, so it is shown", red() > plain + 0.15f)
        section("Light")
        assertEquals(plain, red(), 0.02f)
        slide("Contrast", 0.02f)
        section("Light")
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(plain, red(), 0.03f)
        photo.performTouchInput { down(center); moveBy(Offset(20f, 0f)) }
        rule.waitForIdle()
        assertTrue(red() > plain + 0.15f)
        photo.performTouchInput { up() }
        rule.waitForIdle()
        assertTrue("it stays for a moment", red() > plain + 0.15f)
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(plain, red(), 0.03f)
        more("Always show it in red")
        assertTrue(red() > plain + 0.15f)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun aSmallScreenIsEnough() = fits("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theLargestTextFits() = fits("largest")

    private fun fits(name: String) {
        show()
        tool("Masks")
        add("Brush")
        for (n in listOf("Size", "Feather", "Flow", "Eraser", "Invert this part", "Delete this part", "New mask", "Mask 1", "Add or take away", "More about Mask 1")) button(n).performScrollTo().assertIsDisplayed()
        for (n in listOf("Leave it as it was", "Done")) button(n).assertIsDisplayed()
        picture("mask-$name")
        section("Light")
        for (n in listOf("Amount", "Exposure", "New mask", "Mask 1")) button(n).performScrollTo().assertIsDisplayed()
        picture("mask-$name-light")
        assertTrue(photo.getBoundsInRoot().let { it.bottom - it.top } > 80.dp)
    }
}
