package com.xlab.camera

import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.center
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tool Crop by its touches. */
@RunWith(RobolectricTestRunner::class)
class CropToolTest : EditorOnScreen() {
    @Test fun cropHasItsShapesALineAndThePerspective() {
        show()
        tool("Crop")
        tap("Original")
        assertEquals("full", edit.cut.shape)
        tap("5:4")
        tap("Draw a line")
        // it runs down to the right by 5 degrees
        val s = photo.fetchSemanticsNode().size
        val down = 0.5f * s.width / s.height * kotlin.math.tan(Math.toRadians(5.0)).toFloat()
        on { down(p(0.2f, 0.4f)); moveTo(p(0.4f, 0.45f)); moveTo(p(0.7f, 0.4f + down)) }
        picture("crop-line")
        on { up() }
        assertEquals(-5f, edit.cut.angle, 0.3f)
        // asked for and not wanted after all
        tap("Draw a line")
        tap("Draw a line")
        // a drag moves the frame again
        val before = edit.cut
        on { down(center); moveBy(Offset(width * 0.05f, 0f)); up() }
        assertTrue(edit.cut.x > before.x + 0.02f)
        tap("Reset")
        tool("Perspective")
        rule.onNodeWithContentDescription("Vertical").performScrollTo()
        slide("Vertical", 0.4f)
        slide("Scale", 1.2f)
        assertEquals(0.4f to 1.2f, edit.cut.vertical to edit.cut.scale)
        tap("Cut empty corners")
        assertTrue(!edit.cut.fill)
        picture("crop")
        tap("Reset")
        // two walls that lean towards each other
        tap("Guided")
        drag(0.2f to 0.9f, 0.22f to 0.5f, 0.25f to 0.1f)
        assertEquals("one line says nothing yet", 0f, edit.cut.vertical, 0f)
        drag(0.8f to 0.9f, 0.78f to 0.5f, 0.75f to 0.1f)
        assertTrue("${edit.cut}", abs(edit.cut.vertical) > 0.1f)
        picture("crop-guided")
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(Edit(shape = "5:4"), edit.cut)
    }

    @Test fun theHouseStandsUprightByItself() {
        show(PhotoEdit(cut = Edit(shape = "full")))
        tool("Perspective")
        tap("Full")
        repeat(20) { Thread.sleep(50); rule.waitForIdle() }
        rule.onNodeWithText("no straight line", substring = true).assertDoesNotExist()
        // it already does
        assertEquals(0f, edit.cut.angle, 0.6f)
        assertEquals(0f, edit.cut.vertical, 0.08f)
    }

    @Test fun aHouseThatLeansIsSetUprightInOneStep() {
        // turned by hand to the right by 6 degrees, so finding its lines has something to do
        source = com.xlab.core.render.turned(source, Edit(angle = 6f, shape = "full"))
        show(PhotoEdit(cut = Edit(shape = "full")))
        tool("Perspective")
        tap("Level")
        rule.waitUntil(20_000) { edit.cut.angle != 0f }
        assertEquals(-6f, edit.cut.angle, 0.7f)
        assertEquals(1, steps)
    }

    private fun corner(from: Pair<Float, Float>, to: Pair<Float, Float>) = drag(from, (from.first + to.first) / 2 to (from.second + to.second) / 2, to)

