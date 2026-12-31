package com.xlab.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.render.Edit
import com.xlab.core.edit.Regions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tools Color, Curve, Mixer and Grading by their touches. */
@RunWith(RobolectricTestRunner::class)
class ColorToolsTest : EditorOnScreen() {
    @Test fun autoIsOneStep() {
        show()
        tool("Light")
        tap("Auto light")
        assertTrue("${edit.adjust}", edit.adjust != Adjust() && steps == 1)
        tool("Color")
        tap("Auto color")
        assertTrue(edit.adjust.temperature != 0f)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(0f, edit.adjust.temperature, 0f)
        // the wall is yellow: touched as grey it asks for a cooler light
        tap("Pick grey")
        on { click(p(0.4f, 0.55f)) }
        assertTrue("${edit.adjust}", edit.adjust.temperature < -0.2f)
        picture("color")
        // the next touch is an ordinary one again
        val now = edit
        on { click(p(0.1f, 0.9f)) }
        assertEquals(now, edit)
        tap("As shot")
        assertEquals(0f, edit.adjust.temperature, 0f)
    }

    @Test fun wheelsGiveColorToDarkAndBright() {
        show()
        tool("Grading")
        // or the first touch would seem to follow another one, as the clock starts at nothing
        rule.mainClock.advanceTimeBy(1_000)
        val wheel = rule.onNodeWithContentDescription("Shadows color wheel")
        wheel.performTouchInput { down(center); moveBy(Offset(width * 0.1f, 0f)); moveBy(Offset(width * 0.1f, 0f)); up() }
        val s = edit.adjust.grading.shadows
        assertTrue("$s", s.hue < 2f || s.hue > 358f)
        assertTrue("$s", s.saturation in 0.3f..0.6f)
        tap("Highlights")
        rule.onNodeWithContentDescription("Highlights color wheel").performTouchInput { down(center); moveBy(Offset(0f, height * 0.15f)); moveBy(Offset(0f, height * 0.15f)); up() }
        assertEquals(270f, edit.adjust.grading.highlights.hue, 2f)
        slide("Luminance", 0.4f)
        assertEquals(0.4f, edit.adjust.grading.highlights.light, 0.01f)
        assertEquals(s, edit.adjust.grading.shadows)
        picture("grading")
        rule.onNodeWithContentDescription("Shadows is changed").assertExists()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithContentDescription("Highlights color wheel").performTouchInput { doubleClick() }
        assertEquals(0f, edit.adjust.grading.highlights.saturation, 0f)
        slide("Balance", 0.5f)
        assertEquals(0.5f, edit.adjust.grading.balance, 0f)
    }

    @Test fun regionsBendTheCurveAndTheirBordersCanBeMoved() {
        show()
        tool("Curve")
        tap("Regions")
        slide("Darks", -0.6f)
        assertEquals(-0.6f, edit.adjust.regions.darks, 0.01f)
        val field = rule.onNodeWithContentDescription("Curve by its regions")
        val inset = with(rule.density) { 14.dp.toPx() }
        field.performTouchInput {
            fun x(v: Float) = Offset(inset + v * (width - 2 * inset), height * 0.5f)
            down(x(0.25f))
            moveTo(x(0.3f))
            moveTo(x(0.35f))
            up()
        }
        assertEquals(0.35f, edit.adjust.regions.low, 0.02f)
        picture("regions")
        tap("Reset")
        assertEquals(Regions(), edit.adjust.regions)
    }

    @Test fun theMixerIsMovedOnThePhotoAndMakesBlackAndWhite() {
        show()
        tool("Mixer")
        tap("Drag on photo")
        on { down(p(0.2f, 0.4f)) }
        on { moveBy(Offset(0f, -height * 0.05f)); moveBy(Offset(0f, -height * 0.05f)); moveBy(Offset(0f, -height * 0.05f)); up() }
        assertTrue("${edit.adjust.mixer[5]}", edit.adjust.mixer[5].saturation in 0.1f..0.6f)
        assertEquals(1, steps)
        tap("Black & white")
        rule.onNodeWithContentDescription("Blue").performScrollTo()
        slide("Blue", -0.7f)
        assertTrue(edit.adjust.grey && edit.adjust.greys[5] == -0.7f)
        picture("grey")
    }

    /** The color chosen before is not the one under the finger, and the app needs a moment to find that one. */
    @Test fun aDragChangesOnlyTheColorUnderTheFinger() {
        slowly = true
        show()
        tool("Mixer")
        slide("Hue", 0.01f)
        val before = edit
        tap("Drag on photo")
        fun up(times: Int) = on { repeat(times) { moveBy(Offset(0f, -height * 0.02f)) } }
        on { down(p(0.2f, 0.4f)) }
        up(4)
        assertEquals("nothing before the color is known", before, edit)
        rule.runOnIdle { answer!!() }
        up(3)
        on { up() }
        assertEquals(before.adjust.mixer[0], edit.adjust.mixer[0])
        // Hue was the last slider that moved, so that is what a drag changes, as far as the finger went from the start
        assertEquals(0.14f * 2.2f, edit.adjust.mixer[5].hue, 0.02f)
        assertEquals(0f, edit.adjust.mixer[5].saturation, 0f)
        // an answer that comes after the finger left changes nothing any more
        val now = edit
        on { down(p(0.4f, 0.55f)); up() }
        val first = answer!!
        rule.runOnIdle { first() }
        assertEquals(now, edit)
        // nor does it decide for the next finger, that is somewhere else by now
        on { down(p(0.4f, 0.55f)); up(); down(p(0.2f, 0.9f)) }
        val grass = answer!!
        rule.runOnIdle { first() }
        up(3)
        assertEquals(now, edit)
        rule.runOnIdle { grass() }
        up(3)
        on { up() }
        assertEquals(now.adjust.mixer[5], edit.adjust.mixer[5])
        assertTrue("${edit.adjust.mixer}", edit.adjust.mixer != now.adjust.mixer)
    }

