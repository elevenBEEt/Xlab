package com.xlab.camera

import android.graphics.Rect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.edit.Histogram
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.raw.PackedImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Mistakes in the editor that were planted on purpose and that no other test noticed. */
@RunWith(RobolectricTestRunner::class)
class SmallMistakesTest : EditorOnScreen() {
    private fun Int.bright() = (this shr 16 and 255) > 235 && (this shr 8 and 255) > 235 && (this and 255) > 235

    @Test fun aColorIsTakenFromTheSideThatWasTouched() {
        // yellow at the left, blue at the right
        source = PackedImage(600, 450, IntArray(270_000) { if (it % 600 < 300) PackedImage.pack(0.6f, 0.5f, 0.35f) else PackedImage.pack(0.35f, 0.5f, 0.6f) })
        show()
        tool("Color")
        tap("Pick grey")
        on { click(p(0.2f, 0.5f)) }
        assertTrue("${edit.adjust.temperature}", edit.adjust.temperature < -0.1f)
        tap("As shot")
        tap("Pick grey")
        on { click(p(0.8f, 0.5f)) }
        assertTrue("${edit.adjust.temperature}", edit.adjust.temperature > 0.1f)
    }

    @Test fun aDragInBlackAndWhiteChangesOneColor() {
        show()
        tool("Mixer")
        tap("Black & white")
        val before = edit.adjust
        tap("Drag on photo")
        on { down(p(0.2f, 0.4f)) }
        on { repeat(3) { moveBy(Offset(0f, -height * 0.05f)) }; up() }
        assertTrue("${edit.adjust.greys}", edit.adjust.greys[5] > 0.1f)
        assertEquals(before.greys.filterIndexed { i, _ -> i != 5 }, edit.adjust.greys.filterIndexed { i, _ -> i != 5 })
        assertEquals(before.mixer, edit.adjust.mixer)
    }

    /** The knob is where the finger has to go: at the ends of the line and in its middle. */
    @Test fun theKnobIsDrawnWhereItsValueIs() {
        show()
        tool("Light")
        fun knob(to: Float): Float {
            slide("Exposure", to)
            rule.waitForIdle()
            val b = rule.onNodeWithContentDescription("Exposure").captureToImage().asAndroidBitmap()
            // the ring is below the name, and wider than anything else that is bright there
            val y = (b.height - with(rule.density) { 20.dp.toPx() }).toInt()
            val rim = with(rule.density) { 16.dp.toPx() }.toInt()
            // its two sides, with the panel between them
            for (x in 0 until b.width - rim) if (b.getPixel(x, y).bright() && (x + 6 until x + rim - 6).all { !b.getPixel(it, y).bright() } && b.getPixel(x + rim, y).bright()) return (x + rim / 2f) / b.width
            error("no knob at $to")
        }
        val (low, middle, high) = listOf(-5f, 0f, 5f).map(::knob)
        assertEquals((low + high) / 2, middle, 0.01f)
        assertTrue("$low $high", low in 0.01f..0.1f && high in 0.9f..0.99f)
        assertEquals(middle + (high - middle) * 0.4f, knob(2f), 0.01f)
    }

    @Test fun theHistogramIsAsHighAsThereIsLight() {
        rule.setContent { Box(Modifier.background(Color.Black)) { Histogram(listOf(0f, 0.5f, 0f, 1f), emptyList(), Modifier) } }
        val b = rule.onNodeWithContentDescription("Histogram").captureToImage().asAndroidBitmap()
        fun lit(x: Float, y: Float) = (b.getPixel((x * b.width).toInt(), (y * b.height).toInt()) and 255) > 100
        assertEquals(listOf(false, true, false, true), listOf(0.125f, 0.375f, 0.625f, 0.875f).map { lit(it, 0.8f) })
        assertEquals(listOf(false, false, false, true), listOf(0.125f, 0.375f, 0.625f, 0.875f).map { lit(it, 0.3f) })
    }

    /** Black is at the left edge of the screen and white at the right one, where Android would take a finger for a swipe back. */
    @Test fun theEndsOfTheCurveAreFreeOfBackSwipes() {
        show(PhotoEdit())
        tool("Curve")
        val free: List<Rect> = (rule.onRoot().fetchSemanticsNode().root as ViewRootForTest).view.systemGestureExclusionRects
        val r = rule.onNodeWithContentDescription("Curve of all", substring = true).fetchSemanticsNode().boundsInRoot
        fun held(x: Float, y: Float) = free.any { it.contains((r.left + x * r.width).toInt(), (r.top + y * r.height).toInt()) }
        assertTrue("$free", held(0.03f, 0.95f) && held(0.97f, 0.05f))
        assertTrue("only there", !held(0.03f, 0.1f) && !held(0.97f, 0.9f) && !held(0.5f, 0.5f))
    }
}
