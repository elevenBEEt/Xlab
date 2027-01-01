package com.xlab.camera

import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.edit.EditActions
import com.xlab.camera.ui.edit.EditTools
import com.xlab.camera.ui.edit.MaskChoice
import com.xlab.camera.ui.edit.Touching
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Join
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Masks: the strips at both edges of the photo, the handles on it, and the sliders below. */
@RunWith(RobolectricTestRunner::class)
class MaskToolTest : EditorOnScreen() {
    private fun there(name: String) = rule.onAllNodesWithContentDescription(name).fetchSemanticsNodes().isNotEmpty()
    private fun button(name: String) = rule.onNodeWithContentDescription(name)
    private fun press(name: String) { shape(); reach(button(name)).performClick(); rule.waitForIdle() }
    private fun choose(name: String) { rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab).not()).performClick(); rule.waitForIdle() }
    private fun add(kind: String) { press("New mask"); pickKind(kind) }
    private fun word(name: String) = hasText(name) and SemanticsMatcher("no tab") { it.config.getOrNull(SemanticsProperties.Role) != Role.Tab }
    private fun say(name: String) = press(name)
    private fun said(name: String) = there(name)
    private fun part(how: String, kind: String) { press("Add or take away"); rule.onNodeWithText(how).performClick(); rule.waitForIdle(); pickKind(kind) }
    private fun only(kind: String) { more("Keep only where it is also"); pickKind(kind) }
    /** Folds away what is open for the mask, so it can be shaped again. */
    private fun shape() = maskParts.firstOrNull { n -> rule.onAllNodes(tab(n)).fetchSemanticsNodes().any { it.config.getOrNull(SemanticsProperties.Selected) == true } }?.let(::section) ?: Unit
    private val maskParts = listOf("Light", "Color", "Effects", "Detail")
    private fun tab(name: String) = hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun pickKind(kind: String) { rule.onNode(word(kind)).performScrollTo().performClick(); rule.waitForIdle() }
    private fun more(what: String) { reach(rule.onNode(hasContentDescription("More about", substring = true))).performClick(); rule.waitForIdle(); rule.onNodeWithText(what).performScrollTo().performClick(); rule.waitForIdle() }
    private fun section(name: String) { rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performScrollTo().performClick(); rule.waitForIdle() }
    private fun action(name: String) = rule.runOnUiThread { photo.fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions)!!.first { it.label == name }.action() }.also { rule.waitForIdle() }
    private val mask get() = edit.masks.single()
    private fun TouchInjectionScope.at(x: Float, y: Float) = Offset(width * x, height * y)
    private fun TouchInjectionScope.go(from: Offset, to: Offset) { down(from); for (k in 1..8) moveTo(from + (to - from) * (k / 8f)); up() }
    private fun undo() { button("Undo").performClick(); rule.waitForIdle() }

    @Test fun aMaskIsMadeShapedAndChangesOnlyItsPart() {
        show()
        tool("Masks")
        rule.onNodeWithText("Tap + to choose", substring = true).assertIsDisplayed()
        // nothing to change yet
        rule.onNodeWithText("Light").assertIsNotEnabled()
        add("Circle")
        assertEquals(listOf("Mask 1"), edit.masks.map { it.name })
        assertEquals(1, steps)
        picture("mask-radial")
        section("Light")
        assertTrue(!there("Feather"))
        slide("Exposure", -1.5f)
        rule.waitForIdle()
        assertEquals(-1.5f, mask.adjust.exposure, 0f)
        assertEquals(Adjust(), edit.adjust)
        picture("mask-light")
        // a swipe over the photo belongs to the mask as well
        on { go(at(0.3f, 0.5f), at(0.4f, 0.5f)) }
        assertTrue("${mask.adjust.exposure}", mask.adjust.exposure > -1.45f && mask.adjust.exposure < 0f)
        assertEquals(Adjust(), edit.adjust)
        section("Color")
        slide("Hue", 0.5f)
        assertEquals(0.5f, mask.adjust.hue, 0f)
        shape()
        assertTrue(there("Color is changed") && there("Light is changed") && !there("Detail is changed"))
        button("Done").performClick()
        rule.waitForIdle()
        assertTrue(there("Masks is changed"))
    }

    @Test fun theHandlesOfARadial() {
        show()
        tool("Masks")
        add("Circle")
        val v = mask.pieces[0].v
        assertEquals(0.5f, v[0], 0.001f)
        // its middle, its right edge, its lower edge and the arrow between them. The photo is 4 to 3
        on { go(at(0.5f, 0.5f), at(0.6f, 0.5f)) }
        assertEquals(0.6f, mask.pieces[0].v[0], 0.01f)
        assertEquals(0.5f, mask.pieces[0].v[1], 0.01f)
        undo()
        assertEquals(v, mask.pieces[0].v)
        on { go(at(0.7f, 0.5f), at(0.8f, 0.6f)) }
        assertEquals(listOf(0.3f, 0.2f, 0f), mask.pieces[0].v.slice(2..4).map { Math.round(it * 100) / 100f })
        undo()
        on { val q = if (width > height) height.toFloat() / width else 1f; go(at(0.5f, 0.5f + 0.2f / q), at(0.5f, 0.5f + 0.3f / q)) }
        assertEquals(listOf(0.2f, 0.3f, 0f), mask.pieces[0].v.slice(2..4).map { Math.round(it * 100) / 100f })
        undo()
        on { val q = if (width > height) height.toFloat() / width else 1f; val r = 0.28f * 0.7071f; go(at(0.5f + r, 0.5f + r / q), at(0.5f - r, 0.5f + r / q)) }
        assertEquals(90f, mask.pieces[0].v[4], 3f)
        assertEquals(0.2f, mask.pieces[0].v[2], 0f)
        undo()
        // a second finger looks closer, and is no change
        val before = steps
        on { down(0, at(0.45f, 0.5f)); down(1, at(0.55f, 0.5f)); for (k in 1..5) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(20f, 0f)) }; up(0); up(1) }
        assertEquals(before, steps)
        assertTrue(part != null)
    }

    @Test fun aLinearAndItsStepsForTalkBack() {
        show(PhotoEdit(cut = Edit(quarter = 1)))
        tool("Masks")
        add("Gradient")
        picture("mask-linear")
        // it goes from top to bottom on the screen, also when the photo was turned
        val v = mask.pieces[0].v
        assertEquals(v[1], v[3], 0.01f)
        assertTrue(kotlin.math.abs(v[0] - v[2]) > 0.3f)
        for (name in listOf("Move it left", "Move it right", "Move it up", "Move it down", "Make it larger", "Make it smaller", "Turn it")) {
            val was = mask.pieces[0].v
            val n = steps
            action(name)
            assertTrue(name, was != mask.pieces[0].v)
            assertEquals(name, n + 1, steps)
        }
        // as it is seen on this photo, which was turned
        fun middle() = mask.pieces[0].v.let { p -> com.xlab.core.render.Placing(edit.cut, source.width, source.height).fromOriginal(com.xlab.core.edit.Spot((p[0] + p[2]) / 2, (p[1] + p[3]) / 2)) }
        for ((name, way) in listOf("Move it left" to (-1 to 0), "Move it right" to (1 to 0), "Move it up" to (0 to -1), "Move it down" to (0 to 1))) {
            val was = middle()
            action(name)
            val now = middle()
            assertEquals("$name across", 0.05f * way.first, now.x - was.x, 0.002f)
            assertEquals("$name along", 0.05f * way.second, now.y - was.y, 0.002f)
        }
    }

    @Test fun aBrushPaintsErasesAndItsNumbersAreDragged() {
        show()
        tool("Masks")
        add("Brush")
        fun strokes() = mask.pieces[0].strokes
        on { go(at(0.3f, 0.4f), at(0.7f, 0.4f)) }
        assertEquals(1, strokes().size)
        assertEquals(0.3f, strokes()[0].points.first().x, 0.01f)
        assertEquals(0.7f, strokes()[0].points.last().x, 0.01f)
        assertEquals(0.06f, strokes()[0].size, 1e-4f)
        // a circle on the photo shows how large it is, for as long as that is changed
        fun white(): Int { val b = rule.onRoot().captureToImage().asAndroidBitmap(); val r = photo.fetchSemanticsNode().boundsInRoot; return (r.top.toInt() until r.bottom.toInt()).count { y -> b.getPixel(r.center.x.toInt(), y).let { (it shr 16 and 255) > 235 && (it shr 8 and 255) > 235 && (it and 255) > 235 } } }
        val before = white()
        press("Brush size")
        button("Brush size slider").performTouchInput { down(center); repeat(6) { moveBy(Offset(0f, -height * 0.03f)) } }
        rule.waitForIdle()
        assertTrue(white() > before)
        picture("mask-brush")
        button("Brush size slider").performTouchInput { up() }
        rule.waitForIdle()
        assertEquals(before, white())
        rule.waitForIdle()
        say("Erase")
        on { go(at(0.5f, 0.3f), at(0.5f, 0.6f)) }
        assertTrue(strokes()[1].erase && strokes()[1].size > 0.07f)
        undo()
        assertEquals(1, strokes().size)
        slide("Strength", 0.5f)
        more("Stay on one color")
        say("Erase")
        on { click(at(0.2f, 0.2f)) }
        assertTrue(strokes()[1].auto && !strokes()[1].erase && strokes()[1].flow == 0.5f)
        action("Paint the middle of the photo")
        assertEquals(3, strokes().size)
        // a finger that only looks closer paints nothing
        on { down(0, at(0.4f, 0.5f)); down(1, at(0.6f, 0.5f)); for (k in 1..5) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(20f, 0f)) }; up(0); up(1) }
        assertEquals(3, strokes().size)
    }

    /** It is as large under the finger as before, so it paints finer in the photo. */
    @Test fun lookingCloserMakesTheBrushFiner() {
        show()
        tool("Masks")
        add("Brush")
        on { down(0, at(0.45f, 0.5f)); down(1, at(0.55f, 0.5f)); for (k in 1..10) { moveBy(0, Offset(-width * 0.02f, 0f)); moveBy(1, Offset(width * 0.02f, 0f)) }; up(0); up(1) }
        on { go(at(0.45f, 0.5f), at(0.55f, 0.5f)) }
        val s = mask.pieces[0].strokes.single()
        assertTrue("${s.size}", s.size < 0.03f)
        // the way is shorter in the photo by as much as the brush is smaller
        assertEquals(0.1f * s.size / 0.06f, s.points.last().x - s.points.first().x, 0.01f)
    }

    private val kept = listOf("A", "B", "C").mapIndexed { i, n -> Mask(n, listOf(Piece(PieceKind.RADIAL, listOf(0.2f + 0.3f * i, 0.5f, 0.1f, 0.1f, 0f, 0.5f))), Adjust(contrast = 0.1f)) }

    /** A step back changes the list under the choice. A slider must never change a mask nobody chose. */
    @Test fun aStepBackNeverChoosesAnotherMask() {
        show(PhotoEdit(masks = kept))
        tool("Masks")
        fun chosen() = listOf("A", "B", "C", "A copy").filter { there(it) && button(it).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Selected) == true }
        press("A")
        more("Duplicate")
        assertEquals(listOf("A copy"), chosen())
        undo()
        assertEquals("it is gone", emptyList<String>(), chosen())
        press("B")
        more("Move forward")
        assertEquals(listOf("B"), chosen())
        undo()
        assertEquals(listOf("B"), chosen())
        section("Light")
        slide("Exposure", 1f)
        rule.waitForIdle()
        assertEquals(listOf(0f, 1f, 0f), edit.masks.map { it.adjust.exposure })
        undo()
        rule.onNodeWithText("Exposure").assertIsDisplayed()
        shape()
        assertEquals("only its slider went back", listOf("B"), chosen())
        press("C")
        more("Delete the mask")
        press("B")
        undo()
        assertEquals(listOf("B"), chosen())
    }

    @Test fun aStepBackKeepsThePartThatWasChosen() {
        show()
        tool("Masks")
        add("Gradient")
        part("Add to it", "Circle")
        say("Gradient")
        say("Delete part")
        undo()
        say("and Circle")
        undo()
        // the part is gone, and what is left is not taken for it
        assertEquals(listOf(PieceKind.LINEAR), mask.pieces.map { it.kind })
        rule.onNodeWithText("Drag its ends", substring = true).assertIsDisplayed()
    }

    /** The first of two fingers takes hold of the mask before the second one comes. */
    @Test fun lookingCloserAndShakingMoveNothing() {
        show()
        tool("Masks")
        add("Circle")
        val v = mask.pieces[0].v
        val n = steps
        on {
            down(0, at(0.5f, 0.5f)); for (k in 1..8) moveBy(0, Offset(-9f, 0f))
            down(1, at(0.6f, 0.5f)); for (k in 1..5) { moveBy(0, Offset(-10f, 0f)); moveBy(1, Offset(10f, 0f)) }; up(0); up(1)
        }
        assertEquals(v, mask.pieces[0].v)
        assertEquals(n, steps)
        // also when the screen is drawn again in between, as it is when the red is ready
        on { down(at(0.5f, 0.5f)) }
        on { moveBy(Offset(3f, 2f)) }
        on { up() }
        assertEquals(v to n, mask.pieces[0].v to steps)
        // and the same for the two fingers
        on { down(0, at(0.5f, 0.5f)); for (k in 1..8) moveBy(0, Offset(-9f, 0f)) }
        assertTrue(v != mask.pieces[0].v)
        on { down(1, at(0.6f, 0.5f)); for (k in 1..5) { moveBy(0, Offset(-10f, 0f)); moveBy(1, Offset(10f, 0f)) } }
        on { up(0); up(1) }
        assertEquals(v to n, mask.pieces[0].v to steps)
    }

    /** The same for a place of the mask. */
    private fun seen(p: com.xlab.core.edit.Spot) = com.xlab.core.render.Placing(edit.cut, source.width, source.height).fromOriginal(p).let { seen(it.x, it.y) }
    /** Where the photo may be seen: between the strips at the sides, the bar above and the buttons below. */
    private fun assertSeen(what: String, at: Offset) {
        val top = button("More").fetchSemanticsNode().boundsInRoot.bottom
        val low = rule.onNode(tab("Light")).fetchSemanticsNode().boundsInRoot.top
        val wide = rule.onRoot().fetchSemanticsNode().size.width
        // room for a finger, and not where the phone takes a swipe for the way back
        val rim = 30 * rule.density.density
        val side = 58 * rule.density.density
        assertTrue("$what $at in $wide, $top..$low", at.x > side && at.x < wide - side && at.y > top + rim && at.y < low - rim)
    }
    /** All of the photo is on the screen. It may lie under the strips, so it need not become smaller for them. */
    private fun assertPhotoSeen() {
        val top = button("More").fetchSemanticsNode().boundsInRoot.bottom
        val low = rule.onNode(tab("Light")).fetchSemanticsNode().boundsInRoot.top
        val wide = rule.onRoot().fetchSemanticsNode().size.width
        for (at in listOf(seen(0f, 0f), seen(1f, 1f))) assertTrue("$at in $wide, $top..$low", at.x >= -1f && at.x <= wide + 1f && at.y >= top - 1f && at.y <= low + 1f)
    }
    /** The places of an ellipse on the screen, its arrow last. */
    private fun knobs(): List<Offset> {
        val v = edit.masks.first().pieces[0].v
        val quarter = edit.cut.quarter % 2
        // it is told in parts of the longer side
        val long = maxOf(source.width, source.height).toFloat()
        fun edge(deg: Float, r: Float) = Math.toRadians(deg.toDouble()).let { com.xlab.core.edit.Spot(v[0] + (kotlin.math.cos(it) * r * long / source.width).toFloat(), v[1] + (kotlin.math.sin(it) * r * long / source.height).toFloat()) }
        assertEquals(0, quarter)
        return listOf(edge(v[4], v[2]), edge(v[4] + 180, v[2]), edge(v[4] + 90, v[3]), edge(v[4] - 90, v[3]), edge(v[4] + 45, maxOf(v[2], v[3]) + 0.08f / close())).map { seen(it) }
    }
    private fun circle(vararg v: Float) = Mask("M", listOf(Piece(PieceKind.RADIAL, v.toList())), Adjust(contrast = 0.1f))

    /** A mask can be much larger than the photo. Everything it is held at is seen as soon as it is opened, and can be pulled. */
    @Test fun allOfALargeMaskIsSeenAndHeld() {
        for (v in listOf(floatArrayOf(0.5f, 0.5f, 0.9f, 0.8f, 30f, 0.5f), floatArrayOf(1f, 0f, 1.2f, 0.4f, 200f, 0.5f), floatArrayOf(0f, 1f, 0.1f, 0.7f, 80f, 0.5f), floatArrayOf(2f, 2f, 2f, 2f, 0f, 0.5f), floatArrayOf(-1f, 0.5f, 0.05f, 0.05f, 0f, 0.5f))) {
            if (v[0] == 0.5f) show(PhotoEdit(masks = listOf(circle(*v)))) else { rule.runOnIdle { history = com.xlab.core.edit.History(PhotoEdit(masks = listOf(circle(*v)))) }; rule.waitForIdle() }
            if (v[0] == 0.5f) tool("Masks") else { tool("Edit"); tool("Masks") }
            press("M")
            assertTrue("${v.toList()} ${close()}", close() < 1f)
            val all = knobs()
            all.forEachIndexed { i, at -> assertSeen("${v.toList()} knob $i", at) }
            assertSeen("middle", seen(com.xlab.core.edit.Spot(v[0], v[1])))
            assertPhotoSeen()
            if (v[0] == 0.5f) picture("mask-far")
            // the arrow turns it by a quarter
            val middle = seen(com.xlab.core.edit.Spot(v[0], v[1]))
            val from = all[4] - middle
            val was = close()
            root { go(all[4], middle + Offset(-from.y, from.x)) }
            assertEquals("${v.toList()}", (v[4] + 90f) % 360f, mask.pieces[0].v[4], 4f)
            assertEquals(v.toList().take(4), mask.pieces[0].v.take(4))
            // it stays as it lies while it is changed
            assertEquals(was, close(), 0f)
            undo()
            if (v[2] < 0.4f) continue
            root { go(all[0], middle + (all[0] - middle) * 0.5f) }
            assertEquals("${v.toList()}", v[2] / 2, mask.pieces[0].v[2], 0.05f)
            undo()
        }
    }

    @Test fun allOfALargeGradientIsSeenAndHeld() {
        show(PhotoEdit(masks = listOf(Mask("M", listOf(Piece(PieceKind.LINEAR, listOf(-0.6f, 0.5f, 1.8f, 1.6f))), Adjust(contrast = 0.1f)))))
        tool("Masks")
        press("M")
        val a = seen(com.xlab.core.edit.Spot(-0.6f, 0.5f))
        val b = seen(com.xlab.core.edit.Spot(1.8f, 1.6f))
        assertSeen("from", a)
        assertSeen("to", b)
        root { go(b, seen(0.5f, 0.9f)) }
        assertEquals(listOf(-0.6f, 0.5f, 0.5f, 0.9f), mask.pieces[0].v.map { Math.round(it * 20) / 20f })
    }

    /** Turned, cut to a small part and tilted, the photo is still where it can be seen, and so are the handles. */
    @Test fun aLargeMaskOnAPhotoThatWasCut() {
        for ((i, cut) in listOf(Edit(quarter = 1, shape = "1:1"), Edit(quarter = 3, vertical = 0.6f), Edit(vertical = 1f, horizontal = 1f)).withIndex()) {
            val start = PhotoEdit(cut = cut, masks = listOf(circle(0.4f, 0.6f, 0.9f, 0.7f, 0f, 0.5f)))
            if (i == 0) show(start) else { rule.runOnIdle { history = com.xlab.core.edit.History(start) }; tool("Edit") }
            tool("Masks")
            press("M")
            assertTrue("$cut ${close()}", close() in 0.02f..0.99f)
            assertPhotoSeen()
            assertSeen("middle", seen(com.xlab.core.edit.Spot(0.4f, 0.6f)))
            // straight tilts can put an edge behind whoever looks
            if (i < 2) for (x in listOf(-0.5f, 1.3f)) assertSeen("$cut $x", seen(com.xlab.core.edit.Spot(x, 0.6f)))
        }
    }

    /** A small part of the photo is kept, so the same mask reaches many times as far. */
    @Test fun aLargeMaskOnASmallPartOfThePhoto() {
        val cuts = listOf(Edit(zoom = 6f, x = 0f, y = 1f), Edit(shape = "free", wide = 0.08f, high = 1f), Edit(shape = "free", wide = 1f, high = 0.08f))
        for ((i, cut) in cuts.withIndex()) {
            val start = PhotoEdit(cut = cut, masks = listOf(circle(2f, -1f, 2f, 1.5f, 0f, 0.5f)))
            if (i == 0) show(start) else { rule.runOnIdle { history = com.xlab.core.edit.History(start) }; tool("Edit") }
            tool("Masks")
            press("M")
            knobs().forEachIndexed { k, at -> assertSeen("$cut knob $k", at) }
            assertSeen("$cut photo", seen(0.5f, 0.5f))
        }
    }

    @Test fun twoFingersMakeThePhotoSmallerAndTwoTapsBringItBack() {
        show()
        tool("Masks")
        add("Circle")
        val v = mask.pieces[0].v
        val n = steps
        val fits = seen(0f, 0f)
        assertEquals(1f, close(), 0f)
        pinch(0.4f)
        assertEquals(0.4f, close(), 0.03f)
        pinch(0.2f)
        assertEquals(0.25f, close(), 0.01f)
        // all of it is seen, so nothing sharper is asked for
        assertEquals(null, part)
        rule.onNodeWithText("Tap twice for full size").assertIsDisplayed()
        picture("mask-zoomed-out")
        // beside the photo a finger far from every handle moves nothing, on it the whole shape
        for ((x, y) in listOf(1.5f to 0.5f, -0.5f to 0.5f, 0.5f to 1.9f, 0.5f to -0.9f)) root { go(seen(x, y), seen(x, y) + Offset(60f, 60f)) }
        assertEquals(v to n, mask.pieces[0].v to steps)
        root { go(seen(0.05f, 0.05f), seen(0.25f, 0.05f)) }
        assertEquals(0.7f, mask.pieces[0].v[0], 0.02f)
        undo()
        rule.mainClock.advanceTimeBy(3_500)
        assertTrue(rule.onAllNodes(hasText("Tap twice for full size")).fetchSemanticsNodes().isEmpty())
        twice(seen(0.5f, 0.5f))
        assertEquals(1f, close(), 0f)
        assertEquals(fits, seen(0f, 0f))
        assertEquals(v to n, mask.pieces[0].v to steps)
        // the same close up, and for TalkBack
        pinch(2.5f)
        assertTrue(close() > 2f)
        twice(seen(0.5f, 0.5f))
        assertEquals(1f, close(), 0f)
        pinch(0.5f)
        action("Show it in full size")
        assertEquals(1f, close(), 0f)
        // two slow ones are two touches
        pinch(0.5f)
        root { down(seen(0.5f, 0.5f)); up(); advanceEventTime(900); down(seen(0.5f, 0.5f)); up() }
        assertTrue(close() < 0.6f)
        // and neither two quick pulls nor two quick touches with two fingers are two taps
        val small = close()
        val c = seen(0.5f, 0.5f)
        root { repeat(2) { down(c); moveBy(Offset(60f, 0f)); moveBy(Offset(-60f, 0f)); up(); advanceEventTime(60) } }
        assertEquals(small, close(), 0f)
        rule.mainClock.advanceTimeBy(1_000)
        root { advanceEventTime(1_000); repeat(2) { down(0, c); down(1, c + Offset(90f, 0f)); up(1); up(0); advanceEventTime(60) } }
        assertEquals(small, close(), 0.001f)
    }

    /** The largest there is needs more than any other, and two fingers get there as well. */
    @Test fun twoFingersReachTheLargestMask() {
        show(PhotoEdit(masks = listOf(circle(2f, 2f, 2f, 2f, 0f, 0.5f), circle(0.5f, 0.5f, 0.1f, 0.1f, 0f, 0.5f).copy(name = "Small"))))
        tool("Masks")
        press("M")
        val all = close()
        assertTrue("$all", all < 0.25f)
        twice(seen(0.5f, 0.5f))
        assertEquals(1f, close(), 0f)
        pinch(0.3f)
        pinch(0.3f)
        assertEquals(all, close(), 0.001f)
        knobs().forEachIndexed { i, at -> assertSeen("knob $i", at) }
        // and in the opposite corner
        val first = history
        rule.runOnIdle { history = com.xlab.core.edit.History(edit.copy(masks = listOf(circle(-1f, -1f, 2f, 2f, 0f, 0.5f), edit.masks[1]))) }
        press("M")
        twice(seen(0.5f, 0.5f))
        if (close() < 1f) twice(seen(0.5f, 0.5f))
        assertEquals(1f, close(), 0f)
        pinch(0.3f)
        pinch(0.3f)
        knobs().forEachIndexed { i, at -> assertSeen("opposite knob $i", at) }
        rule.runOnIdle { history = first }
        press("M")
        // who looks closely at a place stays there with another mask
        press("Small")
        twice(seen(0.5f, 0.5f))
        pinch(3f)
        val near = close()
        assertTrue(near > 2f)
        press("M")
        assertEquals(near, close(), 0f)
    }

    /** At its usual size what lies outside can be reached with two fingers, and two taps show all of it again. */
    @Test fun aLargeMaskIsFoundAgain() {
        show(PhotoEdit(masks = listOf(circle(1.4f, 0.5f, 0.3f, 0.3f, 0f, 0.5f))))
        tool("Masks")
        press("M")
        val all = close()
        assertTrue(all < 1f)
        twice(seen(0.5f, 0.5f))
        assertEquals(1f, close(), 0f)
        val c = seen(0.5f, 0.5f)
        // one that can be moved to its handles, and no further than that
        root { down(0, c); down(1, c + Offset(80f, 0f)); for (k in 1..60) { moveBy(0, Offset(-20f, 0f)); moveBy(1, Offset(-20f, 0f)) }; up(0); up(1) }
        assertSeen("right edge", knobs()[0])
        assertEquals(1f, close(), 0.01f)
        twice(knobs()[0])
        assertEquals(all, close(), 0.001f)
    }

    /** A photo that became small for a large mask is as large as it fits again where nothing else is to be seen. */
    @Test fun thePhotoIsLargeAgainForEverythingElse() {
        show(PhotoEdit(masks = listOf(circle(0.5f, 0.5f, 1.5f, 1.5f, 0f, 0.5f), Mask("Small", listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.2f, 0f, 0.5f)))), Mask("B", listOf(Piece(PieceKind.BRUSH))))))
        tool("Masks")
        press("M")
        val all = close()
        assertTrue(all < 1f)
        section("Light")
        assertEquals(1f, close(), 0f)
        shape()
        assertEquals(all, close(), 0.001f)
        press("Small")
        assertEquals(1f, close(), 0f)
        press("M")
        assertEquals(all, close(), 0.001f)
        press("B")
        assertEquals(1f, close(), 0f)
        press("M")
        // the room for the photo is another one, and comes a moment later
        tool("Edit")
        assertEquals(1f, close(), 0f)
        tool("Masks")
        assertEquals(all, close(), 0.001f)
        // with less room it is all of it again
        below = 420.dp
        rule.waitForIdle()
        assertTrue("$all ${close()}", close() < all - 0.02f)
        knobs().forEachIndexed { i, at -> assertSeen("knob $i", at) }
        // but who has looked elsewhere since stays there
        twice(seen(0.5f, 0.5f))
        below = 16.dp
        rule.waitForIdle()
        assertEquals(1f, close(), 0f)
        tool("Crop")
        assertEquals(1f, close(), 0f)
    }

    @Test fun whatWouldNotFitIsNotDuplicated() {
        val points = List(1_500) { com.xlab.core.edit.Spot((it % 50) / 50f, (it / 50) / 30f) }
        show(PhotoEdit(masks = listOf(Mask("Full", listOf(Piece(PieceKind.BRUSH, strokes = List(6) { com.xlab.core.edit.Stroke(points, 0.005f) }))))))
        tool("Masks")
        press("Full")
        more("Duplicate")
        assertEquals(listOf("Full"), edit.masks.map { it.name })
        rule.onNodeWithText("no room for more", substring = true).assertIsDisplayed()
    }

    /** With nothing before it, a part that takes away would leave a mask that covers nothing. */
    @Test fun theFirstPartIsAlwaysAdded() {
        show()
        tool("Masks")
        add("Gradient")
        part("Take away from it", "Circle")
        say("Gradient")
        say("Delete part")
        assertEquals(listOf(PieceKind.RADIAL to Join.ADD), mask.pieces.map { it.kind to it.join })
    }

    /** The choice can end between two looks at it. Then no part is added, and nothing crashes. */
    @Test fun aPartForAMaskThatIsNoLongerChosenIsNotAdded() {
        val t = EditTools()
        // whoever looks up the chosen mask finds the choice gone right after
        val masks = object : AbstractList<Mask>() {
            override val size = kept.size
            override fun get(index: Int) = kept[index].also { t.mask = null }
        }
        val before = PhotoEdit(masks = masks)
        val made = mutableListOf<PhotoEdit>()
        val act = EditActions(change = { to, _ -> made += to })
        val choice = MaskChoice(before, t, act, Touching(before, act, t, source))
        t.mask = 0
        choice.part(Join.ADD, PieceKind.RADIAL)
        assertEquals(emptyList<PhotoEdit>(), made)
    }

    @Test fun copiesHaveNamesOfTheirOwn() {
        show(PhotoEdit(masks = kept.take(1)))
        tool("Masks")
        press("A")
        more("Duplicate")
        press("A")
        more("Duplicate")
        assertEquals(setOf("A", "A copy", "A copy 2"), edit.masks.map { it.name }.toSet())
    }

    @Test fun theEdgesOfATurnedEllipseFollowTheFinger() {
        // its wide side lies from the upper left to the lower right
        show(PhotoEdit(masks = listOf(Mask("M", listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.1f, 30f, 0.5f))), Adjust(contrast = 0.1f)))))
        tool("Masks")
        press("M")
        on {
            val c = kotlin.math.cos(Math.toRadians(30.0)).toFloat()
            fun edge(r: Float) = Offset(width * (0.5f + r * c), height * 0.5f + width * r * 0.5f)
            go(edge(0.2f), edge(0.3f))
        }
        assertEquals(listOf(0.3f, 0.1f, 30f), mask.pieces[0].v.slice(2..4).map { Math.round(it * 100) / 100f })
    }

    /** The photo stands and is cut, and the red with it. */
    @Test fun theRedLiesWhereTheMaskDoes() {
        show(PhotoEdit(cut = Edit(quarter = 1, shape = "1:1")))
        tool("Masks")
        // its full side is at the top of the screen
        add("Gradient")
        repeat(4) { Thread.sleep(60); rule.waitForIdle() }
        fun red(y: Float): Int {
            val b = photo.getBoundsInRoot()
            val pixels = rule.onRoot().captureToImage().asAndroidBitmap()
            val scale = pixels.width / rule.onRoot().getBoundsInRoot().right.value
            val wide = (b.right - b.left).value
            // the photo is a square in the middle
            val v = pixels.getPixel((wide * 0.62f * scale).toInt(), (((b.top + b.bottom).value / 2 + (y - 0.5f) * wide) * scale).toInt())
            return (v shr 16 and 255) - (v and 255)
        }
        assertTrue("${red(0.1f)} ${red(0.9f)}", red(0.1f) > red(0.9f) + 60)
    }

    @Test fun toneBelongsToAllOfTheMaskAndResetTakesItBack() {
        show(PhotoEdit(masks = kept.take(1)))
        tool("Masks")
        press("A")
        section("Color")
        slide("Tone", 0.5f)
        slide("Tone color", 200f)
        slide("Warmth", 0.3f)
        rule.waitForIdle()
        assertEquals(com.xlab.core.edit.Grading(all = com.xlab.core.edit.Shade(hue = 200f, saturation = 0.5f)), mask.adjust.grading)
        tap("Reset")
        rule.waitForIdle()
        assertEquals("the light stays", Adjust(contrast = 0.1f), mask.adjust)
    }

    @Test fun aStrokeIsKeptShortOnThePhotoAndNoDenserThanAsked() {
        show()
        tool("Masks")
        add("Brush")
        more("Most the brush paints")
        rule.onNode(androidx.compose.ui.test.hasSetTextAction()).performTextReplacement("40")
        rule.onNodeWithText("Set").performClick()
        rule.waitForIdle()
        on { down(at(0.5f, 0.5f)); for (k in 1..200) moveTo(at(0.5f + 0.004f * k, 0.5f + 0.0015f * k)); up() }
        val s = mask.pieces[0].strokes.single()
        assertEquals(0.4f, s.density, 0f)
        assertTrue("${s.points.size}", s.points.size < 60)
        assertTrue(s.points.all { it.x in 0f..1f && it.y in 0f..1f })
        assertEquals("where it left the photo", 1f to 0.6875f, s.points.first { it.x == 1f }.let { it.x to Math.round(it.y * 10_000) / 10_000f }.let { (x, y) -> x to if (kotlin.math.abs(y - 0.6875f) < 0.02f) 0.6875f else y })
    }

    @Test fun aNewMaskTakesTheFirstFreeName() {
        show()
        tool("Masks")
        repeat(3) { add("Circle") }
        press("Mask 2")
        more("Delete the mask")
        add("Gradient")
        assertEquals(listOf("Mask 1", "Mask 3", "Mask 2"), edit.masks.map { it.name })
    }

    /** The notes of a photo hold only so much. A stroke that would never be saved is not taken, and it says why. */
    @Test fun aPhotoFullOfStrokesTakesNoMore() {
        val points = List(1_500) { com.xlab.core.edit.Spot((it % 50) / 50f, (it / 50) / 30f) }
        val many = List(12) { com.xlab.core.edit.Stroke(points, 0.005f) }
        show(PhotoEdit(masks = listOf(Mask("Full", listOf(Piece(PieceKind.BRUSH, strokes = many))))))
        tool("Masks")
        press("Full")
        on { go(at(0.3f, 0.4f), at(0.7f, 0.4f)) }
        assertEquals(12, mask.pieces[0].strokes.size)
        rule.onNodeWithText("no room for more brush strokes", substring = true).assertIsDisplayed()
    }

    @Test fun brightnessAndColorAreTapped() {
        show()
        tool("Masks")
        add("Brightness")
        on { click(at(0.5f, 0.1f)) }
        val v = mask.pieces[0].v
        assertTrue("$v", v[0] < v[1] && v[1] < v[2] && v[2] < v[3])
        slide("Darkest", 0.9f)
        rule.waitForIdle()
        assertTrue("${mask.pieces[0].v}", mask.pieces[0].v[1] == 0.9f && mask.pieces[0].v[2] >= 0.9f)
        add("Color")
        assertEquals(2, edit.masks.size)
        // the box is brown
        on { click(at(0.5f, 0.7f)) }
        edit.masks[1].pieces[0].v.let { (_, red, green, blue) -> assertTrue("$red $green $blue", red > green + 0.05f && green > blue + 0.05f) }
        repeat(7) { k -> on { click(at(0.1f + 0.1f * k, 0.2f + 0.1f * k)) } }
        // the first number is the range, and then at most five colors
        assertEquals(1 + 5 * 3, edit.masks[1].pieces[0].v.size)
        picture("mask-color")
        slide("Spread", 0.6f)
        assertEquals(0.6f, edit.masks[1].pieces[0].v[0], 0f)
    }

    @Test fun partsAreAddedTakenAwayInvertedAndDeleted() {
        show()
        tool("Masks")
        add("Gradient")
        part("Take away from it", "Circle")
        only("Brightness")
        assertEquals(listOf(Join.ADD, Join.SUBTRACT, Join.INTERSECT), mask.pieces.map { it.join })
        picture("mask-parts")
        say("without Circle")
        more("Everything but this part")
        assertEquals(listOf(false, true, false), mask.pieces.map { it.inverted })
        assertTrue(said("without all but Circle"))
        say("Delete part")
        assertEquals(listOf(PieceKind.LINEAR, PieceKind.LIGHT), mask.pieces.map { it.kind })
        assertTrue(said("Gradient") && said("only in Brightness"))
        say("Gradient")
        say("Delete part")
        // the last one goes with its mask
        assertTrue(said("Brightness") && !said("Gradient") && !said("Delete part"))
        assertEquals(listOf(Join.ADD), mask.pieces.map { it.join })
        say("Everything else")
        assertTrue(mask.inverted && !mask.pieces[0].inverted)
        say("Everything else")
        assertTrue(!mask.inverted)
        more("Delete the mask")
        assertEquals(emptyList<Mask>(), edit.masks)
        rule.onNodeWithText("Light").assertIsNotEnabled()
        undo()
        assertEquals(1, edit.masks.size)
    }

    @Test fun theMenuOfAMask() {
        show(PhotoEdit(masks = listOf(Mask("Sky", listOf(Piece(PieceKind.LINEAR, listOf(0.5f, 0.2f, 0.5f, 0.6f))), Adjust(exposure = -1f)))))
        tool("Masks")
        press("Sky")
        fun names() = edit.masks.map { it.name }
        more("Duplicate for everything else")
        assertEquals(listOf("Sky", "Sky copy"), names())
        assertEquals(listOf(false, true), edit.masks.map { it.inverted })
        more("Move forward")
        assertEquals(listOf("Sky copy", "Sky"), names())
        more("Hide")
        assertEquals(listOf(false, true), edit.masks.map { it.shown })
        more("Show again")
        more("Delete the mask")
        assertEquals(listOf("Sky"), names())
        press("Sky")
        more("Rename")
        rule.onNodeWithText("Save").performClick()
        rule.waitForIdle()
        assertEquals(listOf("Sky"), names())
        section("Light")
        slide("Amount", 0.4f)
        assertEquals(0.4f, mask.amount, 0f)
        tap("Reset")
        rule.waitForIdle()
        // the amount is no slider of the light
        assertEquals(0f, mask.adjust.exposure, 0f)
        assertEquals(0.4f, mask.amount, 0f)
    }

    @Test fun theCrossLeavesTheMasksAsTheyWere() {
        val one = PhotoEdit(masks = listOf(Mask("Sky", listOf(Piece(PieceKind.LINEAR, listOf(0.5f, 0.2f, 0.5f, 0.6f))), Adjust(exposure = -1f))))
        show(one)
        tool("Masks")
        add("Circle")
        button("Leave it as it was").performClick()
        rule.waitForIdle()
        assertEquals(one, edit)
        undo()
        assertEquals(2, edit.masks.size)
        // a step back can take away the mask that is open
        tool("Masks")
        press("Mask 1")
        section("Light")
        undo()
        assertEquals(one, edit)
        assertTrue(!there("Exposure"))
    }

    /** A photo that stands, so it lies under the strips. */
    private fun upright() {
        val lying = source
        source = com.xlab.core.raw.PackedImage(450, 600, IntArray(270_000) { i -> lying.data[(i % 450) * 600 + i / 450] })
    }

    /** The strips stand at the sides and leave the middle free. The photo is as wide as the screen while a mask is shaped, and nearly while it changes something. */
    @Test fun thePhotoIsLargeAndItsMiddleIsFree() {
        upright()
        show()
        tool("Masks")
        fun wide() = (seen(1f, 0f) - seen(0f, 0f)).getDistance() / rule.density.density
        fun free(where: String) {
            assertEquals(where, 393f, wide(), 1f)
            val r = photo.fetchSemanticsNode().boundsInRoot
            val side = 60 * rule.density.density
            val middle = androidx.compose.ui.geometry.Rect(r.left + side, r.top, r.right - side, r.bottom)
            val over = rule.onAllNodes(androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().filter { it.boundsInRoot.overlaps(middle) && it.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() != "The photo as it will be saved" }
            assertEquals(where, emptyList<Any>(), over.map { it.config })
        }
        free("no mask")
        for (kind in listOf("Brush", "Gradient", "Circle", "Brightness", "Color")) { add(kind); free(kind) }
        part("Add to it", "Circle")
        part("Take away from it", "Gradient")
        free("three parts")
        picture("mask-strips")
        for (name in maskParts) { section(name); assertEquals(name, 393f, wide(), 1f) }
        picture("mask-strips-detail")
    }

    /** A number in the strip opens its slider, up is more, two taps set it back, and another tap on the number puts it away. */
    @Test fun featherIsPulledUpwards() {
        upright()
        show()
        tool("Masks")
        add("Circle")
        assertTrue(!there("Feather slider"))
        press("Feather")
        picture("mask-feather")
        val n = steps
        val slider = button("Feather slider")
        slider.performTouchInput { down(center); repeat(5) { moveBy(Offset(0f, -height * 0.05f)) }; up() }
        rule.waitForIdle()
        assertTrue("${mask.pieces[0].v}", mask.pieces[0].v[5] in 0.65f..0.9f)
        assertEquals(n + 1, steps)
        rule.onNodeWithText("Feather ${Math.round(mask.pieces[0].v[5] * 100)}").assertIsDisplayed()
        slider.performTouchInput { down(center); repeat(12) { moveBy(Offset(0f, height * 0.1f)) }; up() }
        rule.waitForIdle()
        assertEquals(0f, mask.pieces[0].v[5], 0f)
        slider.performTouchInput { doubleClick() }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0.5f, mask.pieces[0].v[5], 0f)
        press("Feather")
        assertTrue(!there("Feather slider"))
        // a finger on a strip moves no mask
        val v = mask.pieces[0].v
        val b = button("Feather").fetchSemanticsNode().boundsInRoot
        assertTrue("on the photo", b.bottom + 3f < photo.fetchSemanticsNode().boundsInRoot.bottom)
        root { down(Offset(b.right + 4f, b.bottom + 3f)); repeat(8) { moveBy(Offset(0f, -20f)) }; up() }
        assertEquals(v, mask.pieces[0].v)
    }

    /** The way back leads from the sliders to the shape first, and takes away the list of kinds. */
    @Test fun backLeadsToTheShapeFirst() {
        show()
        tool("Masks")
        fun back() { rule.runOnUiThread { (rule as androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>).activity.let { it as androidx.activity.ComponentActivity }.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle() }
        press("New mask")
        picture("mask-kinds")
        back()
        assertEquals(PhotoEdit(), edit)
        assertTrue(there("New mask") && rule.onAllNodes(word("Circle")).fetchSemanticsNodes().isEmpty())
        add("Circle")
        section("Light")
        assertTrue(!there("New mask"))
        back()
        assertTrue(there("New mask") && there("Mask 1"))
        back()
        assertTrue(!there("New mask"))
        assertEquals(1, edit.masks.size)
    }

    /** The red of a circle or a gradient is where its handles are, in the same frame, and the same as the fine one that follows. */
    @Test fun theRedMovesWithTheHandles() {
        for ((name, piece, grip) in listOf(
            Triple("circle", Piece(PieceKind.RADIAL, listOf(0.3f, 0.5f, 0.12f, 0.12f, 0f, 0.2f)), 0.3f to 0.5f),
            Triple("gradient", Piece(PieceKind.LINEAR, listOf(0.2f, 0.5f, 0.4f, 0.5f)), 0.3f to 0.5f),
        )) {
            if (name == "circle") { show(PhotoEdit(masks = listOf(Mask("M", listOf(piece), Adjust(exposure = 0.01f))))); tool("Masks") }
            else { rule.runOnIdle { history = com.xlab.core.edit.History(PhotoEdit(masks = listOf(Mask("M", listOf(piece), Adjust(exposure = 0.01f))))) }; rule.waitForIdle() }
            if (name == "circle") tap("M")
            rule.waitForIdle()
            /** How much redder a place is than the photo there. Beside the middle, where no handle lies. */
            fun red(x: Float, y: Float): Int {
                val b = photo.captureToImage().asAndroidBitmap()
                val v = b.getPixel((b.width * x).toInt(), (b.height * y).toInt())
                val plain = source.data[(y * 450).toInt() * 600 + (x * 600).toInt()]
                return (v shr 16 and 255) - (v shr 8 and 255) - ((plain shr 22 and 255) - (plain shr 12 and 255))
            }
            // the last two are where the circle fades
            val places = listOf(0.1f, 0.3f, 0.45f, 0.6f, 0.75f, 0.9f, 0.5f, 0.7f)
            fun row() = photo.captureToImage().asAndroidBitmap().let { b -> List(b.width) { x -> b.getPixel(x, (b.height * 0.45f).toInt()) } }
            rule.mainClock.autoAdvance = false
            photo.performTouchInput { down(p(grip.first, grip.second)) }
            photo.performTouchInput { moveTo(p(grip.first + 0.1f, grip.second)) }
            photo.performTouchInput { moveTo(p(grip.first + 0.3f, grip.second)) }
            rule.mainClock.advanceTimeByFrame()
            rule.mainClock.advanceTimeByFrame()
            val now = places.map { red(it, 0.45f) }
            val quick = row()
            if (name == "circle") assertTrue("$now", now[3] > now[1] + 60) else assertTrue("$now", now[2] > now[5] + 60)
            // the finger rests, and the fine one comes
            rule.mainClock.autoAdvance = true
            rule.mainClock.advanceTimeBy(300)
            repeat(5) { Thread.sleep(60); rule.waitForIdle() }
            val fine = places.map { red(it, 0.45f) }
            now.zip(fine).forEach { (a, b) -> assertEquals("$name $now $fine", b.toFloat(), a.toFloat(), 12f) }
            assertTrue("$name: the fine one did not come", quick != row())
            // and on, now that there is a fine one of another place
            rule.mainClock.autoAdvance = false
            photo.performTouchInput { moveTo(p(grip.first, grip.second)) }
            rule.mainClock.advanceTimeByFrame()
            rule.mainClock.advanceTimeByFrame()
            // the first picture after a rest is still the one before
            photo.captureToImage()
            rule.mainClock.advanceTimeByFrame()
            val back = places.map { red(it, 0.45f) }
            if (name == "circle") assertTrue("$back", back[1] > back[3] + 60) else assertTrue("$back", back[0] > back[2] + 60)
            rule.mainClock.autoAdvance = true
            photo.performTouchInput { up() }
            rule.waitForIdle()
        }
    }

    /** The small red made while a finger moves covers what the fine one does, up to the very edge, however the photo is turned, cut or tilted. */
    @Test fun theSmallRedCoversTheSame() {
        val circle = Piece(PieceKind.RADIAL, listOf(0.55f, 0.45f, 0.25f, 0.15f, 25f, 0.5f))
        val side = Piece(PieceKind.LINEAR, listOf(0.3f, 0.2f, 0.6f, 0.8f))
        val masks = listOf(listOf(circle), listOf(side), listOf(side, circle.copy(join = Join.SUBTRACT)), listOf(side, circle.copy(join = Join.INTERSECT, inverted = true)))
        val cuts = listOf(
            Edit(), Edit(quarter = 1), Edit(quarter = 3, angle = 4f, shape = "1:1"), Edit(angle = -6f, zoom = 1.6f, x = 0.3f), Edit(vertical = 0.3f, horizontal = -0.2f), Edit(zoom = 2f, x = 0.37f, y = 0.61f),
            Edit(zoom = 6f, x = 0.6f, y = 0.4f), Edit(quarter = 2, shape = "free", x = 0.55f, y = 0.5f, wide = 0.5f, high = 0.17f), Edit(vertical = -0.5f, angle = 3f, zoom = 3f, y = 0.3f),
            // with corners that stay empty
            Edit(vertical = 0.4f, horizontal = 0.3f, fill = false),
        )
        val photo = com.xlab.core.raw.PackedImage(900, 675, IntArray(900 * 675))
        for (pieces in masks) for (inverted in listOf(false, true)) for (border in listOf("none", "white")) for (cut in cuts) {
            val m = Mask("", pieces, inverted = inverted)
            val fine = com.xlab.camera.save.coverOf(com.xlab.core.edit.maskPicture(m, photo), 900, 675, PhotoEdit(cut = cut, extras = Extras(border = border)), 0xff3b30, 0.5f)
            val small = com.xlab.camera.ui.edit.smallRed(m, com.xlab.camera.ui.edit.looksFor(cut, border, photo)).picture
            assertEquals("as many places for a part as for all of it", 240, maxOf(small.width, small.height))
            // each on a canvas of the same size, as on the screen
            fun android.graphics.Bitmap.shown() = android.graphics.Bitmap.createScaledBitmap(this, 480, 480, true)
            val a = fine.shown()
            val b = small.shown()
            // where the photo, its border or an empty corner ends a smooth stretch mixes both, but never further in than one small place
            val p = com.xlab.core.render.Placing(cut, 900, 675, border)
            fun nothing(u: Float, v: Float) = p.onBorder(u, v) || p.leavesEmpty && p.toOriginal(u, v).let { it.x !in 0f..1f || it.y !in 0f..1f }
            fun rim(x: Int, y: Int) = (border != "none" || p.leavesEmpty) && (-9..9 step 9).flatMap { dx -> (-9..9 step 9).map { dy -> nothing((x + dx + 0.5f) / 480, (y + dy + 0.5f) / 480) } }.toSet().size > 1
            val places = (0 until 480 step 15) + 479
            for (y in places) for (x in places) if (!rim(x, y)) assertEquals("$pieces $inverted $border $cut at $x $y", (a.getPixel(x, y) ushr 24).toFloat(), (b.getPixel(x, y) ushr 24).toFloat(), 2.5f)
        }
    }

    /** The places of the small red are remembered, but not longer than they are right. */
    @Test fun theSmallRedFollowsANewCutAndBorder() {
        val mask = Mask("M", listOf(Piece(PieceKind.LINEAR, listOf(0.4f, 0.5f, 0.6f, 0.5f))), Adjust(exposure = 0.01f))
        show(PhotoEdit(masks = listOf(mask)))
        tool("Masks")
        tap("M")
        fun reds(): List<Int> = photo.captureToImage().asAndroidBitmap().let { b -> List(40) { x -> b.getPixel(b.width * (2 * x + 1) / 80, b.height / 5).let { (it shr 16 and 255) - (it shr 8 and 255) } } }
        fun drag(): Pair<List<Int>, List<Int>> {
            rule.mainClock.autoAdvance = false
            photo.performTouchInput { down(p(0.5f, 0.5f)) }
            for (x in listOf(0.53f, 0.56f)) photo.performTouchInput { moveTo(p(x, 0.5f)) }
            rule.mainClock.advanceTimeByFrame()
            photo.captureToImage()
            rule.mainClock.advanceTimeByFrame()
            val quick = reds()
            rule.mainClock.autoAdvance = true
            rule.mainClock.advanceTimeBy(300)
            repeat(5) { Thread.sleep(60); rule.waitForIdle() }
            photo.captureToImage()
            return (quick to reds()).also { photo.performTouchInput { up() }; rule.waitForIdle() }
        }
        for ((cut, border) in listOf(Edit() to "none", Edit(zoom = 2.5f, x = 0.6f) to "none", Edit(zoom = 2.5f, x = 0.6f) to "white", Edit() to "white")) {
            rule.runOnIdle { history = com.xlab.core.edit.History(PhotoEdit(masks = listOf(mask), cut = cut, extras = Extras(border = border))) }
            repeat(8) { Thread.sleep(60); rule.mainClock.advanceTimeBy(100); rule.waitForIdle() }
            val (quick, fine) = drag()
            // the place where a border ends is softer, and the handle lies on a few
            val off = quick.zip(fine).count { (a, b) -> kotlin.math.abs(a - b) > 14 }
            assertTrue("$cut $border: $off\n$quick\n$fine", off <= 1)
            assertTrue("$fine", fine.max() > fine.min() + 60)
            // the first lies on the border, if there is one
            assertEquals("$cut $border", fine.first().toFloat(), quick.first().toFloat(), 14f)
        }
    }

    /** Red shows what is covered while a finger shapes it, and is gone once the photo is looked at. */
    @Test fun theRedComesAndGoes() {
        fun red(): Float {
            repeat(4) { Thread.sleep(60); rule.waitForIdle() }
            val b = photo.getBoundsInRoot()
            val pixels = rule.onRoot().captureToImage().asAndroidBitmap()
            val scale = pixels.width / rule.onRoot().getBoundsInRoot().right.value
            val v = pixels.getPixel(((b.left + (b.right - b.left) * 0.5f).value * scale).toInt() + 40, ((b.top + (b.bottom - b.top) * 0.45f).value * scale).toInt())
            return ((v shr 16 and 255) - (v and 255)) / 255f
        }
        show()
        tool("Masks")
        val plain = red()
        add("Circle")
        assertTrue("it changes nothing yet, so it is shown", red() > plain + 0.15f)
        section("Light")
        assertEquals(plain, red(), 0.02f)
        slide("Contrast", 0.02f)
        shape()
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(plain, red(), 0.03f)
        photo.performTouchInput { down(center); moveBy(Offset(20f, 0f)) }
        rule.waitForIdle()
        assertTrue(red() > plain + 0.15f)
        photo.performTouchInput { up() }
        rule.waitForIdle()
        assertTrue("it stays for a moment", red() > plain + 0.15f)
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(plain, red(), 0.03f)
        // a slider of the shape shows it as well, and so does a button
        press("Feather")
        rule.mainClock.advanceTimeBy(1_500)
        button("Feather slider").performTouchInput { down(center); repeat(4) { moveBy(Offset(0f, -height * 0.05f)) } }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_500)
        assertTrue("as long as the finger is on it", red() > plain + 0.15f)
        button("Feather slider").performTouchInput { up() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(plain, red(), 0.03f)
        repeat(2) { say("Everything else") }
        assertTrue(red() > plain + 0.15f)
        rule.mainClock.advanceTimeBy(1_500)
        assertEquals(plain, red(), 0.03f)
        more("Always show it in red")
        assertTrue(red() > plain + 0.15f)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun aSmallScreenIsEnough() = fits("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theLargestTextFits() = fits("largest")

    private fun fits(name: String) {
        show()
        tool("Masks")
        add("Brush")
        button("New mask").assertIsDisplayed()
        for (n in listOf("Brush size", "Feather", "Strength", "Erase", "Everything else", "Delete Mask 1", "Mask 1", "Add or take away")) reach(button(n)).assertIsDisplayed()
        reach(button("More about Mask 1")).assertIsDisplayed()
        for (n in listOf("Leave it as it was", "Done")) button(n).assertIsDisplayed()
        picture("mask-$name")
        section("Light")
        for (n in listOf("Amount", "Exposure")) reach(button(n)).assertIsDisplayed()
        picture("mask-$name-light")
        assertTrue(photo.getBoundsInRoot().let { it.bottom - it.top } > 80.dp)
    }

    /** A usual mask has no handle under a strip either, and the photo gives way no more than it must. */
    @Test @Config(qualifiers = "w360dp-h640dp") fun usualMasksHaveNoHandleUnderAStrip() {
        val some = kotlin.random.Random(7)
        val masks = listOf(circle(0.5f, 0.5f, 0.34f, 0.34f, 0f, 0.5f)) + List(40) {
            fun of(a: Float, b: Float) = a + some.nextFloat() * (b - a)
            circle(of(0.05f, 0.95f), of(0.05f, 0.95f), of(0.1f, 0.4f), of(0.1f, 0.4f), of(0f, 180f), 0.5f)
        }
        upright()
        show(PhotoEdit(masks = masks.take(1)))
        for ((n, m) in masks.withIndex()) {
            rule.runOnIdle { history = com.xlab.core.edit.History(PhotoEdit(masks = listOf(m))) }
            tool("Edit")
            tool("Masks")
            press("M")
            knobs().forEachIndexed { i, at -> assertSeen("$n ${m.pieces[0].v} knob $i", at) }
            if (n == 0) {
                // the circle is as wide as the photo nearly, so this is what it takes to free both of its sides
                val free = (360f - 2 * 74) / ((knobs()[0].x - knobs()[1].x) / close())
                assertEquals(free, close(), 0.01f)
                picture("mask-usual")
                val v = m.pieces[0].v
                root { go(knobs()[0], knobs()[0] - Offset(60f, 0f)) }
                assertTrue(mask.pieces[0].v[2] < v[2] - 0.03f)
            }
        }
    }

    private fun hintIsBesideTheStrips() {
        upright()
        show(PhotoEdit(masks = List(6) { circle(0.5f, 0.5f, 0.2f, 0.2f, 0f, 0.5f).copy(name = "M$it") }))
        tool("Masks")
        press("M0")
        val hint = rule.onNodeWithText("Drag its edges", substring = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val right = button("New mask").fetchSemanticsNode().boundsInRoot
        val left = button("Feather").fetchSemanticsNode().boundsInRoot
        assertTrue("$left $hint $right", hint.left >= left.right && hint.right <= right.left)
    }
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun theHintIsBesideTheStrips() = hintIsBesideTheStrips()
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theHintIsBesideTheStripsWithTheLargestLetters() = hintIsBesideTheStrips()

    /** Most masks are begun like this, and there the photo stays as large as it can be. */
    @Test @Config(qualifiers = "w360dp-h640dp") fun aNewMaskLeavesThePhotoLarge() {
        upright()
        show()
        tool("Masks")
        for (kind in listOf("Circle", "Gradient", "Brush")) {
            add(kind)
            assertEquals(kind, 1f, close(), 0f)
            undo()
        }
    }
}
