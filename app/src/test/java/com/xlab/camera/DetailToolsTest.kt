package com.xlab.camera

import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tools Effects and Detail by their touches, on a drawn picture that really changes. */
@RunWith(RobolectricTestRunner::class)
class DetailToolsTest : EditorOnScreen() {
    private val now get() = history.now.adjust
    private fun missing(name: String) = rule.onNodeWithContentDescription(name).assertDoesNotExist()
    private fun reached(name: String) = rule.onNodeWithContentDescription(name).performScrollTo().assertIsDisplayed()

    @Test fun finerSlidersComeWithTheirMainOneAndLeaveWithIt() = finerSliders("")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun theyFitASmallScreen() = finerSliders("-small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theyFitTheLargestText() = finerSliders("-largest")

    private fun finerSliders(size: String) {
        show()
        tool("Detail")
        for ((main, finer) in listOf("Sharpening" to listOf("Radius", "Masking"), "Noise" to listOf("Contrast"), "Color noise" to listOf("Smoothness"))) {
            tool(if (main == "Sharpening") "Detail" else "Noise")
            if (main == "Sharpening") rule.onNodeWithText("Sharpness").performClick()
            for (f in finer) missing(f)
            slide(main, 0.5f)
            for (f in finer) reached(f)
        }
        rule.onNodeWithText("Sharpness").performClick()
        slide("Radius", 2f)
        reached("Radius")
        rule.onNodeWithText("2.00", useUnmergedTree = true).assertExists()
        picture("detail$size")
        slide("Sharpening", 0f)
        missing("Radius")
        // it is remembered for the next time
        assertEquals(2f, now.sharpRadius, 0.01f)
        tool("Vignette")
        missing("Midpoint")
        slide("Vignette", -0.6f)
        reached("Highlights")
        // a brighter edge has nothing to spare
        slide("Vignette", 0.4f)
        missing("Highlights")
        slide("Vignette", -0.6f)
        tool("Grain")
        missing("Roughness")
        slide("Grain", 0.4f)
        reached("Roughness")
        rule.onNodeWithText("Look").performClick()
        slide("Dehaze", 0.3f)
        assertEquals(listOf(-0.6f, 0.4f, 0.3f), now.let { listOf(it.vignette, it.grain, it.haze) })
        picture("effects$size")
    }

    @Test fun holdingMaskingShowsWhatIsSharpened() {
        show()
        tool("Detail")
        slide("Sharpening", 0.5f)
        slide("Masking", 0.6f)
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

    /** A preset shows its vignette and its haze in the tile, but not what is too fine for it. */
    @Test fun aTileShowsTheEffectsOfAPreset() {
        val plain = android.graphics.Bitmap.createBitmap(IntArray(96 * 128) { 0xff808080.toInt() }, 96, 128, android.graphics.Bitmap.Config.ARGB_8888)
        val dark = com.xlab.camera.ui.litSample(plain, com.xlab.core.edit.Adjust(vignette = -1f))
        assertTrue("${dark.getPixel(1, 1) and 255}", dark.getPixel(1, 1) and 255 < 90)
        assertEquals(128.0, (dark.getPixel(48, 64) and 255).toDouble(), 2.0)
        val hazy = com.xlab.camera.ui.litSample(plain, com.xlab.core.edit.Adjust(haze = -1f))
        assertTrue(hazy.getPixel(48, 64) and 255 > 140)
        org.junit.Assert.assertSame(plain, com.xlab.camera.ui.litSample(plain, com.xlab.core.edit.Adjust(sharpness = 1f, noise = 1f)))
    }
}