    @Test fun aDragOnGreyChangesNothing() {
        source = com.xlab.core.raw.PackedImage(600, 450, IntArray(270_000) { com.xlab.core.raw.PackedImage.pack(0.5f, 0.5f, 0.5f) })
        show()
        tool("Mixer")
        tap("Drag on photo")
        drag(0.2f to 0.6f, 0.2f to 0.5f, 0.2f to 0.4f)
        assertEquals(PhotoEdit(), edit)
    }

    /** Looking closer is just what one does to hit something small. */
    @Test fun twoFingersPickNoGrey() {
        show()
        tool("Color")
        tap("Pick grey")
        on { down(0, p(0.4f, 0.55f)); down(1, p(0.6f, 0.55f)); repeat(4) { updatePointerBy(0, Offset(-15f, 0f)); updatePointerBy(1, Offset(15f, 0f)); move() }; up(1); up(0) }
        assertEquals(PhotoEdit(), edit)
        // and then the next tap picks it
        on { click(center) }
        assertTrue("${edit.adjust}", edit.adjust.temperature < -0.2f)
    }

    @Test fun resetTakesOnlyWhatBelongsToTheTool() {
        val start = Adjust(exposure = 1f, shadows = 0.2f, temperature = 0.3f, saturation = -0.2f, grain = 0.5f)
        show(PhotoEdit(adjust = start))
        tool("Light")
        tap("Reset")
        assertEquals(start.copy(exposure = 0f, shadows = 0f), edit.adjust)
        tool("Color")
        tap("Reset")
        assertEquals(Adjust(grain = 0.5f), edit.adjust)
        assertEquals(2, steps)
    }

    /** The place under the finger counts, also when the photo is turned and cut. */
    @Test fun greyIsPickedWhereTheFingerIs() {
        show(PhotoEdit(cut = Edit(quarter = 1)))
        tool("Color")
        tap("Pick grey")
        // the grass, which would be the sky if nobody had turned the photo
        on { click(p(0.2f, 0.1f)) }
        assertTrue("${edit.adjust}", edit.adjust.temperature < 0f && edit.adjust.tint > 0.2f)
    }

    /** Who picks grey and then goes to another tool does not want the next tap to change a color. */
    @Test fun anotherToolForgetsPickGrey() {
        show()
        tool("Color")
        tap("Pick grey")
        tool("Light")
        tool("Color")
        on { click(p(0.4f, 0.55f)) }
        assertEquals(PhotoEdit(), edit)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun everythingFitsASmallScreen() = everything("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun everythingFitsTheLargestText() = everything("largest")

    private fun everything(size: String) {
        show()
        fun there(vararg names: String) { for (name in names) reach(rule.onNodeWithContentDescription(name)).assertIsDisplayed() }
        tool("Color")
        picture("color-$size")
        for (name in listOf("Auto color", "Pick grey", "Pick grey", "As shot")) tap(name)
        there("Warmth", "Saturation")
        tool("Curve")
        tap("Regions")
        picture("regions-$size")
        there("Highlights", "Lights", "Darks", "Shadows", "Curve by its regions")
        tool("Mixer")
        tap("Black & white")
        picture("mixer-$size")
        there("Red", "Magenta")
        tool("Grading")
        picture("grading-$size")
        for (name in listOf("Midtones", "Highlights", "Global", "Shadows")) tap(name)
        there("Shadows color wheel", "Luminance", "Hue", "Saturation")
        slide("Luminance", 0.2f)
        there("Blending", "Balance")
        photo.assertIsDisplayed()
    }

    /** The light as it was takes back both of its sliders, whoever moved them. */
    @Test fun asShotTakesBackWarmthAndTint() {
        show()
        tool("Color")
        slide("Warmth", 0.3f)
        slide("Tint", -0.4f)
        rule.waitForIdle()
        assertEquals(0.3f to -0.4f, edit.adjust.temperature to edit.adjust.tint)
        tap("As shot")
        rule.waitForIdle()
        assertEquals(0f to 0f, edit.adjust.temperature to edit.adjust.tint)
    }

    @Test fun autoColorIsWhatWasWorkedOut() {
        show()
        tool("Color")
        tap("Auto color")
        rule.waitForIdle()
        val (warmth, tint) = com.xlab.core.edit.autoBalance(source)
        assertTrue("$warmth $tint", kotlin.math.abs(warmth - tint) > 0.02f)
        assertEquals(warmth to tint, edit.adjust.temperature to edit.adjust.tint)
    }
}
