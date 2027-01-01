package com.xlab.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import com.xlab.camera.ui.edit.EditTimer
import com.xlab.camera.ui.edit.Layer
import com.xlab.camera.ui.edit.editTimerFor
import com.xlab.camera.ui.edit.part
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The numbers of Test mode about how far the editor is behind a finger. */
@RunWith(RobolectricTestRunner::class)
class EditTimerTest : EditorOnScreen() {
    private val told = ArrayList<String>()
    private fun line(said: String, name: String) = said.lines().first { it.trim().startsWith(name) }
    /** Median, 95 of 100 and worst after these words. */
    private fun numbers(said: String, name: String, after: String) = line(said, name).substringAfter("$after ").substringBefore(",").split(" / ").map { it.trim().toFloat() }

    /**
     * A finger that moves for two seconds, with a touch 4 ms before each frame. Making a picture takes [photo] or [red] ms, and only
     * the newest change is made into one, as in the editor.
     */
    private fun drag(photo: Int, red: Int): String {
        var ms = 0L
        val timer = EditTimer({ ms * 1_000_000 }, { "drawn" }, told::add)
        class Maker(val layer: Layer, val takes: Int) {
            var from: Any? = null
            var until = 0L
            var asked: Any? = null
            var shown: Any? = null
            fun at(ms: Long) {
                if (from != null && ms >= until) { shown = Any().also { timer.made(layer, it, from!!) }; from = null }
                if (from == null && asked != null) { from = asked; asked = null; until = ms + takes }
            }
        }
        val makers = listOf(Maker(Layer.PHOTO, photo), Maker(Layer.RED, red))
        var edit = Any()
        timer.touched(0, true)
        for (k in 0..180) {
            ms = k * 16L + 12
            if (k < 125) {
                timer.touched(ms * 1_000_000, true)
                edit = Any()
                timer.changed(edit, "piece", 1)
                val asked = Any()
                timer.wanted(Layer.RED, asked, edit)
                makers[0].asked = edit
                makers[1].asked = asked
            }
            if (k == 125) timer.touched(ms * 1_000_000, false)
            while (ms < (k + 1) * 16L) { makers.forEach { it.at(ms) }; ms++ }
            timer.frame(ms * 1_000_000)
            if (k == 150) timer.cleared(edit)
            timer.drew(Layer.HANDLES, edit)
            makers.forEach { m -> m.shown?.let { timer.drew(m.layer, it) } }
        }
        timer.finish()
        return told.last()
    }

    @Test fun aSlowPictureIsSeenInItsOwnNumberOnly() {
        val fast = drag(10, 10)
        val slowPhoto = drag(110, 10)
        val slowRed = drag(10, 110)
        assertEquals(3, told.size)
        fun photo(s: String) = numbers(s, "photo behind", "the finger")
        fun red(s: String) = numbers(s, "red behind", "the finger")
        fun handles(s: String) = numbers(s, "handles behind", "the finger")
        // drawn with the frame after the touch, and seen with the next
        assertEquals(20f, handles(fast)[0], 0.1f)
        assertTrue("$fast", photo(fast)[1] < 60f)
        // one that takes 100 ms more is that much older when it comes, and grows older still until the next one is there
        for ((slow, other) in listOf(photo(slowPhoto) to photo(fast), red(slowRed) to red(fast))) {
            assertTrue("$slow $other", slow[0] - other[0] in 100f..200f)
            assertTrue("$slow $other", slow[2] - other[2] in 180f..260f)
        }
        assertEquals(red(fast), red(slowPhoto))
        assertEquals(photo(fast), photo(slowRed))
        assertEquals(handles(fast), handles(slowPhoto))
        // what the eye sees between the two
        val gap = numbers(slowRed, "red behind", "the handles")
        assertEquals(red(slowRed)[0] - 20f, gap[0], 17f)
        assertTrue(fast, "125 changes in 1984 ms" in fast && "piece, 1 mask, drawn" in fast)
        assertTrue(fast, "clear 420 ms after the last change" in fast)
    }

    @Test fun medianAndTheSlowest() {
        assertEquals("50.0 / 95.0 / 100.0", EditTimer.told((1..100L).map { it * 1_000_000 }.shuffled()))
        assertEquals("7.0 / 7.0 / 7.0", EditTimer.told(listOf(7_000_000)))
        assertEquals("-", EditTimer.told(emptyList()))
    }

