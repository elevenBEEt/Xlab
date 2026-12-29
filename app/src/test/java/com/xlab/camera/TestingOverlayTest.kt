package com.xlab.camera

import com.xlab.camera.camera.ShortFrame
import com.xlab.camera.camera.TestingShot
import com.xlab.camera.camera.shortFrameOf
import com.xlab.camera.ui.TestingHud
import com.xlab.camera.ui.faceOnView
import com.xlab.camera.ui.noiseLine
import com.xlab.camera.ui.shortWord
import com.xlab.camera.ui.testingHud
import com.xlab.camera.ui.testingLines
import com.xlab.core.face.Area
import com.xlab.core.raw.noiseFor
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import com.xlab.camera.ui.calmly
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestingOverlayTest {
    private val face = Area(0.2f, 0.3f, 0.4f, 0.6f)
    private val off = Settings().with(Keys.TEST_MODE, "false")
    private val on = Settings()

    /** Reading faces and noise for every live picture costs heat for nothing. The time here is made up, so a busy computer changes nothing. */
    @Test fun theOverlayIsWorkedOutAFewTimesASecond() = runTest {
        val pictures = MutableStateFlow(0L)
        val seen = mutableListOf<Pair<Long, Long>>()
        val reader = launch { pictures.calmly().collect { seen += testScheduler.currentTime to it } }
        repeat(100) {
            delay(10)
            pictures.value++
        }
        reader.cancel()
        assertEquals("$seen", listOf(0L, 300L, 600L, 900L), seen.map { it.first })
        // picture n comes after 10 n ms
        assertTrue("$seen: always the newest", seen.all { (at, picture) -> picture in at / 10 - 1..at / 10 })
    }

    @Test fun overlayStaysOffWhenTestModeIsOff() {
        assertNull(
            testingHud(off, listOf(face), 90, 1f, TestingShot(ShortFrame.REPLACED, 1e-3f, 2e-5f, 800), 800),
        )
        assertNull(testingHud(off, emptyList(), 90, 1f, null, null))
    }

    @Test fun overlayReadsFacesShortFrameAndNoiseWhenTestModeIsOn() {
        val hud = testingHud(
            on, listOf(face), 90, 1f,
            TestingShot(ShortFrame.REPLACED, 0.0016f, 2.1e-5f, 800),
            liveIso = 100,
        )
        assertNotNull(hud)
        assertEquals(1, hud!!.faces.size)
        assertEquals(ShortFrame.REPLACED, hud.short)
        assertEquals(800, hud.iso)
        assertEquals(0.0016f, hud.noiseS)
        assertEquals(2.1e-5f, hud.noiseO)
        assertEquals(listOf("faces 1", "short replaced", "noise 0.001600 2.100e-05  ISO 800"), testingLines(hud))
    }

    @Test fun liveNoiseUsesTheSameModelAsDevelop() {
        val hud = testingHud(on, emptyList(), 90, 1f, null, liveIso = 6400)
        val (s, o) = noiseFor(6400, 0f, 0f)
        assertEquals(s, hud!!.noiseS)
        assertEquals(o, hud.noiseO)
        assertEquals(6400, hud.iso)
        assertEquals(ShortFrame.NONE, hud.short)
    }

    @Test fun aFaceOnTheSensorLandsOnTheUprightPreview() {
        // sensor is a quarter turn from an upright phone: sensor (0,0) is view (1,0)
        val mapped = faceOnView(Area(0f, 0f, 0.2f, 0.1f), 90, 1f)
        assertEquals(0.9f, mapped.left, 1e-5f)
        assertEquals(0f, mapped.top, 1e-5f)
        assertEquals(1f, mapped.right, 1e-5f)
        assertEquals(0.2f, mapped.bottom, 1e-5f)
    }

    @Test fun zoomKeepsTheMiddleAndPushesTheEdgesOut() {
        val middle = faceOnView(Area(0.45f, 0.45f, 0.55f, 0.55f), 0, 2f)
        assertEquals(0.4f, middle.left, 1e-5f)
        assertEquals(0.6f, middle.right, 1e-5f)
        val edge = faceOnView(Area(0f, 0f, 0.1f, 0.1f), 0, 2f)
        assertTrue(edge.left < 0f)
    }

    @Test fun shortFrameTellsKeptFromReplaced() {
        val lights = listOf(1.0, 4.0, 22.6, 22.6, 22.6)
        assertEquals(ShortFrame.REPLACED, shortFrameOf(1, lights))
        assertEquals(ShortFrame.KEPT, shortFrameOf(0, lights))
        assertEquals(ShortFrame.LOST, shortFrameOf(null, lights))
        assertEquals(ShortFrame.NONE, shortFrameOf(null, listOf(1.0, 4.0)))
        assertEquals("—", shortWord(ShortFrame.NONE))
        assertEquals("kept", shortWord(ShortFrame.KEPT))
        assertEquals("replaced", shortWord(ShortFrame.REPLACED))
        assertEquals("lost", shortWord(ShortFrame.LOST))
    }

    @Test fun noiseLineIsPlainWhenNothingWasMeasured() {
        assertEquals("noise —", noiseLine(null, null, null))
        assertEquals("noise — —  ISO 50", noiseLine(50, null, null))
        assertEquals(
            listOf("faces 0", "short —", "noise —"),
            testingLines(TestingHud(emptyList(), ShortFrame.NONE, null, null, null)),
        )
    }
}
