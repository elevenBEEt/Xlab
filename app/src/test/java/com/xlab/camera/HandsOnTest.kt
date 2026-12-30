package com.xlab.camera

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.xlab.core.edit.PhotoEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Sliders that take a number, a swipe over the photo, and a finger that rests. */
@RunWith(RobolectricTestRunner::class)
class HandsOnTest : EditorOnScreen() {
    @Test fun aTapOnTheNumberTypesOne() {
        show()
        tool("Light")
        fun type(slider: String, text: String) {
            rule.onNodeWithContentDescription(slider).performScrollTo().performTouchInput { click(centerRight.copy(x = width - 60f)) }
            rule.waitForIdle()
            rule.onNode(hasSetTextAction()).performTextReplacement(text)
            rule.onNodeWithText("Set").performClick()
            rule.waitForIdle()
        }
        type("Contrast", "37")
        assertEquals(0.37f, edit.adjust.contrast, 1e-4f)
        type("Exposure", "-1,25")
        assertEquals(-1.25f, edit.adjust.exposure, 1e-4f)
        type("Contrast", "900")
        assertEquals(1f, edit.adjust.contrast, 0f)
        type("Contrast", "warm")
        assertEquals(1f, edit.adjust.contrast, 0f)
        assertEquals(3, steps)
    }

    @Test fun aSwipeOverThePhotoMovesTheChosenSlider() {
        show()
        tool("Light")
        slide("Shadows", 0.1f)
        on { down(center); repeat(10) { moveBy(Offset(width * 0.03f, 0f)) } }
        rule.onNodeWithText("Shadows  +", substring = true).assertIsDisplayed()
        on { up() }
        assertTrue("${edit.adjust.shadows}", edit.adjust.shadows in 0.2f..0.8f)
        assertEquals(2, steps)
        // down goes to the one below
        on { down(center); repeat(8) { moveBy(Offset(0f, 8.dp.toPx())) }; repeat(6) { moveBy(Offset(-width * 0.05f, 0f)) }; up() }
        assertTrue("${edit.adjust}", minOf(edit.adjust.whites, edit.adjust.blacks) < -0.05f)
        // a second finger looks closer, and the slider stays where it was
        val before = edit
        on {
            down(0, p(0.4f, 0.5f)); repeat(6) { updatePointerBy(0, Offset(-width * 0.03f, 0f)); move() }
        }
        val moved = edit
        assertTrue(moved != before)
        on { down(1, p(0.6f, 0.5f)); repeat(4) { updatePointerBy(0, Offset(-width * 0.03f, 0f)); updatePointerBy(1, Offset(width * 0.03f, 0f)); move() }; up(1); up(0) }
        assertEquals(moved, edit)
        assertNotNull(part)
        rule.onNodeWithContentDescription("Undo").performClick()
        // in a tool without sliders of its own nothing happens
        tool("Extras")
        val now = edit
        on { down(center); repeat(10) { moveBy(Offset(width * 0.03f, 0f)) }; up() }
        assertEquals(now, edit)
    }

    @Test fun holdingASliderShowsLostLightAndEdges() {
        show()
        tool("Light")
        slide("Exposure", 2f)
        fun redAt(x: Float, y: Float) = photo.captureToImage().asAndroidBitmap().let { b -> b.getPixel((b.width * x).toInt(), (b.height * y).toInt()) }.let { (it shr 16 and 255) > 200 && (it and 255) < 90 }
        assertTrue(!redAt(0.8f, 0.155f))
        val whites = rule.onNodeWithContentDescription("Whites").performScrollTo()
        whites.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500)
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); redAt(0.8f, 0.155f) }
        picture("clipping")
        whites.performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(!redAt(0.8f, 0.155f))
        assertEquals(0f, edit.adjust.whites, 0f)
    }

    /** While the finger moves the slider, what is marked follows it. */
    @Test fun lostLightFollowsTheFinger() {
        source = com.xlab.core.raw.PackedImage(600, 450, IntArray(270_000) { (if (it % 600 < 300) 1f else 0.4f).let { v -> com.xlab.core.raw.PackedImage.pack(v, v, v) } })
        show()
        tool("Light")
        fun red() = photo.captureToImage().asAndroidBitmap().let { b -> (0 until 900).count { i -> b.getPixel(b.width * (i % 30) / 30, b.height * (i / 30) / 30).let { (it shr 16 and 255) > 200 && (it shr 8 and 255) < 90 } } }
        val exposure = rule.onNodeWithContentDescription("Exposure")
        exposure.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500)
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); red() > 300 }
        exposure.performTouchInput { repeat(12) { moveBy(Offset(-width * 0.03f, 0f)) } }
        assertTrue("${edit.adjust}", edit.adjust.exposure < -2f)
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); red() == 0 }
        exposure.performTouchInput { repeat(20) { moveBy(Offset(width * 0.03f, 0f)) } }
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); red() > 300 }
        exposure.performTouchInput { up() }
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); red() == 0 }
    }

    /** A frame is white because someone wants it so. Only the photo inside can lose light. */
    @Test fun aBorderIsNoLostLight() {
        val white = android.graphics.Bitmap.createBitmap(540, 440, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
        fun at(b: android.graphics.Bitmap, x: Int, y: Int) = b.getPixel(x, y) ushr 24
        val framed = com.xlab.camera.save.lostLight(white, PhotoEdit(extras = com.xlab.core.render.Extras(border = "white")))
        assertEquals(listOf(0, 0, 0, 255, 255), listOf(at(framed, 0, 0), at(framed, 15, 200), at(framed, 300, 424), at(framed, 24, 200), at(framed, 300, 415)))
        assertEquals(255, at(com.xlab.camera.save.lostLight(white, PhotoEdit()), 0, 0))
    }

    @Test fun numbersHaveTheUnitTheyShow() {
        show()
        fun type(slider: String, text: String) {
            rule.onNodeWithContentDescription(slider).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == "Type a number" }.let { a -> rule.runOnUiThread { a.action() } }
            rule.waitForIdle()
            rule.onNode(hasSetTextAction()).performTextReplacement(text)
            rule.onNodeWithText("Set").performClick()
            rule.waitForIdle()
        }
        tool("Crop")
        type("Straighten", "4.5")
        type("Scale", "120")
        assertEquals(4.5f to 1.2f, edit.cut.angle to edit.cut.scale)
        tool("Grading")
        type("Hue", "210")
        type("Saturation", "40")
        assertEquals(com.xlab.core.edit.Shade(210f, 0.4f), edit.adjust.grading.shadows)
        tool("Detail")
        slide("Sharpening", 0.5f)
        type("Radius", "2,5")
        assertEquals(2.5f, edit.adjust.sharpRadius, 0f)
    }
}
