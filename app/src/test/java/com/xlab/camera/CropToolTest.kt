package com.xlab.camera

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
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
        // a drag frames the photo again
        on { down(center); moveBy(Offset(width * 0.1f, 0f)); moveBy(Offset(width * 0.1f, 0f)); up() }
        assertTrue(framed > 0.1f)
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
        // back to the whole photo, which has to look as if nobody had drawn
        on { down(0, p(0.2f, 0.5f)); down(1, p(0.8f, 0.5f)); repeat(8) { updatePointerBy(0, Offset(width * 0.03f, 0f)); updatePointerBy(1, Offset(-width * 0.03f, 0f)); move() }; up(1); up(0) }
        assertEquals(clean, seen())
        tool("Light")
        tool("Crop")
        drag(0.2f to 0.4f, 0.4f to 0.45f, 0.7f to 0.5f)
        assertEquals("it is framed again", 0f, edit.cut.angle, 0f)
        assertTrue(framed > 0.1f)
    }

    /** A line is drawn best from close up. After it all of the photo is there again, as fingers cut now and can no longer zoom out. */
    @Test fun afterALineCloseUpAllOfThePhotoIsThereAgain() {
        show()
        tool("Crop")
        tap("Draw a line")
        on { down(0, p(0.45f, 0.5f)); down(1, p(0.55f, 0.5f)); repeat(6) { updatePointerBy(0, Offset(-width * 0.03f, 0f)); updatePointerBy(1, Offset(width * 0.03f, 0f)); move() }; up(1); up(0) }
        org.junit.Assert.assertNotNull(part)
        drag(0.2f to 0.4f, 0.4f to 0.45f, 0.7f to 0.5f)
        assertTrue("${edit.cut}", edit.cut.angle != 0f)
        org.junit.Assert.assertNull(part)
        val before = framed
        drag(0.3f to 0.5f, 0.4f to 0.5f, 0.5f to 0.5f)
        assertEquals("as far as the finger", 0.2f, framed - before, 0.04f)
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
}
