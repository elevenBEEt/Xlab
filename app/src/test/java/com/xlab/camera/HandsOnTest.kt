package com.xlab.camera

import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.assertIsFocused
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
            rule.onNodeWithContentDescription(slider).performScrollTo().performTouchInput { click(topRight + Offset(-60f, 40f)) }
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

    /** Zoomed in, the marks are made from what is seen there, at once and in the right place. */
    @Test fun lostLightFollowsTheFingerCloseUp() {
        source = com.xlab.core.raw.PackedImage(600, 450, IntArray(270_000) { (if (it % 600 < 270) 1f else 0f).let { v -> com.xlab.core.raw.PackedImage.pack(v, v, v) } })
        closeOnly = true
        show()
        tool("Light")
        fun marks() = photo.captureToImage().asAndroidBitmap().let { b -> List(900) { i -> b.getPixel(b.width * (i % 30) / 30, b.height * (12 + i / 30) / 60) } }
        fun red() = marks().count { (it shr 16 and 255) > 200 && (it shr 8 and 255) < 90 }
        fun blue() = marks().count { (it and 255) > 200 && (it shr 16 and 255) < 90 }
        rule.runOnIdle { photo.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == "Look closer" }.action() }
        rule.waitForIdle()
        assertNotNull(part)
        val exposure = rule.onNodeWithContentDescription("Exposure")
        exposure.performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(500)
        // white on the left and black on the right. The middle third is seen, so a third of that is white
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); red() in 270..360 && blue() in 540..630 }
        picture("clipping-close")
        exposure.performTouchInput { repeat(12) { moveBy(Offset(-width * 0.03f, 0f)) } }
        assertTrue("${edit.adjust}", edit.adjust.exposure < -2f)
        rule.waitUntil(5_000) { Thread.sleep(30); rule.waitForIdle(); red() == 0 && blue() in 540..630 }
        exposure.performTouchInput { up() }
    }

    @Test fun oneLostPixelOfALargePictureIsMarked() {
        val grey = android.graphics.Bitmap.createBitmap(3000, 2000, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xff808080.toInt()); setPixel(2001, 1001, -1); setPixel(5, 7, 0xff000000.toInt()) }
        val m = com.xlab.camera.save.lostLight(grey, PhotoEdit())
        val there = (0 until m.height).flatMap { y -> (0 until m.width).filter { x -> m.getPixel(x, y) != 0 }.map { x -> Triple(x * 3000 / m.width, y * 2000 / m.height, m.getPixel(x, y)) } }
        assertEquals(2, there.size)
        assertEquals(0xff3f8cff.toInt(), there[0].third)
        assertEquals(0xffff3b30.toInt(), there[1].third)
        assertTrue("$there", kotlin.math.abs(there[1].first - 2001) < 4 && kotlin.math.abs(there[1].second - 1001) < 4)
        assertTrue("${m.width}", m.width * m.height <= 2_500_000)
    }

    /** Taps beside the knob, as quick as a finger is. */
    @Test fun quickTapsAreAStepEachAndAsManyBackLeadToTheStart() {
        show()
        tool("Light")
        fun taps(slider: String, n: Int, right: Boolean, apart: Long) = repeat(n) {
            rule.onNodeWithContentDescription(slider).also { if (slider != "Straighten") it.performScrollTo() }.performTouchInput { click(Offset(width * if (right) 0.78f else 0.32f, height * if (height > 60.dp.toPx()) 0.75f else 0.5f)) }
            rule.mainClock.advanceTimeBy(apart)
            rule.waitForIdle()
        }
        slide("Contrast", 0.2f)
        for (apart in listOf(60L, 100L, 200L, 260L, 400L)) {
            val steps = steps
            taps("Contrast", 3, true, apart)
            assertEquals("$apart", 0.23f, edit.adjust.contrast, 1e-5f)
            assertEquals("$apart", steps + 3, this.steps)
            taps("Contrast", 3, false, apart)
            assertEquals("$apart", 0.2f, edit.adjust.contrast, 1e-5f)
        }
        for (n in listOf(3, 6, 7)) {
            taps("Exposure", n, true, 100)
            assertEquals(n * 0.05f, edit.adjust.exposure, 1e-5f)
            taps("Exposure", n, false, 100)
            assertEquals("no dot is left", 0f, edit.adjust.exposure, 0f)
        }
        // where a finger left it between two steps, the next one is a whole number again
        slide("Shadows", 0.234f)
        taps("Shadows", 1, true, 500)
        assertEquals(0.24f, edit.adjust.shadows, 1e-5f)
        tool("Crop")
        taps("Straighten", 1, true, 500)
        assertEquals(0.1f, edit.cut.angle, 1e-5f)
    }

    /** Everything else that was changed meanwhile stays, whichever way a slider is moved. */
    @Test fun aSliderKeepsWhatWasChangedSinceItOpened() {
        show()
        tool("Light")
        fun put(e: PhotoEdit) { rule.runOnUiThread { history = history.put(e, "test").settled() }; rule.waitForIdle() }
        val cut = com.xlab.core.render.Edit(angle = 3f)
        put(edit.copy(film = "gold", cut = cut))
        on { swipe(); up() }
        assertTrue(edit.adjust.exposure > 0f)
        assertEquals("a swipe", "gold" to cut, edit.film to edit.cut)
        put(edit.copy(film = "", cut = com.xlab.core.render.Edit(angle = 5f)))
        slide("Contrast", 0.3f)
        assertEquals("a slider", "" to 5f, edit.film to edit.cut.angle)
        put(edit.copy(film = "gold"))
        rule.onNodeWithContentDescription("Contrast").performTouchInput { down(center); repeat(5) { moveBy(Offset(width * 0.03f, 0f)) }; up() }
        rule.waitForIdle()
        assertEquals("a drag", "gold", edit.film)
        tool("Curve")
        put(edit.copy(film = ""))
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Curve of all", substring = true)).performTouchInput { click(Offset(width * 0.3f, height * 0.5f)) }
        rule.waitForIdle()
        assertTrue(edit.adjust.curves.all.isNotEmpty())
        assertEquals("the curve", "", edit.film)
        tool("Grading")
        put(edit.copy(film = "gold"))
        slide("Luminance", 0.2f)
        assertEquals("grading", "gold", edit.film)
    }

    private fun TouchInjectionScope.swipe() { down(center); repeat(10) { moveBy(Offset(width * 0.03f, 0f)) } }

    @Test fun eachSwipeIsAStepOfItsOwn() {
        show()
        tool("Light")
        repeat(2) { on { swipe(); up() } }
        assertEquals(2, steps)
        // another finger opens another tool meanwhile
        on { swipe() }
        rule.onNode(hasText("Color") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        on { up() }
        tool("Light")
        assertEquals(0, rule.onAllNodesWithText("Exposure  ", substring = true).fetchSemanticsNodes().size)
        slide("Exposure", 1f)
        assertEquals(4, steps)
    }

    @Test fun aFingerThatComparesMovesNoSlider() {
        show()
        tool("Light")
        on { down(center); advanceEventTime(900) }
        rule.mainClock.advanceTimeBy(900)
        rule.waitForIdle()
        assertTrue(comparing)
        on { repeat(10) { moveBy(Offset(width * 0.03f, 0f)) }; up() }
        assertEquals(PhotoEdit(), edit)
        assertTrue(!comparing)
    }

    @Test fun aSwipeReachesOnlySlidersThatAreThere() {
        show()
        tool("Detail")
        // its finer sliders are not on the screen yet, so there is nothing below Sharpening
        on { down(center); repeat(8) { moveBy(Offset(0f, 6.dp.toPx())) }; repeat(6) { moveBy(Offset(width * 0.05f, 0f)) }; up() }
        assertEquals(com.xlab.core.edit.Adjust().sharpRadius, edit.adjust.sharpRadius, 0f)
        assertTrue("${edit.adjust}", edit.adjust.sharpness > 0.05f)
    }

    @Test fun theDialogIsReadyToTypeAndKeepsWhatWasThere() {
        show(PhotoEdit(adjust = com.xlab.core.edit.Adjust(exposure = 0.374f)))
        tool("Light")
        rule.onNodeWithContentDescription("Exposure").performTouchInput { click(topRight + Offset(-60f, 40f)) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertIsFocused()
        rule.onNodeWithText("Set").performClick()
        rule.waitForIdle()
        assertEquals(0.374f, edit.adjust.exposure, 0f)
        assertEquals(0, steps)
    }

    @Test fun aShortNumberIsEasyToHit() {
        show()
        tool("Grading")
        rule.onNodeWithContentDescription("Luminance").performScrollTo().performTouchInput { click(Offset(width - 45.dp.toPx(), 14.dp.toPx())) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).assertExists()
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
        films = listOf(com.xlab.core.look.Look("glowing", "Glowing", glow = 0.5f))
        show(PhotoEdit("glowing"))
        fun type(slider: String, text: String) {
            rule.onNodeWithContentDescription(slider).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions].first { it.label == "Type a number" }.let { a -> rule.runOnUiThread { a.action() } }
            rule.waitForIdle()
            rule.onNode(hasSetTextAction()).performTextReplacement(text)
            rule.onNodeWithText("Set").performClick()
            rule.waitForIdle()
        }
        tool("Extras")
        type("Film glow", "50")
        assertEquals(0.5f, edit.extras.glow, 1e-4f)
        tool("Crop")
        type("Straighten", "4.5")
        tool("Perspective")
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