    @Test fun theFrameIsPulledByItsCornersAndSides() {
        show(PhotoEdit(cut = Edit(shape = "full")))
        val shape = photo.fetchSemanticsNode().size.let { it.width.toFloat() / it.height }
        tool("Crop")
        assertEquals("all of the photo", shape, photo.fetchSemanticsNode().size.let { it.width.toFloat() / it.height }, 0.01f)
        // a chosen shape stays
        corner(0f to 0f, 0.3f to 0.3f)
        assertEquals("full", edit.cut.shape)
        edit.cut.box(600, 450).let { assertEquals(0.3f, it.left, 0.01f); assertEquals(0.3f, it.top, 0.01f); assertEquals(1f, it.right, 0.001f); assertEquals(1f, it.bottom, 0.001f) }
        picture("crop-shape")
        tap("Free")
        assertEquals("free", edit.cut.shape)
        val drawings = drawn
        corner(1f to 1f, 0.8f to 0.9f)
        edit.cut.box(600, 450).let { assertEquals(0.3f, it.left, 0.01f); assertEquals(0.8f, it.right, 0.01f); assertEquals(0.9f, it.bottom, 0.01f) }
        assertEquals("the photo itself stays as it is", drawings, drawn)
        picture("crop-free")
        assertEquals(3, steps)
        // inside it is moved, no further than the edge
        corner(0.5f to 0.6f, 0.4f to 0.6f)
        assertEquals(0.2f, edit.cut.box(600, 450).left, 0.01f)
        corner(0.4f to 0.6f, 0.9f to 0.6f)
        assertEquals(1f, edit.cut.box(600, 450).right, 0.001f)
        // out in the dark there is nothing to hold
        val was = edit
        corner(0.1f to 0.1f, 0.3f to 0.3f)
        assertEquals(was, edit)
        tap("Reset")
        assertEquals(taken.cut, edit.cut)
        // elsewhere only what is kept is shown
        tap("1:1")
        tool("Light")
        assertEquals(1f, photo.fetchSemanticsNode().size.let { it.width.toFloat() / it.height }, 0.01f)
    }

    @Test fun aSideMakesTheShapeFreeAndASecondFingerTakesItBack() {
        show(PhotoEdit(cut = Edit(shape = "1:1")))
        tool("Crop")
        corner(0.875f to 0.4f, 0.7f to 0.4f)
        assertEquals("free", edit.cut.shape)
        assertEquals(0.7f, edit.cut.box(600, 450).right, 0.01f)
        assertEquals(0.125f, edit.cut.box(600, 450).left, 0.01f)
        val was = edit
        on { down(0, p(0.7f, 0.4f)); updatePointerBy(0, Offset(-60f, 0f)); move() }
        assertTrue(edit != was)
        on { down(1, p(0.3f, 0.6f)); updatePointerBy(1, Offset(-60f, 0f)); move(); up(1); up(0) }
        assertEquals(was, edit)
        assertEquals(1, steps)
    }

    /** A finger seldom lands exactly on a corner, and at the edge of the photo it lands beside it as often as on it. */
    @Test fun aCornerIsHeldFromBesideThePhoto() {
        show(PhotoEdit(cut = Edit(shape = "full")))
        tool("Crop")
        tap("Free")
        val d = rule.density.density
        on { down(Offset(-12 * d, -12 * d)); moveBy(Offset(width * 0.1f, height * 0.1f)); moveBy(Offset(width * 0.1f, height * 0.1f)); up() }
        edit.cut.box(600, 450).let { assertEquals(0.2f, it.left, 0.005f); assertEquals(0.2f, it.top, 0.005f) }
    }

