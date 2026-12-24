package com.xlab.core.look

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    private fun CubeLut.at(r: Float, g: Float, b: Float) = FloatArray(3).also { sample(r, g, b, it) }

    @Test fun identityLeavesColorUnchanged() =
        assertArrayEquals(floatArrayOf(0.2f, 0.55f, 0.9f), CubeLut.identity(17).at(0.2f, 0.55f, 0.9f), 1e-4f)

    @Test fun truncatedCubeFileIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { CubeLut.parse("LUT_3D_SIZE 2\n0 0 0\n") }
    }

    @Test fun cubeFileReadsRedFastest() {
        val rows = (0 until 8).joinToString("\n") { "${it and 1} ${it shr 1 and 1} ${it shr 2}" }
        val lut = CubeLut.parse("# note\nTITLE \"x\"\nLUT_3D_SIZE 2\n$rows\n")
        assertArrayEquals(floatArrayOf(0.8f, 0.1f, 0.3f), lut.at(0.8f, 0.1f, 0.3f), 1e-5f)
    }

    @Test fun missingSettingsAreNeutral() {
        val l = parseLook("x", "name=X")
        assertEquals("X", l.name)
        assertEquals(1f, l.strength); assertEquals(0f, l.grain); assertEquals(1f, l.contrast)
    }

    @Test fun lookSurvivesSavingAndLoading() {
        val l = parseLook("x", "name=X\ncontrast=1.2\ncurve=0:0.02,0.5:0.55,1:0.98\nhue.green=10,0.7,-0.1\nmono=0.3,0.6,0.1")
        assertEquals(l, parseLook("x", l.toText()))
    }

    @Test fun badNumbersFallBackToNeutral() = assertEquals(1f, parseLook("x", "contrast=abc").contrast)

    @Test fun neutralLookChangesNothing() {
        val lut = bakeLook(parseLook("x", "name=X"), Correction(), null)
        assertArrayEquals(floatArrayOf(0.13f, 0.5f, 0.77f), lut.at(0.13f, 0.5f, 0.77f), 1e-4f)
    }

    @Test fun zeroStrengthIgnoresTheRecipe() {
        val lut = bakeLook(parseLook("x", "strength=0\ncurve=0:0.3,1:0.5"), Correction(), null)
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f), lut.at(0.2f, 0.4f, 0.6f), 1e-4f)
    }

    @Test fun zeroSaturationIsGrey() {
        val o = bakeLook(parseLook("x", "saturation=0"), Correction(), null).at(0.9f, 0.3f, 0.1f)
        assertEquals(o[0], o[1], 1e-4f); assertEquals(o[1], o[2], 1e-4f)
    }

    @Test fun monoRecipeIsGrey() {
        val o = bakeLook(parseLook("x", "mono=0.3,0.6,0.1"), Correction(), null).at(0.9f, 0.3f, 0.1f)
        assertEquals(o[0], o[1], 1e-4f); assertEquals(o[1], o[2], 1e-4f)
    }

    @Test fun hueRuleOnlyTouchesItsOwnColor() {
        val lut = bakeLook(parseLook("x", "hue.green=0,0.3,0"), Correction(), null)
        val green = lut.at(0.25f, 0.75f, 0.25f)
        assertTrue(green[1] - green[0] < 0.25f)
        assertArrayEquals(floatArrayOf(0.75f, 0.25f, 0.25f), lut.at(0.75f, 0.25f, 0.25f), 0.01f)
    }

    @Test fun greysStayOrderedAndInRange() {
        val lut = bakeLook(parseLook("x", "contrast=1.6\nwarmth=0.6\nsaturation=1.8\ncurve=0:0.03,0.3:0.22,0.7:0.8,1:0.98"), Correction(), null)
        var last = -1f
        for (i in 0..50) {
            val o = lut.at(i / 50f, i / 50f, i / 50f)
            assertTrue(o.all { it in 0f..1f })
            assertTrue(o[1] >= last - 1e-4f); last = o[1]
        }
    }

    @Test fun phoneCorrectionShiftsGreyBeforeTheLook() {
        val o = bakeLook(parseLook("x", ""), Correction(red = 0.1f), null).at(0.5f, 0.5f, 0.5f)
        assertTrue(o[0] > 0.52f); assertEquals(0.5f, o[1], 0.02f)
    }
}
