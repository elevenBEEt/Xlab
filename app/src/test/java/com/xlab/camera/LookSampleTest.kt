package com.xlab.camera

import com.xlab.camera.ui.LOOK_THUMB_LONG
import com.xlab.camera.ui.lookPreviewKey
import com.xlab.camera.ui.lookPreviewPixels
import com.xlab.camera.ui.thumbnailSize
import com.xlab.core.look.Correction
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.bakeLook
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookSampleTest {
    private val plain = Look("plain", "Plain")
    private val warm = Look("warm", "Warm", curve = listOf(0f to 0f, 0.5f to 0.72f, 1f to 1f), warmth = 0.4f)

    private fun grey(width: Int = 48, height: Int = 36, level: Int = 128) =
        IntArray(width * height) { (0xff shl 24) or (level shl 16) or (level shl 8) or level }

    private fun table(look: Look) = bakeLook(look, Correction(), CubeLut.identity(17), 17)

    @Test fun thumbnailKeepsTheShapeAndNeverGrows() {
        assertEquals(192 to 148, thumbnailSize(280, 216))
        assertEquals(96 to 128, thumbnailSize(96, 128))
        assertEquals(LOOK_THUMB_LONG to LOOK_THUMB_LONG, thumbnailSize(400, 400, LOOK_THUMB_LONG))
        val (w, h) = thumbnailSize(1, 1)
        assertEquals(1, w)
        assertEquals(1, h)
    }

    @Test fun strengthChangesThePreview() {
        val src = IntArray(48 * 36) { i ->
            val r = 80 + (i * 13) % 140
            val g = 60 + (i * 7) % 120
            val b = 40 + (i * 3) % 100
            (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        val full = lookPreviewPixels(src, 48, 36, table(warm), warm)
        val weak = warm.copy(strength = 0f)
        val none = lookPreviewPixels(src, 48, 36, table(weak), weak)
        assertFalse(full.contentEquals(none))
    }

    @Test fun grainChangesThePreviewAndKeepsTheAverageClose() {
        val src = grey()
        val quiet = lookPreviewPixels(src, 48, 36, table(plain), plain)
        val grainy = plain.copy(grain = 1f)
        val noisy = lookPreviewPixels(src, 48, 36, table(grainy), grainy)
        assertFalse(quiet.contentEquals(noisy))
        assertTrue(noisy.map { it and 255 }.distinct().size > 8)
        val before = quiet.map { it and 255 }.average()
        val after = noisy.map { it and 255 }.average()
        assertEquals(before, after, 3.0)
    }

    @Test fun noGrainMatchesTheTableAlone() {
        val src = grey(level = 90)
        val withLook = lookPreviewPixels(src, 48, 36, table(plain), plain)
        val again = lookPreviewPixels(src, 48, 36, table(plain), plain.copy(grain = 0f, grainSize = 3f))
        assertArrayEquals(withLook, again)
    }

    @Test fun grainSizeChangesTheSpecksWhenThePictureIsLargeEnough() {
        val width = 480
        val height = 360
        val src = grey(width, height)
        val fine = plain.copy(grain = 0.8f, grainSize = 0.5f)
        val coarse = plain.copy(grain = 0.8f, grainSize = 3f)
        val a = lookPreviewPixels(src, width, height, table(fine), fine)
        val b = lookPreviewPixels(src, width, height, table(coarse), coarse)
        assertFalse(a.contentEquals(b))
    }

    @Test fun grainStillShowsOnAThumbnailTheSizeOfTheTiles() {
        val width = LOOK_THUMB_LONG
        val height = 148
        val src = grey(width, height)
        val quiet = lookPreviewPixels(src, width, height, table(plain), plain)
        val grainy = plain.copy(grain = 0.7f)
        val noisy = lookPreviewPixels(src, width, height, table(grainy), grainy)
        assertFalse(quiet.contentEquals(noisy))
    }

    @Test fun theSameLookAlwaysMakesTheSamePreview() {
        val src = grey()
        val look = warm.copy(grain = 0.5f, strength = 0.7f)
        val first = lookPreviewPixels(src, 48, 36, table(look), look)
        val second = lookPreviewPixels(src, 48, 36, table(look), look)
        assertArrayEquals(first, second)
    }

    @Test fun thePreviewKeyIgnoresTheNameAndKeepsGrainAndStrength() {
        val a = warm.copy(name = "One", grain = 0.4f, strength = 0.6f)
        val b = warm.copy(name = "Two", grain = 0.4f, strength = 0.6f)
        assertEquals(lookPreviewKey(a), lookPreviewKey(b))
        assertFalse(lookPreviewKey(a) == lookPreviewKey(a.copy(grain = 0.9f)))
        assertFalse(lookPreviewKey(a) == lookPreviewKey(a.copy(strength = 0.2f)))
        assertFalse(lookPreviewKey(a) == lookPreviewKey(a.copy(grainSize = 2f)))
    }
}
