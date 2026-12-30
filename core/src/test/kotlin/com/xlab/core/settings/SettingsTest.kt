package com.xlab.core.settings

import com.xlab.core.look.arranged
import com.xlab.core.look.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsTest {
    @Test fun defaultsSurviveSaveAndLoad() = assertEquals(Settings(), parseSettings(Settings().toText()))

    @Test fun changedValuesSurviveSaveAndLoad() {
        val s = Settings().with(Keys.GRID, "true").with(Keys.QUALITY, "90").with(Keys.DEFAULT_LOOK, "leica")
        assertEquals(s, parseSettings(s.toText()))
        assertTrue(s.on(Keys.GRID)); assertEquals(90f, s.number(Keys.QUALITY))
    }

    @Test fun unknownKeyIsIgnored() = assertEquals(Settings(), parseSettings("nonsense=1"))

    @Test fun unusableValuesFallBackToDefault() {
        val s = parseSettings("${Keys.QUALITY}=900\n${Keys.GRID}=maybe\n${Keys.ASPECT}=7:1\n${Keys.HDR_STRENGTH}=NaN")
        assertEquals(Settings(), s)
    }

    @Test fun everySpecHasAUsableDefault() = specs.forEach { assertTrue(it.key, it.accepts(it.default)) }

    @Test fun testModeCanBeFoundAndTurnedOff() {
        assertEquals(listOf(Keys.TEST_MODE), searchSpecs("test mode").map { it.key })
        assertFalse(Settings().with(Keys.TEST_MODE, "false").on(Keys.TEST_MODE))
    }

    @Test fun nightKeepsLampsByDefaultAndTheChoiceSurvivesSaveAndLoad() {
        assertTrue(Settings().on(Keys.NIGHT_LAMP))
        assertEquals(listOf(Keys.NIGHT_LAMP), searchSpecs("keep lamps").map { it.key })
        val off = Settings().with(Keys.NIGHT_LAMP, "false")
        assertFalse(off.on(Keys.NIGHT_LAMP))
        assertEquals(off, parseSettings(off.toText()))
        assertEquals("nightLamp=false", off.changes())
        assertTrue(parseSettings("nightLamp=maybe").on(Keys.NIGHT_LAMP))
    }

    @Test fun onlyChangedSettingsAreListed() =
        assertEquals("quality=90 grid=true", Settings().with(Keys.GRID, "true").with(Keys.QUALITY, "90").with(Keys.LAST_EDIT, "Xlab edit 1;exposure=1.0").changes())

    @Test fun searchFindsByTitleOrHelp() {
        assertTrue(searchSpecs("grain").isNotEmpty() || searchSpecs("grid").isNotEmpty())
        assertFalse(searchSpecs("zzzz").isNotEmpty())
    }

    @Test fun theOldHdrFrameCountIsForgotten() {
        // version 0.7 wrote every value to its file, and six frames meant something else then
        assertEquals(4f, parseSettings("hdrFrames=6\nphotoDetail=fast").number(Keys.HDR_FRAMES))
    }

    @Test fun favouriteLooksComeFirstInTheOrderTheyWereMarked() {
        val looks = listOf("a", "b", "c", "d").map { Look(it, it) }
        assertEquals(listOf("d", "b", "a", "c"), arranged(looks, listOf("d", "gone", "b")).map { it.id })
        assertEquals(looks, arranged(looks, emptyList()))
        val s = Settings().withFavourite("d", true).withFavourite("b", true).withFavourite("d", true)
        assertEquals(listOf("d", "b"), s.favourites())
        assertEquals(listOf("d", "b"), parseSettings(s.toText()).favourites())
        assertEquals(listOf("b"), s.withFavourite("d", false).favourites())
        assertEquals(emptyList<String>(), Settings().favourites())
    }

    @Test fun theCameraOffersNormalRawHdrNightAndManual() {
        val offered = (specs.first { it.key == Keys.MODE }.kind as Kind.Choice).options
        assertEquals(listOf("photo" to "Normal", "raw" to "RAW", "hdr" to "HDR", "night" to "Night", "manual" to "Manual"), offered)
        assertEquals("raw", parseSettings("mode=raw").text(Keys.MODE))
    }

    /** RAW and the size of a normal photo are chosen on the camera screen now. */
    @Test fun nothingInTheSettingsDecidesWhatANormalPhotoIs() {
        assertEquals(emptyList<String>(), specs.filter { it.key == "photoDetail" || it.key == "saveRaw" || it.key == "rememberLook" }.map { it.key })
        assertEquals(Settings(), parseSettings("photoDetail=full\nsaveRaw=true\nrememberLook=false"))
    }
}
