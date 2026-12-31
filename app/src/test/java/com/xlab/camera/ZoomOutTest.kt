package com.xlab.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Two fingers make the photo smaller wherever someone is in the editor, and it stays like that until they want it otherwise. */
@RunWith(RobolectricTestRunner::class)
class ZoomOutTest : EditorOnScreen() {
    private val everywhere = listOf("Presets", "Crop", "Light", "Color", "Effects", "Detail", "Extras", "Curve", "Mixer", "Grading", "Masks")

    @Test fun everyToolCanBeZoomedOutAndNothingIsChangedByIt() {
        show()
        assertEquals(1f, close(), 0f)
        pinch(0.5f)
        assertEquals("with no tool open", 0.5f, close(), 0.03f)
        picture("small-none")
        twice(seen(0.5f, 0.5f))
        assertEquals(1f, close(), 0f)
        for (name in everywhere) {
            tool(name)
            pinch(0.5f)
            assertEquals(name, 0.5f, close(), 0.03f)
            pinch(0.2f)
            assertEquals(name, 0.25f, close(), 0.01f)
            assertEquals("$name asks for nothing sharper", null, part)
            picture("small-$name")
            // back by hand: nearly the usual size is the usual size
            pinch(3.7f)
            assertEquals(name, 1f, close(), 0f)
            pinch(3f)
            assertTrue(name, close() > 2f)
            pinch(0.1f)
            assertTrue(name, close() < 0.5f)
            pinch(1f / close() * 0.93f)
            assertEquals(name, 1f, close(), 0f)
            assertEquals("$name changed something", PhotoEdit() to 0, edit to steps)
        }
    }

    @Test fun theSizeStaysFromToolToTool() {
        show()
        tool("Light")
        pinch(0.5f)
        val was = close()
        for (name in everywhere - "Crop") {
            tool(name)
            assertEquals(name, was, close(), 0.001f)
        }
        // but for the frame, which has to be seen as it is
        tool("Crop")
        assertEquals(1f, close(), 0f)
    }

    /** A small photo can be moved out of the way, and never out of sight. */
    @Test fun aSmallPhotoIsMovedWithTwoFingers() {
        show()
        tool("Light")
        pinch(0.4f)
        val middle = seen(0.5f, 0.5f)
        val wide = seen(1f, 0.5f).x - seen(0f, 0.5f).x
        fun move(by: Offset) { val c = seen(0.5f, 0.5f); root { down(0, c - Offset(80f, 0f)); down(1, c + Offset(80f, 0f)); for (k in 1..10) { moveBy(0, by / 10f); moveBy(1, by / 10f) }; up(0); up(1) } }
        move(Offset(120f, 90f))
        assertEquals(middle.x + 120f, seen(0.5f, 0.5f).x, 25f)
        assertEquals(middle.y + 90f, seen(0.5f, 0.5f).y, 25f)
        for (k in 1..4) move(Offset(-400f, -400f))
        assertEquals("its edge at the edge of the screen", 0f, seen(0f, 0f).x, 2f)
        assertEquals(wide, seen(1f, 0.5f).x - seen(0f, 0.5f).x, 1f)
        twice(seen(0.5f, 0.5f))
        assertEquals(middle.x, seen(0.5f, 0.5f).x, 0.5f)
    }

    /** One finger still belongs to the tool, however small the photo is. */
    @Test fun oneFingerStillWorksOnASmallPhoto() {
        show()
        tool("Light")
        pinch(0.4f)
        val c = seen(0.5f, 0.5f)
        root { down(c - Offset(150f, 0f)); for (k in 1..15) moveBy(Offset(20f, 0f)); up() }
        assertTrue("${edit.adjust}", edit.adjust.exposure > 0.3f)
        assertTrue(close() < 0.5f)
        val before = edit
        tool("Curve")
        root { down(rule.onNodeWithContentDescription("Curve", substring = true).fetchSemanticsNode().boundsInRoot.center); for (k in 1..5) moveBy(Offset(0f, -20f)); up() }
        assertTrue(edit != before)
    }

    /** Both of the curve's fields let go of what the first finger had begun. */
    @Test fun aSecondFingerOnTheCurveTakesBackTheFirst() {
        show()
        tool("Curve")
        fun spread() {
            val c = rule.onNodeWithContentDescription("Curve", substring = true).fetchSemanticsNode().boundsInRoot.center
            root { down(0, c); for (k in 1..6) moveBy(0, Offset(10f, -25f)) }
            root { down(1, c + Offset(200f, 0f)); for (k in 1..8) { moveBy(0, Offset(6f, 0f)); moveBy(1, Offset(-6f, 0f)) }; up(1); moveBy(0, Offset(0f, 90f)); up(0) }
        }
        for (k in 1..2) {
            spread()
            assertEquals(PhotoEdit() to 0, edit to steps)
            assertTrue("${close()}", close() < 0.95f)
            if (k == 1) { pinch(1f / close() * 0.95f); tap("Red") }
        }
    }

    /** A mask that would not be seen comes before the size someone chose, and any other mask does not. */
    @Test fun aChosenSizeStaysForAMaskThatIsSeen() {
        fun circle(name: String, r: Float) = Mask(name, listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, r, r, 0f, 0.5f))))
        show(PhotoEdit(masks = listOf(circle("Small", 0.2f), circle("Large", 1.8f))))
        tool("Masks")
        pinch(0.6f)
        val was = close()
        rule.onNodeWithContentDescription("Small").performClick()
        rule.waitForIdle()
        assertEquals(was, close(), 0.001f)
        rule.onNodeWithContentDescription("Large").performClick()
        rule.waitForIdle()
        assertTrue("${close()}", close() < was - 0.1f)
        assertTrue(rule.onAllNodesWithContentDescription("Large").fetchSemanticsNodes().isNotEmpty())
    }

    /** A brush paints with the first dab already, so two quick ones are two strokes and no size. */
    @Test fun twoQuickDabsPaintAndDoNotZoom() {
        show(PhotoEdit(masks = listOf(Mask("B", listOf(Piece(PieceKind.BRUSH))))))
        tool("Masks")
        rule.onNodeWithContentDescription("B").performClick()
        rule.waitForIdle()
        pinch(0.5f)
        val was = close()
        // the screen is drawn in between, as it is on a phone
        repeat(2) { root { advanceEventTime(60); down(seen(0.4f, 0.4f)); advanceEventTime(30); up() } }
        assertEquals(2, edit.masks[0].pieces[0].strokes.size)
        assertEquals(was, close(), 0f)
    }

    /** Only from below does it snap. A photo someone looks at a little closer stays that close. */
    @Test fun aLittleCloserStaysALittleCloser() {
        show()
        tool("Light")
        pinch(1.2f)
        assertTrue("${close()}", close() in 1.1f..1.3f)
    }

    @Test fun aChosenSizeStaysAfterTheShapeOfAMask() {
        show(PhotoEdit(masks = listOf(Mask("Small", listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.2f, 0f, 0.5f)))))))
        tool("Masks")
        rule.onNodeWithContentDescription("Small").performClick()
        rule.waitForIdle()
        pinch(0.5f)
        val was = close()
        tool("Light")
        assertEquals(was, close(), 0.001f)
    }
}