    @Test fun theFrameCanBeSetWithoutSeeingIt() {
        show(PhotoEdit(cut = Edit(shape = "full")))
        tool("Crop")
        fun does(name: String) { rule.runOnUiThread { photo.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == name }.action() }; rule.waitForIdle() }
        repeat(2) { does("Cut more off the left") }
        does("Cut more off the bottom")
        edit.cut.box(600, 450).let { assertEquals(0.1f, it.left, 1e-4f); assertEquals(0.95f, it.bottom, 1e-4f); assertEquals(1f, it.right, 1e-4f) }
        does("Move the frame left")
        assertEquals(0.05f, edit.cut.box(600, 450).left, 1e-4f)
        does("Cut less off the bottom")
        assertEquals(1f, edit.cut.box(600, 450).bottom, 1e-4f)
        assertEquals(5, steps)
    }

    /** The white lines that Masking shows lie exactly on the edges of the photo, also when it is cut, set upright and has a border. */
    @Test fun sharpenedEdgesLieWhereTheyAreInThePhoto() {
        // a bright disc in the dark
        val disc = PackedImage(600, 450, IntArray(270_000) { i -> if (kotlin.math.hypot(i % 600 - 330f, i / 600 - 200f) < 60f) PackedImage.pack(0.8f, 0.8f, 0.8f) else PackedImage.pack(0.1f, 0.1f, 0.1f) })
        val adjust = com.xlab.core.edit.Adjust(sharpness = 0.5f, sharpMasking = 0.5f)
        for (cut in listOf(Edit(), Edit(quarter = 1, shape = "1:1", vertical = 0.3f, zoom = 1.2f))) for (border in listOf("none", "white")) {
            val e = PhotoEdit(adjust = adjust, cut = cut, extras = com.xlab.core.render.Extras(border = border))
            val shown = com.xlab.camera.save.showEdited(disc, null, com.xlab.core.edit.bakeEdit(e, com.xlab.core.edit.Films(null, null), 17), e, 1L)
            val edges = com.xlab.camera.save.edgesOf(com.xlab.core.edit.Worked(disc), e)
            assertEquals(shown.width to shown.height, edges.width to edges.height)
            // the middle of what is bright in the photo is the middle of the white ring
            val inside = shown.width / 10 until shown.width * 9 / 10
            fun middle(at: (Int, Int) -> Boolean) = (shown.height / 10 until shown.height * 9 / 10).flatMap { y -> inside.filter { at(it, y) }.map { it to y } }
                .let { all -> (all.minOf { it.first } + all.maxOf { it.first }) / 2f to (all.minOf { it.second } + all.maxOf { it.second }) / 2f }
            val a = middle { x, y -> shown.getPixel(x, y) and 255 > 110 }
            val b = middle { x, y -> edges.getPixel(x, y) ushr 24 > 128 }
            assertEquals("$border $cut", a.first, b.first, 1.5f)
            assertEquals("$border $cut", a.second, b.second, 1.5f)
        }
    }

    /** On a photo that lies on its side, a line drawn upright still means upright as it is seen. */
    @Test fun guidedLinesMeanWhatIsSeenAfterAQuarterTurn() {
        for (quarter in listOf(0, 1)) {
            if (quarter == 0) show() else rule.runOnUiThread { history = com.xlab.core.edit.History(PhotoEdit(cut = Edit(quarter = 1))) }
            rule.waitForIdle()
            tool("Perspective")
            tap("Guided")
            // two walls that lean towards each other at the top
            drag(0.3f to 0.1f, 0.26f to 0.5f, 0.22f to 0.9f)
            drag(0.7f to 0.1f, 0.74f to 0.5f, 0.78f to 0.9f)
            val c = edit.cut
            assertTrue("$c", kotlin.math.abs(c.vertical) > 0.1f)
            assertTrue("$c", kotlin.math.abs(c.angle) < 1.5f && kotlin.math.abs(c.horizontal) < 0.08f)
            tap("Guided")
        }
    }

    @Test fun aPlainWallHasNoLinesAndSaysSo() {
        source = PackedImage(600, 450, IntArray(270_000) { PackedImage.pack(0.5f, 0.5f, 0.5f) })
        show()
        tool("Perspective")
        tap("Auto")
        rule.waitUntil(20_000) { rule.onAllNodesWithText("no straight line", substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(PhotoEdit(), edit)
    }

    /** Two fingers look closer while a line is asked for, and draw none. */
    @Test fun twoFingersDrawNoLineAndAnotherToolForgetsIt() {
        show()
        tool("Crop")
        tap("Draw a line")
        fun seen() = photo.captureToImage().asAndroidBitmap().let { b -> List(2500) { b.getPixel(b.width * (it % 50) / 50, b.height * (it / 50) / 50) } }
        val clean = seen()
        on { down(0, p(0.3f, 0.5f)); updatePointerBy(0, Offset(20f, 0f)); move(); down(1, p(0.6f, 0.5f)); repeat(4) { updatePointerBy(0, Offset(-15f, 0f)); updatePointerBy(1, Offset(15f, 6f)); move() }; up(1); up(0) }
        assertEquals(PhotoEdit(), edit)
        // they made it smaller. Back to the whole photo, which has to look as if nobody had drawn
        on { down(0, p(0.2f, 0.5f)); down(1, p(0.8f, 0.5f)); repeat(8) { updatePointerBy(0, Offset(width * 0.03f, 0f)); updatePointerBy(1, Offset(-width * 0.03f, 0f)); move() }; up(1); up(0) }
        assertTrue(close() < 1f)
        twice(seen(0.5f, 0.5f))
        assertEquals(PhotoEdit() to 1f, edit to close())
        assertEquals(clean, seen())
        tool("Light")
        tool("Crop")
        drag(0.2f to 0.4f, 0.4f to 0.45f, 0.7f to 0.5f)
        assertEquals("the frame is there again", 0f, edit.cut.angle, 0f)
    }

    /** A line is drawn best from close up. After it all of the photo is there again, to cut it. */
    @Test fun afterALineCloseUpAllOfThePhotoIsThereAgain() {
        show()
        tool("Crop")
        tap("Draw a line")
        on { down(0, p(0.45f, 0.5f)); down(1, p(0.55f, 0.5f)); repeat(6) { updatePointerBy(0, Offset(-width * 0.03f, 0f)); updatePointerBy(1, Offset(width * 0.03f, 0f)); move() }; up(1); up(0) }
        org.junit.Assert.assertNotNull(part)
        drag(0.2f to 0.4f, 0.4f to 0.45f, 0.7f to 0.5f)
        assertTrue("${edit.cut}", edit.cut.angle != 0f)
        org.junit.Assert.assertNull(part)
    }

    /** Lines are drawn on all of the photo, so how it was cut before changes nothing about what they mean. */
    @Test fun guidedLinesMeanTheSameOnAPhotoThatIsAlreadyCut() {
        show(PhotoEdit(cut = Edit(shape = "full")))
        fun drawn(): Edit {
            tool("Perspective")
            tap("Guided")
            drag(0.2f to 0.9f, 0.22f to 0.5f, 0.25f to 0.1f)
            drag(0.8f to 0.9f, 0.78f to 0.5f, 0.75f to 0.1f)
            tap("Guided")
            return edit.cut
        }
        val whole = drawn()
        assertTrue("$whole", abs(whole.vertical) > 0.1f)
        rule.runOnUiThread { history = com.xlab.core.edit.History(PhotoEdit(cut = Edit(shape = "free", x = 0.7f, y = 0.35f, wide = 0.4f, high = 0.5f))) }
        rule.waitForIdle()
        val cut = drawn()
        for (get in listOf(Edit::vertical, Edit::horizontal, Edit::angle)) assertEquals("$get", get(whole), get(cut), 0.02f)
    }

    @Test fun cropShowsAllOfAPhotoThatWasLookedAtClosely() {
        show()
        on { doubleClick(center) }
        org.junit.Assert.assertNotNull(part)
        tool("Crop")
        org.junit.Assert.assertNull(part)
    }

    /** Until all of the photo is there, a finger would pull somewhere else than it seems. */
    @Test fun nothingIsPulledBeforeAllOfThePhotoIsThere() {
        wholeLater = true
        show(PhotoEdit(cut = Edit(shape = "1:1")))
        tool("Crop")
        val was = edit
        corner(0.5f to 0.5f, 0.55f to 0.5f)
        assertEquals(was, edit)
        rule.runOnUiThread { whole = true }
        rule.waitForIdle()
        corner(0.5f to 0.5f, 0.55f to 0.5f)
        assertEquals(0.55f, edit.cut.x, 0.01f)
    }

    @Test fun aSmallFrameStillHasAMiddleToMoveItBy() {
        val small = Edit(shape = "free", wide = 42f / 330, high = 42f / 250)
        show(PhotoEdit(cut = small))
        tool("Crop")
        corner(0.5f to 0.5f, 0.6f to 0.6f)
        assertEquals(small.wide to small.high, edit.cut.wide to edit.cut.high)
        assertEquals(0.6f, edit.cut.x, 0.01f)
        // and corners to pull it by
        corner(0.6f - small.wide / 2 to 0.6f - small.high / 2, 0.3f to 0.3f)
        assertEquals(0.3f, edit.cut.box(600, 450).left, 0.01f)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun everythingFitsASmallScreen() = everything("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun everythingFitsTheLargestText() = everything("largest")

    private fun everything(size: String) {
        show()
        tool("Crop")
        picture("crop-$size")
        for (name in listOf("Turn", "7:5", "Draw a line")) tap(name)
        rule.onNodeWithContentDescription("Straighten").performScrollTo().assertIsDisplayed()
        tool("Perspective")
        picture("perspective-$size")
        for (name in listOf("Guided", "Cut empty corners")) tap(name)
        assertEquals(1, edit.cut.quarter)
        assertEquals("7:5", edit.cut.shape)
        for (name in listOf("Vertical", "Horizontal", "Distortion", "Aspect", "Scale", "Move X", "Move Y")) rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed()
        photo.assertIsDisplayed()
    }

    /** The ruler follows the finger, holds on to level, and a second finger has nothing to do with it. */
    @Test fun theRulerFollowsTheFinger() {
        show()
        tool("Crop")
        val ruler = rule.onNodeWithContentDescription("Straighten")
        fun pull(degrees: Float) { ruler.performTouchInput { down(center); val by = degrees * 11f * density / 20; moveBy(Offset(kotlin.math.sign(by) * viewConfiguration.touchSlop, 0f)); repeat(20) { moveBy(Offset(by, 0f)) }; up() }; rule.waitForIdle() }
        pull(4f)
        assertEquals(4f, edit.cut.angle, 0.3f)
        assertEquals(1, steps)
        picture("ruler")
        pull(-3.9f)
        assertEquals("level again", 0f, edit.cut.angle, 0f)
        pull(-30f)
        assertEquals(-15f, edit.cut.angle, 0f)
        ruler.performTouchInput { doubleClick(Offset(centerX, height * 0.7f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0f, edit.cut.angle, 0f)
    }

    /** Lines from before a reset must not count with the next one. */
    @Test fun resetForgetsTheGuides() {
        show()
        tool("Perspective")
        tap("Guided")
        drag(0.3f to 0.2f, 0.32f to 0.5f, 0.34f to 0.8f)
        drag(0.7f to 0.2f, 0.68f to 0.5f, 0.66f to 0.8f)
        assertTrue("${edit.cut}", edit.cut != Edit())
        tap("Reset")
        rule.waitForIdle()
        assertEquals(Edit(), edit.cut)
        drag(0.3f to 0.2f, 0.32f to 0.5f, 0.34f to 0.8f)
        assertEquals("one line says nothing yet", Edit(), edit.cut)
    }

    /** How wide and high the small drawing of 16:9 is, above its word. */
    private fun drawnShape(): Pair<Int, Int> {
        show()
        tool("Crop")
        val b = reach(rule.onNodeWithText("16:9")).captureToImage().asAndroidBitmap()
        val high = with(rule.density) { 36.dp.toPx() }.toInt()
        val on = (0 until high).flatMap { y -> (0 until b.width).filter { x -> b.getPixel(x, y) and 255 > 110 }.map { it to y } }
        return on.maxOf { it.first } - on.minOf { it.first } to on.maxOf { it.second } - on.minOf { it.second }
    }

    @Test fun theShapesOfALyingPhotoLie() = drawnShape().let { (wide, high) -> assertTrue("$wide $high", wide > high * 1.5f) }

    @Test fun theShapesOfAnUprightPhotoStand() {
        source = PackedImage(450, 600, IntArray(270_000))
        drawnShape().let { (wide, high) -> assertTrue("$wide $high", high > wide * 1.5f) }
    }
}
