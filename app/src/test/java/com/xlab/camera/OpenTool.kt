package com.xlab.camera

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo

private val sections = listOf("Light", "Color", "Effects", "Detail", "Extras")
private val inside = mapOf("Curve" to "Light", "Mixer" to "Color", "Grading" to "Color")
private val pages = mapOf("Vignette" to "Effects", "Grain" to "Effects", "Noise" to "Detail", "Shape" to "Crop", "Perspective" to "Crop")

/** Goes to a tool of the editor the way a hand has to: through the row at the bottom, the row of Edit, and what is opened from there. */
fun ComposeContentTestRule.openTool(name: String) {
    val role = { r: Role -> SemanticsMatcher.expectValue(SemanticsProperties.Role, r) }
    fun all(what: SemanticsMatcher) = onAllNodes(what)
    fun there(what: SemanticsMatcher) = all(what).fetchSemanticsNodes().isNotEmpty()
    fun chosen(what: SemanticsMatcher) = all(what).fetchSemanticsNodes().first().config.getOrElseNullable(SemanticsProperties.Selected) { null } == true
    fun tab(n: String) = (hasText(n) or hasContentDescription(n)) and role(Role.Tab)
    pages[name]?.let { from ->
        openTool(from)
        onNode(hasText(name) and role(Role.RadioButton)).performScrollTo().performClick()
        waitForIdle()
        return
    }
    val section = inside[name] ?: name
    val main = if (section in sections) "Edit" else name
    if (there(hasContentDescription("Done"))) {
        // its name stands between the cross and the check mark
        if (there(hasText(main) and SemanticsMatcher.keyNotDefined(SemanticsProperties.Role))) return
        onNode(hasContentDescription("Done")).performClick()
        waitForIdle()
    }
    // what was opened from a part of Edit hides its row, and has its own way back
    val back = hasContentDescription("Back to ", substring = true) and role(Role.Button)
    if (main == "Edit" && there(back)) onNode(tab("Edit")).performClick()
    waitForIdle()
    if (!chosen(tab(main))) onNode(tab(main)).performClick()
    waitForIdle()
    if (main != "Edit") return
    // the way back leads to the part it was opened from
    if (!chosen(tab(section))) onNode(tab(section)).performScrollTo().performClick()
    waitForIdle()
    if (name != section) onNode(hasText(name) and role(Role.Button)).performScrollTo().performClick()
    waitForIdle()
}