    @Test fun framesAreCountedWhileTheFingerIsDown() {
        val timer = EditTimer({ 0 }, { "" }, told::add)
        timer.drawnIn(mapOf(EditTimer.WHOLE to 90_000_000))
        timer.touched(0, true)
        timer.changed(Any(), "exposure")
        repeat(9) { timer.drawnIn(mapOf(EditTimer.WHOLE to 10_000_000)) }
        timer.drawnIn(mapOf(EditTimer.WHOLE to 30_000_000))
        timer.touched(0, false)
        timer.drawnIn(mapOf(EditTimer.WHOLE to 90_000_000))
        // the clear picture never comes
        assertEquals(5_000L, timer.ends)
        timer.finish()
        assertEquals(1, told.size)
        assertTrue(told[0], "a frame 10.0 / 30.0 / 30.0, over 16.7: 10 % of 10" in told[0] && "did not come" in told[0])
    }

    /** While a finger moves only numbers are put aside. The one note comes after it, and never from where the screen is drawn. */
    @Test fun nothingIsWrittenWhileAFingerMoves() {
        var asked = 0
        val timer = EditTimer({ 0 }, { asked++; "" }, told::add)
        timer.touched(0, true)
        for (k in 1..500) {
            val edit = Any()
            timer.touched(k * 8_000_000L, true)
            timer.changed(edit, "exposure")
            timer.made(Layer.PHOTO, edit, edit)
            timer.drew(Layer.PHOTO, edit)
            timer.drew(Layer.HANDLES, edit)
            timer.frame(k * 8_000_000L + 9_000_000)
            timer.cleared(edit)
        }
        assertEquals(0 to 0, asked to told.size)
        timer.touched(4_000_000_000, false)
        timer.rested()
        assertEquals(1 to 1, asked to told.size)
        // the real one leaves the file to another thread
        val was = Diagnostics.readSpeeds().size
        val real = editTimerFor(Settings().with(Keys.TEST_MODE, "true")) { "" }!!
        synchronized(Diagnostics) {
            // while the log is held here, another thread has to wait for it
            real.touched(0, true)
            real.changed(Any(), "exposure")
            real.finish()
            assertTrue(Thread.getAllStackTraces().keys.any { it.name == "editor speed" })
        }
        Thread.getAllStackTraces().keys.filter { it.name == "editor speed" }.forEach { it.join() }
        assertEquals(was + 1, Diagnostics.readSpeeds().size)
    }

    /** They have a place of their own, so that they never push out what went wrong. */
    @Test fun onlyTheLastDragsAreKeptAndNothingElseIsLost() {
        Diagnostics.log("a photo was lost")
        for (k in 1..90) Diagnostics.speed("Editor speed, drag $k\n" + "  a line\n".repeat(80).trimEnd())
        val kept = Diagnostics.readSpeeds()
        assertEquals((71..90).toList(), kept.map { it.substringAfter("drag ").substringBefore("\n").toInt() })
        assertTrue(kept.all { it.lines().size == 81 })
        assertTrue("a photo was lost" in Diagnostics.read() && "Editor speed" !in Diagnostics.read())
        val all = Diagnostics.readAll()
        assertTrue("a photo was lost" in all && "drag 71\n" in all && "drag 90\n" in all && "drag 70\n" !in all)
    }

