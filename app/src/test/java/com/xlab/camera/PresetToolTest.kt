package com.xlab.camera

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.xlab.camera.save.Preset
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Share
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Presets of one's own by their touches. */
@RunWith(RobolectricTestRunner::class)
class PresetToolTest : EditorOnScreen() {
    private fun more(name: String, what: String) {
        reach(rule.onNodeWithContentDescription("More about $name")).performClick()
        rule.onNodeWithText(what).performClick()
        rule.waitForIdle()
    }

    @Test fun aPresetHoldsWhatWasChosenAndHasAnAmount() {
        show()
        tool("Light")
        slide("Contrast", 0.5f)
        tool("Color")
        slide("Warmth", 0.4f)
        tool("Presets")
        tap("+ Save")
        rule.onNode(hasSetTextAction()).performTextReplacement("Evening")
        rule.onNode(hasText("Light") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).performClick()
        picture("preset-save")
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals(setOf(Share.COLOR), mine.single().shares)
        tap("Reset")
        assertEquals(PhotoEdit(), edit)
        tool("Light")
        slide("Blacks", 0.2f)
        tool("Presets")
        tap("Mine")
        reach(rule.onNodeWithText("Evening")).performClick()
        assertEquals(Adjust(blacks = 0.2f, temperature = 0.4f), edit.adjust)
        slide("Amount", 2f)
        assertEquals(0.8f, edit.adjust.temperature, 1e-4f)
        slide("Amount", 0.5f)
        assertEquals(Adjust(blacks = 0.2f, temperature = 0.2f), edit.adjust)
        picture("preset-amount")
        reach(rule.onNodeWithContentDescription("More about Evening")).performClick()
        rule.onNodeWithText("Add to favorites").performClick()
        assertTrue(mine.single().favourite)
        tap("Favorites")
        rule.onNodeWithText("Evening").assertIsSelected()
    }

    private val evening = Preset("1", "Evening", PhotoEdit(adjust = Adjust(temperature = 0.4f)), setOf(Share.COLOR))
    private val fog = Preset("2", "Fog", PhotoEdit(adjust = Adjust(haze = -0.3f)), setOf(Share.EFFECTS))

    /** Changing the amount starts again from the photo as it was, however often. Another preset lies over the first. */
    @Test fun theAmountCanBeChangedAgainAndPresetsAddUp() {
        mine = listOf(evening, fog)
        show(PhotoEdit(adjust = Adjust(tint = 0.1f)))
        tap("Mine")
        tap("Evening")
        for (v in listOf(0f, 0.7f, 2f, 1f)) {
            slide("Amount", v)
            rule.onNodeWithContentDescription("Amount").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "${Math.round(v * 100)}"))
        }
        assertEquals("a color preset brings its whole color", Adjust(temperature = 0.4f), edit.adjust)
        tap("Fog")
        assertEquals(Adjust(temperature = 0.4f, haze = -0.3f), edit.adjust)
        rule.onNodeWithText("Fog").assertIsSelected()
        repeat(steps) { rule.onNodeWithContentDescription("Undo").performClick() }
        assertEquals(PhotoEdit(adjust = Adjust(tint = 0.1f)), edit)
    }

    @Test fun presetsAreRenamedGroupedMovedHiddenAndDeleted() {
        mine = listOf(evening, fog)
        show()
        tap("Mine")
        tap("Evening")
        more("Evening", "Move right")
        assertEquals(listOf("Fog", "Evening"), mine.map { it.name })
        more("Evening", "Rename")
        rule.onNode(hasSetTextAction()).performTextReplacement("Late")
        rule.onNodeWithText("Save").performClick()
        more("Late", "Change group")
        rule.onNode(hasSetTextAction()).performTextReplacement("Travel")
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals("Late" to "Travel", mine[1].name to mine[1].group)
        rule.onNodeWithText("Travel").assertIsSelected()
        more("Late", "Hide")
        rule.onNodeWithText("Late").assertDoesNotExist()
        tap("Mine")
        tap("Show 1 hidden")
        tap("Travel")
        more("Late", "Delete Late")
        assertEquals(listOf(fog), mine)
    }

    @Test fun aPresetIsBroughtUpToDate() {
        mine = listOf(evening)
        show()
        tap("Mine")
        tap("Evening")
        // it is kept already
        rule.onNodeWithText("+ Save").assertIsNotEnabled()
        tool("Color")
        slide("Warmth", 0.6f)
        tool("Presets")
        tap("Mine")
        tap("Update Evening")
        assertEquals(0.6f, mine.single().edit.adjust.temperature, 0f)
        assertEquals(setOf(Share.COLOR), mine.single().shares)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun everythingFitsASmallScreen() = everything("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun everythingFitsTheLargestText() = everything("largest")

    private fun everything(size: String) {
        mine = listOf(evening, fog.copy(group = "Travel"))
        show()
        tap("Mine")
        tap("Evening")
        picture("presets-$size")
        reach(rule.onNodeWithContentDescription("Amount")).assertIsDisplayed()
        reach(rule.onNodeWithContentDescription("More about Evening")).assertIsDisplayed()
        tool("Light")
        slide("Contrast", 0.3f)
        tool("Presets")
        tap("+ Save")
        picture("preset-save-$size")
        for (name in listOf("Light", "Color")) rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)).performScrollTo().assertIsDisplayed()
        // the other Cancel is the one of the editor behind it
        rule.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }
}
