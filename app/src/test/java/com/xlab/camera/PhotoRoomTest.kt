package com.xlab.camera

import androidx.compose.ui.unit.dp
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.raw.PackedImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The photo is what someone looks at, so no tool may take its room. */
@RunWith(RobolectricTestRunner::class)
class PhotoRoomTest : EditorOnScreen() {
    private val open = listOf("Presets", "Light", "Color", "Effects", "Vignette", "Grain", "Detail", "Noise", "Extras", "Mixer", "Grading", "Curve")

    private fun upright() {
        val lying = source
        source = PackedImage(450, 600, IntArray(270_000) { i -> lying.data[(i % 450) * 600 + i / 450] })
    }

    /** As wide as the screen, in dp, for each tool. */
    private fun widths(names: List<String>) = names.associateWith { name ->
        tool(name)
        rule.waitForIdle()
        ((seen(1f, 0f) - seen(0f, 0f)).getDistance() / rule.density.density).also { picture("room-$name") }
    }

    @Test fun anUprightPhotoIsAsWideAsTheScreenWithEveryTool() {
        upright()
        show(PhotoEdit(adjust = Adjust(exposure = 0.5f, contrast = 0.2f)))
        assertEquals(393f, (seen(1f, 0f) - seen(0f, 0f)).getDistance() / rule.density.density, 1f)
        picture("room-none")
        for ((name, wide) in widths(open)) assertEquals(name, 393f, wide, 1f)
        // room for a finger beside its frame
        for ((name, wide) in widths(listOf("Shape", "Perspective"))) assertTrue("$name $wide", wide > 340f)
    }

    /** With less room it is smaller, and still a third wider than before it went up behind the buttons: 148 of 360 then, and 305 with the curve. */
    @Test @Config(qualifiers = "w360dp-h640dp") fun aSmallScreenShowsMoreOfItThanBefore() {
        upright()
        show()
        for ((name, wide) in widths(open)) assertTrue("$name $wide", wide > if (name == "Curve") 305f else 200f)
    }

    /** Nothing at the top hides behind the clock, and the photo does go there. */
    @Test fun thePhotoGoesUpToTheTopOfTheScreen() {
        upright()
        show()
        tool("Light")
        assertTrue("${seen(0f, 0f)}", seen(0f, 0f).y / rule.density.density < 26f)
        assertTrue(rule.onNodeWithContentDescriptionTop("More") >= 38.dp.value)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onNodeWithContentDescriptionTop(name: String) =
        onNode(androidx.compose.ui.test.hasContentDescription(name)).fetchSemanticsNode().positionInRoot.y / density.density
}
