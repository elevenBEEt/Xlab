package com.xlab.camera

import com.xlab.core.edit.histograms
import com.xlab.core.edit.stepTo
import com.xlab.core.edit.Share
import com.xlab.core.look.Look
import com.xlab.camera.save.showCloseUp
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Preset
import com.xlab.camera.save.showEdited
import com.xlab.camera.ui.XlabTheme
import com.xlab.camera.ui.edit.EditActions
import com.xlab.camera.ui.edit.EditPhoto
import com.xlab.camera.ui.edit.EditUi
import com.xlab.core.edit.EditColor
import com.xlab.core.edit.Films
import com.xlab.core.edit.History
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Worked
import com.xlab.core.edit.bakeEdit
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Part
import com.xlab.core.render.colorAt
import java.io.File
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Rule

/** The editor on the screen with a drawn picture that really changes, and hands to use it. */
abstract class EditorOnScreen {
    @get:Rule val rule = createComposeRule()

    /** A house under a sky with a sun, and a dark spot on its wall. */
    var source = PackedImage(600, 450, IntArray(270_000) { i ->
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

    var history by mutableStateOf(History(PhotoEdit()))
    val edit get() = history.now
    val steps get() = generateSequence(history) { if (it.canUndo) it.undo() else null }.count() - 1
    /** The app needs a moment to find a color. Then it waits here until [answer] is called. */
    var slowly = false
    var answer: (() -> Unit)? = null
    var mine by mutableStateOf(emptyList<Preset>())
    var family by mutableIntStateOf(0)
    /** All of the photo is shown, as while it is cut. */
    var whole by mutableStateOf(false)
    /** The app needs a moment to draw all of the photo. Then it stays cut until [whole] is set. */
    var wholeLater = false
    var opened by mutableStateOf(PhotoEdit())
    var histogram by mutableStateOf(false)
    var copied by mutableStateOf<Set<Share>?>(null)
    var pasted = 0
    /** As the camera left it. */
    var taken = PhotoEdit()
    var working by mutableStateOf(false)
    var comparing by mutableStateOf(false)

    /** How often the photo was drawn. */
    var drawn = 0

    /** The part of the photo that is looked at closely, or null for all of it. */
    var part by mutableStateOf<Part?>(null)
    /** Close up only the close picture follows a finger, as in the app. */
    var closeOnly = false
    /** What the phone keeps for itself below. */
    var below by mutableStateOf(16.dp)
    /** Only in Test mode. */
    var timer: com.xlab.camera.ui.edit.EditTimer? = null
    /** Films to choose from. */
    var films = emptyList<Look>()

    fun show(start: PhotoEdit = PhotoEdit()) {
        history = History(start)
        opened = start
        val worked = Worked(source)
        // a copy of its own, as in the app, where two pictures can be drawn at once
        val small = Worked(source)
        rule.setContent {
            XlabTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.padding(top = 38.dp, bottom = below)) {
                        val edit = history.now
                        val seen = remember(edit, whole) { if (whole) edit.uncut() else edit }
                        val picture = remember(if (closeOnly) Unit else seen) { drawn++; showEdited(worked.of(seen), null, bakeEdit(seen, Films(null, null), 17), seen, 1L) }
                        val close = if (!closeOnly) null else part?.let { remember(seen, it) { showCloseUp(worked.of(seen), null, bakeEdit(seen, Films(null, null), 17), seen, 1L, 0f, it) } }
                        val bars = remember(picture, histogram) { if (histogram) histograms(IntArray(picture.width * picture.height).also { picture.getPixels(it, 0, picture.width, 0, 0, picture.width, picture.height) }) else emptyList() }
                        EditPhoto(
                            EditUi(picture, edit, films, undoes = history.previous?.stepTo(edit), redoes = history.next?.let(edit::stepTo), canRedo = history.canRedo, opened = opened, taken = taken, working = working, showsHistogram = histogram, histogram = bars.firstOrNull().orEmpty(), channels = bars.drop(1), canPaste = copied != null, mine = mine, comparing = comparing, close = close, canUndo = history.canUndo, family = family, source = small, whole = whole, timer = timer?.also { it.made(com.xlab.camera.ui.edit.Layer.PHOTO, picture, edit) }),
                            EditActions(
                                change = { e, key -> history = history.put(e, key); timer?.changed(history.now, key, history.now.masks.size) }, done = { history = history.settled() }, undo = { history = history.undo() }, redo = { history = history.redo() }, whole = { if (!wholeLater) whole = it }, closer = { part = it },
                                family = { family = it }, compare = { comparing = it }, copy = { copied = it }, histogram = { histogram = it }, paste = { pasted++ },
                                keepPreset = { n, s, g -> mine = mine + Preset("p${mine.size}", n, edit, s, g) }, changePreset = { p -> mine = mine.map { if (it.id == p.id) p else it } },
                                swapPresets = { p, q -> mine = mine.map { if (it.id == p.id) q else if (it.id == q.id) p else it } }, deletePreset = { mine = mine - it },
                                pick = { at, picked ->
                                    val tell = { EditColor(history.now, Films(null, null)).familyOf(colorAt(source, history.now.cut, at.x, at.y)).let { if (it != null) family = it; picked(it) } }
                                    if (slowly) answer = tell else tell()
                                },
                            ),
                            38.dp,
                        )
                    }
                }
            }
        }
        rule.waitForIdle()
    }

    fun picture(name: String) {
        // what lies over the photo is made beside the screen
        repeat(3) { Thread.sleep(60); rule.waitForIdle() }
        File("build/screens/tool-$name.png").apply { parentFile!!.mkdirs() }.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun tool(name: String) = rule.openTool(name)
    /** A button or choice in the panel, never one of the tools with the same name. */
    fun tap(name: String) {
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab).not()
        fun there(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().isNotEmpty()
        // some are behind the three dots, or behind the white balance
        for (behind in listOf(null, if (name in listOf("As shot", "Auto color", "Pick grey")) "White balance" else "More")) {
            if (behind != null) {
                if (!there(hasContentDescription(behind))) continue
                rule.onNodeWithContentDescription(behind).performClick()
                rule.waitForIdle()
            }
            for (what in listOf(hasText(name), hasContentDescription(name))) if (there(what and button)) {
                reach(rule.onNode(what and button)).performClick()
                return
            }
        }
        error("$name is nowhere")
    }

    /** Scrolls a row to it and the panel around that row, as a hand would. */
    fun reach(node: SemanticsNodeInteraction): SemanticsNodeInteraction {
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

    fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
    val photo get() = rule.onNodeWithContentDescription("The photo as it will be saved")
    fun on(does: TouchInjectionScope.() -> Unit) { photo.performTouchInput(does); rule.waitForIdle() }
    fun TouchInjectionScope.p(x: Float, y: Float) = Offset(width * x, height * y)
    fun drag(vararg at: Pair<Float, Float>) = on { down(p(at[0].first, at[0].second)); for ((x, y) in at.drop(1)) moveTo(p(x, y)); up() }

    /** Where a place of the photo lies on the screen, however small or close it is. */
    fun seen(x: Float, y: Float) = photo.fetchSemanticsNode().let { it.layoutInfo.coordinates.localToRoot(Offset(it.size.width * x, it.size.height * y)) }
    /** How large the photo is, compared to how it fits. */
    fun close() = photo.fetchSemanticsNode().let { (seen(1f, 0f) - seen(0f, 0f)).getDistance() / it.size.width }
    fun root(does: TouchInjectionScope.() -> Unit) { rule.onRoot().performTouchInput(does); rule.waitForIdle() }
    fun pinch(by: Float) {
        val c = seen(0.5f, 0.5f)
        root { down(0, c - Offset(100f, 0f)); down(1, c + Offset(100f, 0f)); for (k in 1..20) { val r = 100f + (100f * by - 100f) * k / 20; moveTo(0, c - Offset(r, 0f)); moveTo(1, c + Offset(r, 0f)) }; up(0); up(1) }
    }
    fun twice(at: Offset) { root { down(at); advanceEventTime(30); up(); advanceEventTime(80); down(at); advanceEventTime(30); up() } }
}
