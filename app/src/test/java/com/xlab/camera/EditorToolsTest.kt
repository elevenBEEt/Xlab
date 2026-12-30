package com.xlab.camera

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.Preset
import com.xlab.camera.save.showEdited
import com.xlab.camera.ui.EditActions
import com.xlab.camera.ui.EditPhoto
import com.xlab.camera.ui.EditUi
import com.xlab.camera.ui.LocalTables
import com.xlab.camera.ui.XlabTheme
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Bokeh
import com.xlab.core.edit.Films
import com.xlab.core.edit.History
import com.xlab.core.edit.Join
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PatchKind
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.edit.Regions
import com.xlab.core.edit.Share
import com.xlab.core.edit.Spot
import com.xlab.core.edit.Worked
import com.xlab.core.edit.bakeEdit
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Placing
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every tool of the editor by its touches, on a drawn picture that really changes. */
@RunWith(RobolectricTestRunner::class)
class EditorToolsTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    /** A house under a sky with a sun, and a dark spot on its wall. */
    private val source = PackedImage(600, 450, IntArray(270_000) { i ->
        val x = i % 600
        val y = i / 600
        when {
            hypot(x - 480f, y - 70f) < 16f -> PackedImage.pack(1f, 1f, 0.9f)
            hypot(x - 300f, y - 300f) < 8f -> PackedImage.pack(0.1f, 0.05f, 0.05f)
            x in 180..420 && y in 180..400 -> (0.6f + 0.03f * sin(y * 0.8f)).let { PackedImage.pack(it, it * 0.85f, it * 0.6f) }
            y < 260 -> PackedImage.pack(0.35f + y / 1500f, 0.55f + y / 1500f, 0.85f)
            else -> (0.3f + 0.05f * sin(x * 0.7f) * sin(y * 0.6f)).let { PackedImage.pack(it, it * 1.3f, it * 0.5f) }
        }
    })

    private val looks by lazy { app.looks.looks.value }

    private inner class Editor(start: PhotoEdit = PhotoEdit()) {
        var history by mutableStateOf(History(start))
        val edit get() = history.now
        val opened = start
        private val worked = Worked(source)
        var comparing by mutableStateOf(false)
        var picked by mutableStateOf<Offset?>(null)
        var family by mutableStateOf(0)
        var mine by mutableStateOf(emptyList<Preset>())
        var copied: Set<Share>? = null
        var histogram by mutableStateOf(false)
        var moved = 0f
        var part: com.xlab.core.render.Part? = null
        val steps get() = generateSequence(history) { if (it.canUndo) it.undo() else null }.count() - 1

        @Composable
        fun Show() {
            val picture = androidx.compose.runtime.remember(edit) { showEdited(worked.of(edit), null, bakeEdit(edit, Films(null, null), 17), edit, 1L) }
            EditPhoto(
                EditUi(
                    picture, edit, looks, mine = mine, canUndo = history.canUndo, canRedo = history.canRedo, histogram = List(64) { it / 64f }, family = family, comparing = comparing, source = source,
                    taken = opened, opened = opened, undoes = history.undoes, redoes = history.redoes, showsHistogram = histogram, channels = List(3) { k -> List(64) { i -> ((i + 20 * k) % 64) / 64f } }, canPaste = copied != null,
                ),
                EditActions(
                    change = { e, key -> history = history.put(e, key) }, done = { history = history.settled() }, undo = { history = history.undo() }, redo = { history = history.redo() }, compare = { comparing = it },
                    family = { family = it }, pick = { picked = it; family = 5 }, move = { dx, _, _ -> moved += dx }, closer = { part = it }, keepPreset = { n, s, g -> mine = mine + Preset("p${mine.size}", n, edit, s, g) },
                    changePreset = { p -> mine = mine.map { if (it.id == p.id) p else it } }, copy = { copied = it }, histogram = { histogram = it },
                ),
            )
        }
    }

    private fun show(e: Editor) {
        rule.setContent { XlabTheme { CompositionLocalProvider(LocalTables provides app.looks::table) { Surface(Modifier.fillMaxSize()) { Box(Modifier.padding(top = 38.dp, bottom = 16.dp)) { e.Show() } } } } }
        rule.waitForIdle()
    }

    private fun picture(name: String) {
        // what lies over the photo is made beside the screen
        repeat(3) { Thread.sleep(60); rule.waitForIdle() }
        File("build/screens/tool-$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun tool(name: String) = rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performScrollTo().performClick()
    /** A button or choice in the panel, never one of the tools with the same name. */
    private fun tap(name: String) = reach(rule.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab).not())).performClick()

    /** Scrolls a row to it and the panel around that row, as a hand would. */
    private fun reach(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
        fun scrolls(axis: androidx.compose.ui.semantics.SemanticsPropertyKey<androidx.compose.ui.semantics.ScrollAxisRange>) =
            generateSequence(node.fetchSemanticsNode().parent) { it.parent }.firstOrNull { axis in it.config }
        for (axis in listOf(SemanticsProperties.HorizontalScrollAxisRange, SemanticsProperties.VerticalScrollAxisRange)) {
            val box = scrolls(axis) ?: continue
            val a = node.fetchSemanticsNode().positionInRoot
            val size = node.fetchSemanticsNode().size
            val by = Offset(a.x + size.width / 2f, a.y + size.height / 2f) - Offset(box.positionInRoot.x + box.size.width / 2f, box.positionInRoot.y + box.size.height / 2f)
            rule.runOnUiThread { box.config[SemanticsActions.ScrollBy].action!!(if (axis == SemanticsProperties.HorizontalScrollAxisRange) by.x else 0f, if (axis == SemanticsProperties.VerticalScrollAxisRange) by.y else 0f) }
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
        }
        return node
    }
    private fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
    private val photo get() = rule.onNodeWithContentDescription("The photo as it will be saved")
    private fun on(does: TouchInjectionScope.() -> Unit) { photo.performTouchInput(does); rule.waitForIdle() }
    private fun TouchInjectionScope.p(x: Float, y: Float) = Offset(width * x, height * y)
    private fun drag(vararg at: Pair<Float, Float>) = on { down(p(at[0].first, at[0].second)); for ((x, y) in at.drop(1)) moveTo(p(x, y)); up() }

    @Test fun finerSlidersComeWithTheirMainOneAndLeaveWithIt() {
        val e = Editor()
        show(e)
        tool("Detail")
        for ((main, finer) in listOf("Sharpening" to listOf("Radius", "Masking"), "Noise" to listOf("Contrast"), "Color noise" to listOf("Smoothness"))) {
            for (f in finer) rule.onNodeWithContentDescription(f).assertDoesNotExist()
            slide(main, 0.5f)
            for (f in finer) rule.onNodeWithContentDescription(f).performScrollTo().assertIsDisplayed()
        }
        slide("Radius", 2f)
        picture("detail")
        slide("Sharpening", 0f)
        rule.onNodeWithContentDescription("Radius").assertDoesNotExist()
        // it is remembered for the next time
        assertEquals(2f, e.edit.adjust.sharpRadius, 0.01f)
        tool("Effects")
        rule.onNodeWithContentDescription("Midpoint").assertDoesNotExist()
        slide("Vignette", -0.6f)
        slide("Grain", 0.4f)
        rule.onNodeWithContentDescription("Roughness").performScrollTo()
        slide("Dehaze", 0.3f)
        assertEquals(listOf(-0.6f, 0.4f, 0.3f), e.edit.adjust.let { listOf(it.vignette, it.grain, it.haze) })
        picture("effects")
    }

    @Test fun aTapOnTheNumberTypesOne() {
        val e = Editor()
        show(e)
        tool("Light")
        fun type(slider: String, text: String) {
            rule.onNodeWithContentDescription(slider).performScrollTo().performTouchInput { click(centerRight.copy(x = width - 60f)) }
            rule.waitForIdle()
            rule.onNode(hasSetTextAction()).performTextReplacement(text)
            rule.onNodeWithText("Set").performClick()
            rule.waitForIdle()
        }
        type("Contrast", "37")
        assertEquals(0.37f, e.edit.adjust.contrast, 1e-4f)
        type("Exposure", "-1,25")
        assertEquals(-1.25f, e.edit.adjust.exposure, 1e-4f)
        type("Contrast", "900")
        assertEquals(1f, e.edit.adjust.contrast, 0f)
        type("Contrast", "warm")
        assertEquals(1f, e.edit.adjust.contrast, 0f)
        assertEquals(3, e.steps)
    }

    @Test fun autoIsOneStepAndSaysWhatWasUndone() {
        val e = Editor()
        show(e)
        tool("Light")
        tap("Auto")
        assertTrue("${e.edit.adjust}", e.edit.adjust != Adjust() && e.steps == 1)
        tool("Color")
        tap("Auto")
        assertTrue(e.edit.adjust.temperature != 0f)
        rule.onNodeWithContentDescription("Undo").performClick()
        rule.onNodeWithText("White balance undone").assertIsDisplayed()
        assertEquals(0f, e.edit.adjust.temperature, 0f)
        // the wall is yellow: touched as grey it asks for a cooler light
        tap("Pick grey")
        on { click(p(0.4f, 0.55f)) }
        assertTrue("${e.edit.adjust}", e.edit.adjust.temperature < -0.2f)
        picture("color")
        // the next touch is an ordinary one again
        val now = e.edit
        on { click(p(0.1f, 0.9f)) }
        assertEquals(now, e.edit)
        tap("As shot")
        assertEquals(0f, e.edit.adjust.temperature, 0f)
    }

    @Test fun aSwipeOverThePhotoMovesTheChosenSlider() {
        val e = Editor()
        show(e)
        tool("Light")
        slide("Shadows", 0.1f)
        on { down(center); repeat(10) { moveBy(Offset(width * 0.03f, 0f)) } }
        rule.onNodeWithText("Shadows  +", substring = true).assertIsDisplayed()
        on { up() }
        assertTrue("${e.edit.adjust.shadows}", e.edit.adjust.shadows in 0.2f..0.8f)
        assertEquals(2, e.steps)
        // down goes to the one below
        on { down(center); repeat(8) { moveBy(Offset(0f, 8.dp.toPx())) }; repeat(6) { moveBy(Offset(-width * 0.05f, 0f)) }; up() }
        assertTrue("${e.edit.adjust}", minOf(e.edit.adjust.whites, e.edit.adjust.blacks) < -0.05f)
        // a second finger looks closer, and the slider stays where it was
        val before = e.edit
        on {
            down(0, p(0.4f, 0.5f)); repeat(6) { updatePointerBy(0, Offset(-width * 0.03f, 0f)); move() }
        }
        val moved = e.edit
        assertTrue(moved != before)
        on { down(1, p(0.6f, 0.5f)); repeat(4) { updatePointerBy(0, Offset(-width * 0.03f, 0f)); updatePointerBy(1, Offset(width * 0.03f, 0f)); move() }; up(1); up(0) }
        assertEquals(moved, e.edit)
        assertNotNull(e.part)
        rule.onNodeWithContentDescription("Undo").performClick()
        // in a tool without sliders of its own nothing happens
        tool("Extras")
        val now = e.edit
        on { down(center); repeat(10) { moveBy(Offset(width * 0.03f, 0f)) }; up() }
        assertEquals(now, e.edit)
    }

    @Test fun wheelsGiveColorToDarkAndBright() {
        val e = Editor()
        show(e)
        tool("Grading")
        val wheel = rule.onNodeWithContentDescription("Shadows color wheel")
        wheel.performTouchInput { down(center); moveBy(Offset(width * 0.1f, 0f)); moveBy(Offset(width * 0.1f, 0f)); up() }
        val s = e.edit.adjust.grading.shadows
        assertTrue("$s", s.hue < 2f || s.hue > 358f)
        assertTrue("$s", s.saturation in 0.3f..0.6f)
        tap("Highlights")
        rule.onNodeWithContentDescription("Highlights color wheel").performTouchInput { down(center); moveBy(Offset(0f, height * 0.15f)); moveBy(Offset(0f, height * 0.15f)); up() }
        assertEquals(270f, e.edit.adjust.grading.highlights.hue, 2f)
        slide("Luminance", 0.4f)
        assertEquals(0.4f, e.edit.adjust.grading.highlights.light, 0.01f)
        assertEquals(s, e.edit.adjust.grading.shadows)
        picture("grading")
        rule.onNodeWithContentDescription("Shadows is changed").assertExists()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithContentDescription("Highlights color wheel").performTouchInput { doubleClick() }
        assertEquals(0f, e.edit.adjust.grading.highlights.saturation, 0f)
        slide("Balance", 0.5f)
        assertEquals(0.5f, e.edit.adjust.grading.balance, 0f)
    }

    @Test fun regionsBendTheCurveAndTheirBordersCanBeMoved() {
        val e = Editor()
        show(e)
        tool("Curve")
        tap("Regions")
        slide("Darks", -0.6f)
        assertEquals(-0.6f, e.edit.adjust.regions.darks, 0.01f)
        val field = rule.onNodeWithContentDescription("Curve by its regions")
        val inset = with(rule.density) { 14.dp.toPx() }
        field.performTouchInput {
            fun x(v: Float) = Offset(inset + v * (width - 2 * inset), height * 0.5f)
            down(x(0.25f))
            moveTo(x(0.3f))
            moveTo(x(0.35f))
            up()
        }
        assertEquals(0.35f, e.edit.adjust.regions.low, 0.02f)
        picture("regions")
        tap("Reset")
        assertEquals(Regions(), e.edit.adjust.regions)
    }

    @Test fun theMixerIsMovedOnThePhotoAndMakesBlackAndWhite() {
        val e = Editor()
        show(e)
        tool("Mixer")
        tap("Drag on photo")
        on { down(p(0.2f, 0.4f)) }
        on { moveBy(Offset(0f, -height * 0.05f)); moveBy(Offset(0f, -height * 0.05f)); moveBy(Offset(0f, -height * 0.05f)); up() }
        assertTrue("${e.edit.adjust.mixer[5]}", e.edit.adjust.mixer[5].saturation in 0.1f..0.6f)
        assertEquals(1, e.steps)
        tap("Black & white")
        rule.onNodeWithContentDescription("Blue").performScrollTo()
        slide("Blue", -0.7f)
        assertTrue(e.edit.adjust.grey && e.edit.adjust.greys[5] == -0.7f)
        picture("grey")
    }

    @Test fun cropHasItsShapesALineAndThePerspective() {
        val e = Editor()
        show(e)
        tool("Crop")
        tap("Original")
        assertEquals("full", e.edit.cut.shape)
        tap("5:4")
        tap("Draw a line")
        // it runs down to the right by 5 degrees
        val s = photo.fetchSemanticsNode().size
        val down = 0.5f * s.width / s.height * kotlin.math.tan(Math.toRadians(5.0)).toFloat()
        on { down(p(0.2f, 0.4f)); moveTo(p(0.4f, 0.45f)); moveTo(p(0.7f, 0.4f + down)) }
        picture("crop-line")
        on { up() }
        assertEquals(-5f, e.edit.cut.angle, 0.3f)
        // asked for and not wanted after all
        tap("Draw a line")
        tap("Draw a line")
        // a drag frames the photo again
        on { down(center); moveBy(Offset(width * 0.1f, 0f)); moveBy(Offset(width * 0.1f, 0f)); up() }
        assertTrue(e.moved > 0.1f)
        tap("Reset")
        rule.onNodeWithContentDescription("Vertical").performScrollTo()
        slide("Vertical", 0.4f)
        slide("Scale", 1.2f)
        assertEquals(0.4f to 1.2f, e.edit.cut.vertical to e.edit.cut.scale)
        tap("Cut empty corners")
        assertTrue(!e.edit.cut.fill)
        picture("crop")
        tap("Reset")
        // two walls that lean towards each other
        tap("Guided")
        drag(0.2f to 0.9f, 0.22f to 0.5f, 0.25f to 0.1f)
        assertEquals("one line says nothing yet", 0f, e.edit.cut.vertical, 0f)
        drag(0.8f to 0.9f, 0.78f to 0.5f, 0.75f to 0.1f)
        assertTrue("${e.edit.cut}", abs(e.edit.cut.vertical) > 0.1f)
        picture("crop-guided")
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(Edit(shape = "5:4"), e.edit.cut)
    }

    @Test fun theHouseStandsUprightByItself() {
        val e = Editor(PhotoEdit(cut = Edit(shape = "full")))
        show(e)
        tool("Crop")
        tap("Full")
        repeat(20) { Thread.sleep(50); rule.waitForIdle() }
        rule.onNodeWithText("no straight line", substring = true).assertDoesNotExist()
        // it already does
        assertEquals(0f, e.edit.cut.angle, 0.6f)
        assertEquals(0f, e.edit.cut.vertical, 0.08f)
    }

    @Test fun aBrushMarksAPlaceAndItsSlidersChangeOnlyThat() {
        val e = Editor()
        show(e)
        tool("Masks")
        tap("+ Brush")
        drag(0.3f to 0.5f, 0.4f to 0.5f, 0.5f to 0.5f)
        val stroke = e.edit.masks.single().pieces.single().strokes.single()
        assertEquals(0.3f, stroke.points.first().x, 0.01f)
        assertEquals(0.5f, stroke.points.last().x, 0.01f)
        assertEquals(0.06f, stroke.size, 0.001f)
        picture("mask-brush")
        tap("Erase")
        drag(0.5f to 0.5f, 0.52f to 0.5f)
        assertTrue(e.edit.masks[0].pieces[0].strokes[1].erase)
        tap("Light")
        slide("Exposure", 1.5f)
        assertEquals(1.5f, e.edit.masks[0].adjust.exposure, 0.01f)
        assertEquals(Adjust(), e.edit.adjust)
        picture("mask-light")
        // the photo is not painted on while its sliders are open
        drag(0.1f to 0.1f, 0.2f to 0.1f)
        assertEquals(2, e.edit.masks[0].pieces[0].strokes.size)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(0f, e.edit.masks[0].adjust.exposure, 0f)
        tap("Color")
        slide("Hue", 0.2f)
        slide("Tone amount", 0.5f)
        tap("Effects")
        slide("Clarity", 0.5f)
        assertEquals(listOf(0.2f, 0.5f, 0.5f), e.edit.masks[0].adjust.let { listOf(it.hue, it.grading.all.saturation, it.clarity) })
    }

    /** Two fingers look closer, and the brush keeps its size on the screen: it gets finer in the photo. */
    @Test fun twoFingersLookCloserWhilePaintingAndLeaveNoStroke() {
        val e = Editor()
        show(e)
        tool("Masks")
        tap("+ Brush")
        on {
            down(0, p(0.4f, 0.5f)); moveTo(0, p(0.39f, 0.5f))
            down(1, p(0.6f, 0.5f))
            repeat(5) { moveBy(0, Offset(-width * 0.04f, 0f)); moveBy(1, Offset(width * 0.04f, 0f)) }
            up(1); up(0)
        }
        assertEquals(0, e.edit.masks[0].pieces[0].strokes.size)
        assertNotNull(e.part)
        rule.onRoot().performTouchInput { down(center.copy(y = height * 0.35f)); moveBy(Offset(60f, 0f)); moveBy(Offset(60f, 0f)); up() }
        rule.waitForIdle()
        assertTrue("${e.edit.masks[0].pieces[0].strokes.single().size}", e.edit.masks[0].pieces[0].strokes.single().size < 0.045f)
    }

    @Test fun gradientsAreDraggedAlsoOnATurnedPhoto() {
        val e = Editor(PhotoEdit(cut = Edit(quarter = 1, shape = "full", angle = 4f)))
        show(e)
        tool("Masks")
        tap("+ Radial")
        val before = e.edit.masks[0].pieces[0].v
        fun seen(x: Float, y: Float) = Placing(e.edit.cut, 600, 450).fromOriginal(Spot(x, y)).let { it.x to it.y }
        // its middle goes where the finger goes
        val middle = seen(before[0], before[1])
        val to = middle.first + 0.1f to middle.second - 0.2f
        drag(middle, middle.first + 0.05f to middle.second - 0.1f, to)
        val v = e.edit.masks[0].pieces[0].v
        assertEquals(to.first, seen(v[0], v[1]).first, 0.02f)
        assertEquals(to.second, seen(v[0], v[1]).second, 0.02f)
        // and its edge makes it larger
        val edge = seen(v[0] + v[2], v[1])
        val further = seen(v[0] + v[2] * 1.6f, v[1])
        drag(edge, further.first to further.second, further)
        assertEquals(v[2] * 1.6f, e.edit.masks[0].pieces[0].v[2], 0.02f)
        picture("mask-radial")
        assertEquals(3, e.steps)
    }

    @Test fun masksAreMadeOfPartsAndKeptInAList() {
        val e = Editor()
        show(e)
        tool("Masks")
        tap("+ Brightness")
        on { click(p(0.8f, 0.155f)) }
        assertTrue("${e.edit.masks[0].pieces[0].v}", e.edit.masks[0].pieces[0].v[1] > 0.85f)
        tap("Subtract")
        rule.onNodeWithText("Linear").performClick()
        assertEquals(Join.SUBTRACT to PieceKind.LINEAR, e.edit.masks[0].pieces[1].let { it.join to it.kind })
        tap("Intersect")
        rule.onAllNodesWithText("Color").let { all -> all[all.fetchSemanticsNodes().size - 1].performClick() }
        on { click(p(0.1f, 0.2f)); }
        on { click(p(0.1f, 0.9f)) }
        assertEquals("two colors", 7, e.edit.masks[0].pieces[2].v.size)
        reach(rule.onNodeWithContentDescription("Take color 1 away")).performClick()
        assertEquals(4, e.edit.masks[0].pieces[2].v.size)
        tap("Invert")
        assertTrue(e.edit.masks[0].pieces[2].inverted)
        tap("Delete part")
        assertEquals(2, e.edit.masks[0].pieces.size)
        rule.onNodeWithContentDescription("All masks").performScrollTo().performClick()

        fun more(name: String, what: String) { rule.onNodeWithContentDescription("More about $name").performScrollTo().performClick(); rule.onNodeWithText(what).performClick(); rule.waitForIdle() }
        more("Mask 1", "Rename")
        rule.onNode(hasSetTextAction()).performTextReplacement("Sun")
        rule.onNodeWithText("Save").performClick()
        more("Sun", "Duplicate")
        assertEquals(listOf("Sun", "Sun copy"), e.edit.masks.map { it.name })
        more("Sun copy", "Move up")
        more("Sun", "Invert")
        assertEquals(listOf("Sun copy" to false, "Sun" to true), e.edit.masks.map { it.name to it.inverted })
        rule.onNodeWithContentDescription("Hide Sun").performClick()
        assertEquals(listOf(true, false), e.edit.masks.map { it.shown })
        picture("mask-list")
        more("Sun copy", "Delete")
        assertEquals(listOf("Sun"), e.edit.masks.map { it.name })
    }

    @Test fun aSpotIsHealedAndItsSourceCanBeMoved() {
        val e = Editor()
        show(e)
        tool("Retouch")
        // the drawn spot on the wall
        on { click(p(0.5f, 0.667f)) }
        val p = e.edit.patches.single()
        assertEquals(PatchKind.HEAL, p.kind)
        assertTrue("$p", p.dx != 0f || p.dy != 0f)
        val fixed = Worked(source).of(e.edit)
        assertTrue("the spot is gone", (fixed[300 * 600 + 300] ushr 20) > 450)
        picture("retouch")
        val x = 0.5f + p.dx
        val y = 0.667f + p.dy
        drag(x to y, x + 0.03f to y + 0.02f, x + 0.06f to y + 0.04f)
        assertEquals(1, e.edit.patches.size)
        assertEquals(p.dx + 0.06f, e.edit.patches[0].dx, 0.01f)
        slide("Opacity", 0.5f)
        assertEquals(0.5f, e.edit.patches[0].opacity, 0f)
        tap("Remove")
        drag(0.8f to 0.155f, 0.81f to 0.155f)
        assertEquals(PatchKind.REMOVE, e.edit.patches[1].kind)
        tap("Delete")
        assertEquals(1, e.edit.patches.size)
        // a touch on its middle chooses it again
        on { click(p(0.5f, 0.667f)) }
        assertEquals(1, e.edit.patches.size)
        tap("Find another source")
        tap("Delete all")
        assertEquals(0, e.edit.patches.size)
    }

    @Test fun theBackgroundIsBlurredAroundWhatWasMarked() {
        val e = Editor()
        show(e)
        tool("Blur")
        rule.onNodeWithText("Bubble").assertDoesNotExist()
        slide("Blur", 0.8f)
        drag(0.5f to 0.5f, 0.5f to 0.55f, 0.5f to 0.6f)
        assertEquals(0.6f, e.edit.blur.v[1], 0.01f)
        tap("Keep sharp")
        drag(0.8f to 0.2f, 0.85f to 0.2f)
        tap("Blur more")
        drag(0.2f to 0.2f, 0.25f to 0.2f)
        assertEquals(1 to 1, e.edit.blur.sharp.size to e.edit.blur.more.size)
        tap("Show focus")
        picture("blur")
        tap("5 blades")
        assertEquals(Bokeh.BLADES, e.edit.blur.bokeh)
        tap("Near to far")
        slide("Sharp to", 0.1f)
        // one end pushes the others along instead of passing them
        assertEquals(listOf(0f, 0.1f, 0.1f, 0.9f), e.edit.blur.ramp)
        picture("blur-plane")
    }

    @Test fun theMenuCopiesResetsAndShowsTheHistogram() {
        val e = Editor()
        show(e)
        fun menu(what: String) { rule.onNodeWithContentDescription("More").performClick(); rule.onNodeWithText(what).performClick(); rule.waitForIdle() }
        menu("Show histogram")
        rule.onNodeWithContentDescription("Histogram").assertIsDisplayed()
        tool("Light")
        slide("Contrast", 0.5f)
        tool("Crop")
        slide("Straighten", 3f)
        menu("Copy settings")
        rule.onNodeWithText("Copy").performClick()
        // the crop is offered, but only taken when someone says so
        assertEquals(setOf(Share.LIGHT), e.copied)
        menu("Reset light and color")
        assertEquals(PhotoEdit(cut = Edit(angle = 3f)), e.edit)
        menu("Back to how it opened")
        assertEquals(PhotoEdit(), e.edit)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(3f, e.edit.cut.angle, 0f)
    }

    @Test fun aPresetHoldsWhatWasChosenAndHasAnAmount() {
        val e = Editor()
        show(e)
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
        assertEquals(setOf(Share.COLOR), e.mine.single().shares)
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Back to how it opened").performClick()
        tool("Light")
        slide("Blacks", 0.2f)
        tool("Presets")
        tap("Mine")
        reach(rule.onNodeWithText("Evening")).performClick()
        assertEquals(Adjust(blacks = 0.2f, temperature = 0.4f), e.edit.adjust)
        slide("Amount", 2f)
        assertEquals(0.8f, e.edit.adjust.temperature, 1e-4f)
        slide("Amount", 0.5f)
        assertEquals(Adjust(blacks = 0.2f, temperature = 0.2f), e.edit.adjust)
        picture("preset-amount")
        reach(rule.onNodeWithContentDescription("More about Evening")).performClick()
        rule.onNodeWithText("Add to favorites").performClick()
        assertTrue(e.mine.single().favourite)
        tap("Favorites")
        rule.onNodeWithText("Evening").assertIsSelected()
    }

    @Test fun holdingASliderShowsLostLightAndEdges() {
        val e = Editor()
        show(e)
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
        assertEquals(0f, e.edit.adjust.whites, 0f)
    }

    @Test fun aDotTellsWhichToolsAreInUse() {
        val e = Editor(PhotoEdit(masks = listOf(Mask("m", listOf(Piece(PieceKind.BRUSH))))))
        show(e)
        assertNull(e.part)
        tool("Masks")
        rule.onNodeWithText("m").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithContentDescription("Compare").fetchSemanticsNodes().size)
    }

    private fun everythingCanBeReached(save: String) {
        val e = Editor()
        show(e)
        rule.onNodeWithText(save).assertIsDisplayed()
        rule.onNodeWithContentDescription("More").assertIsDisplayed()
        tool("Masks")
        tap("+ Radial")
        for (page in listOf("Light", "Color", "Effects", "Shape")) tap(page)
        rule.onNodeWithContentDescription("Feather").performScrollTo().assertIsDisplayed()
        photo.assertIsDisplayed()
        tool("Grading")
        rule.onNodeWithContentDescription("Shadows color wheel").performScrollTo().assertIsDisplayed()
        for (s in listOf("Luminance", "Hue", "Saturation")) rule.onNodeWithContentDescription(s).performScrollTo().assertIsDisplayed()
        picture("small-grading-$save")
        tool("Retouch")
        rule.onNodeWithContentDescription("Size").performScrollTo().assertIsDisplayed()
        tool("Curve")
        tap("Regions")
        rule.onNodeWithContentDescription("Shadows").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Curve by its regions").assertIsDisplayed()
        picture("small-regions-$save")
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun aSmallScreenIsEnough() = everythingCanBeReached("Save copy")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theLargestTextIsNoProblem() = everythingCanBeReached("Save")
}