    /** A long drag makes hundreds of pictures. Those that are no longer shown are let go of while it goes on. */
    @Test fun noPictureStaysInTheMemory() {
        val timer = EditTimer({ 0 }, { "" }, told::add)
        val pictures = ArrayList<java.lang.ref.WeakReference<Any>>()
        val edits = ArrayList<java.lang.ref.WeakReference<Any>>()
        timer.touched(0, true)
        fun step(k: Int) {
            val edit = Any()
            val asked = Any()
            val photo = ByteArray(100_000)
            val red = ByteArray(100_000)
            timer.touched(k * 66_000_000L, true)
            timer.changed(edit, "piece", 1)
            timer.wanted(Layer.RED, asked, edit)
            timer.made(Layer.PHOTO, photo, edit)
            timer.made(Layer.RED, red, asked)
            timer.drew(Layer.PHOTO, photo)
            timer.drew(Layer.RED, red)
            timer.frame(k * 66_000_000L)
            edits += java.lang.ref.WeakReference(edit)
            pictures += java.lang.ref.WeakReference(photo as Any)
            pictures += java.lang.ref.WeakReference(red as Any)
        }
        for (k in 1..300) step(k)
        for (k in 1..20) if (pictures.count { it.get() != null } > 2) { System.gc(); Thread.sleep(50) }
        assertTrue("${pictures.count { it.get() != null }} of 600", pictures.count { it.get() != null } <= 2)
        assertTrue(edits.count { it.get() != null } <= 1)
        timer.finish()
        assertTrue(told[0], "300 changes" in told[0] && "300 pictures" in told[0])
    }

    /** Without Test mode there is no timer, and so no time is read. */
    @Test fun itIsOnlyThereInTestMode() {
        assertNull(editTimerFor(Settings().with(Keys.TEST_MODE, "false")) { "" })
        assertTrue(editTimerFor(Settings().with(Keys.TEST_MODE, "true")) { "" } != null)
        var made = 0
        assertEquals(1, (null as EditTimer?).part("x") { ++made })
        assertEquals(1, made)
        // a tap changes nothing and writes nothing
        val timer = EditTimer({ 0 }, { "" }, told::add)
        timer.touched(0, true)
        assertNull(timer.ends)
        timer.touched(0, false)
        assertEquals(100L, timer.ends)
        // a finger that is back before that goes on
        timer.touched(0, true)
        timer.rested()
        assertTrue(timer.running)
        timer.touched(0, false)
        timer.rested()
        timer.changed(Any(), "once")
        assertTrue(!timer.running && told.isEmpty())
    }

    @Test fun aDraggedMaskAndABrushAreMeasured() {
        timer = EditTimer({ rule.mainClock.currentTime * 1_000_000 }, { "" }, told::add)
        show(PhotoEdit(masks = listOf(Mask("M", listOf(Piece(PieceKind.RADIAL, listOf(0.5f, 0.5f, 0.2f, 0.2f, 0f, 0.5f))), Adjust(exposure = 0.5f)), Mask("B", listOf(Piece(PieceKind.BRUSH))))))
        tool("Masks")
        rule.onNodeWithContentDescription("M").performTouchInput { down(center); up() }
        rule.waitForIdle()
        // here nothing is drawn but for a picture, and without one the timer would wait for ever
        rule.mainClock.autoAdvance = false
        fun frame() { rule.mainClock.advanceTimeByFrame(); rule.onRoot().captureToImage().asAndroidBitmap().recycle() }
        // the red is made beside the screen, and takes as long as the computer needs
        fun rest() { for (k in 1..500) if (timer!!.pending) { Thread.sleep(10); frame() } }
        fun wait(until: Int) { for (k in 1..500) if (told.size < until) frame() }
        on { down(p(0.5f, 0.5f)) }
        for (k in 1..12) { on { moveBy(Offset(12f, 0f)) }; Thread.sleep(15); frame() }
        rest()
        assertTrue(!timer!!.pending)
        on { up() }
        wait(1)
        assertTrue(told[0], "piece, 2 masks" in told[0])
        for (name in listOf("photo behind", "red behind", "handles behind", "making: the red, what it covers", "making: the red, its picture")) line(told[0], name)
        assertTrue(told[0], numbers(told[0], "handles behind", "the finger")[0] <= 34f)
        assertEquals("the red of a circle comes with its handles", listOf(0f, 0f, 0f), numbers(told[0], "red behind", "the handles"))
        assertEquals(1, told.size)
        rule.onNodeWithContentDescription("B").performTouchInput { down(center); up() }
        repeat(20) { frame() }
        on { down(p(0.3f, 0.5f)) }
        repeat(10) { on { moveBy(Offset(12f, 0f)) }; frame() }
        rest()
        on { up() }
        wait(2)
        assertEquals(told.toString(), 2, told.size)
        assertTrue(told[1], "handles behind" in told[1] && "brush or line, 2 masks" in told[1] || "once, 2 masks" in told[1])
    }
}
