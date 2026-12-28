package com.xlab.camera

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.Photo
import com.xlab.camera.camera.ShortFrame
import com.xlab.camera.ui.CameraActions
import com.xlab.camera.ui.CameraScreen
import com.xlab.camera.ui.CameraUi
import com.xlab.camera.ui.TestingHud
import com.xlab.core.face.Area
import com.xlab.camera.ui.EditActions
import com.xlab.camera.ui.EditPhoto
import com.xlab.camera.ui.HeatWarning
import com.xlab.camera.ui.LocalTables
import com.xlab.camera.ui.LookActions
import com.xlab.camera.ui.LookScreen
import com.xlab.camera.ui.PhotoGrid
import com.xlab.camera.ui.PhotoViewer
import com.xlab.camera.ui.PictureSource
import com.xlab.camera.ui.SettingsActions
import com.xlab.camera.ui.SettingsScreen
import com.xlab.camera.ui.ViewerActions
import com.xlab.camera.ui.XlabTheme
import com.xlab.camera.ui.heatSign
import com.xlab.camera.ui.lookSample
import com.xlab.camera.ui.samplePicture
import com.xlab.core.camera.Heat
import com.xlab.core.look.Correction
import com.xlab.core.look.bakeLook
import com.xlab.core.look.Look
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.io.File
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.pinch
import com.xlab.camera.ui.ManualReach
import com.xlab.camera.ui.focusText
import com.xlab.core.camera.Manual
import com.xlab.core.look.arranged
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.text.TextLayoutResult
import org.robolectric.annotation.Config
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ScreensTest {
    @get:Rule val rule = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    private val looks by lazy { app.looks.looks.value }

    private fun show(name: String, content: @Composable () -> Unit) {
        rule.setContent { XlabTheme { CompositionLocalProvider(LocalTables provides app.looks::table) { Surface(Modifier.fillMaxSize()) { Box(Modifier.padding(top = 38.dp, bottom = 16.dp)) { content() } } } } }
        rule.waitForIdle()
        picture(name)
    }

    private fun picture(name: String) {
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        file.outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val scene: @Composable (Modifier) -> Unit = {
        Box(it.background(Brush.verticalGradient(listOf(Color(0xFF7FA6CF), Color(0xFFC9B79A), Color(0xFF4D5B33)))))
    }

    @Test fun cameraTakesAPhotoAndSwitchesLook() {
        var shots = 0
        var look by mutableStateOf("neutral")
        show("camera") {
            CameraScreen(CameraUi(Settings().with(Keys.GRID, "true"), looks, look, tilt = { 0f }), CameraActions(shutter = { shots++ }, look = { look = it }), scene)
        }
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed().performClick()
        assertEquals(1, shots)
        rule.onNodeWithText("Velvia").performClick()
        assertEquals("velvia", look)
        rule.onNodeWithText("Night").assertIsDisplayed()
        rule.onNodeWithContentDescription("Settings").assertIsDisplayed().assertHasClickAction()
    }

    /** With large text "Edit film" no longer fit its button, and only "Edit" was left. */
    private fun theButtonBesideTheShutterIsWhole() {
        var tuning by mutableStateOf(false)
        show("camera-large-text") { CameraScreen(CameraUi(Settings(), looks, looks.first().id, tilt = { 0f }, tuning = tuning), CameraActions(), scene) }
        for (word in listOf("Edit film", "Done")) {
            tuning = word == "Done"
            rule.waitForIdle()
            val found = ArrayList<TextLayoutResult>()
            rule.onNodeWithText(word, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(found) }
            val text = found.single()
            assertEquals("so much of $word is there", word.length, text.getLineEnd(0, visibleEnd = true))
            assertTrue("$word is ${text.size.width} wide and needs ${text.multiParagraph.maxIntrinsicWidth}", text.size.width >= text.multiParagraph.maxIntrinsicWidth)
            val place = rule.onNodeWithText(word, useUnmergedTree = true).getBoundsInRoot()
            assertTrue("$word ends at ${place.right}", place.right < 393.dp - 8.dp)
        }
    }

    @Test @Config(fontScale = 1.3f) fun theButtonIsWholeWithLargeText() = theButtonBesideTheShutterIsWhole()

    @Test @Config(fontScale = 2f) fun theButtonIsWholeWithTheLargestText() = theButtonBesideTheShutterIsWhole()

    @Test fun pillsSayAndChangeTheirState() {
        var flash by mutableStateOf("off")
        var exposure by mutableStateOf(0.7f)
        show("camera-pills") {
            CameraScreen(
                CameraUi(Settings().with(Keys.HAND, "left"), looks, "neutral", flash = flash, timer = "3", exposure = exposure, tilt = { 0f }),
                CameraActions(flash = { flash = "auto" }, exposure = { exposure = it }), scene,
            )
        }
        rule.onNodeWithContentDescription("Flash off").assertHeightIsAtLeast(48.dp).performClick()
        rule.onNodeWithContentDescription("Flash auto").assertIsDisplayed()
        rule.onNodeWithContentDescription("Settings").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
        picture("camera-pills")
        rule.onNodeWithText("+0.7").performClick()
        assertEquals(0f, exposure)
    }

    @Test fun nightWhileBusyInWideShape() {
        val s = Settings().with(Keys.ASPECT, "16:9").with(Keys.HAND, "right")
        show("camera-night") { CameraScreen(CameraUi(s, looks, "leica", mode = "night", busy = true, saving = 1, tilt = { 4f }), CameraActions(), scene) }
        rule.onNodeWithText("Hold still").assertIsDisplayed()
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun everyModeSaysWhenToHoldStillAndWhenToMove() {
        var busy by mutableStateOf(true)
        rule.mainClock.autoAdvance = false
        show("camera-hold") { CameraScreen(CameraUi(Settings(), looks, "neutral", busy = busy), CameraActions(), scene) }
        rule.onNodeWithText("Hold still").assertIsDisplayed()
        busy = false
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("Done, you can move").assertIsDisplayed()
        picture("camera-done")
        rule.mainClock.advanceTimeBy(2_000)
        rule.onAllNodesWithText("Done, you can move").assertCountEquals(0)
        rule.mainClock.autoAdvance = true
    }

    @Test fun aFailedPhotoIsNotCalledDone() {
        var busy by mutableStateOf(true)
        var message by mutableStateOf<String?>(null)
        rule.mainClock.autoAdvance = false
        show("camera-failed") { CameraScreen(CameraUi(Settings(), looks, "neutral", busy = busy, message = message), CameraActions(), scene) }
        message = "The photo failed"
        busy = false
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("The photo failed").assertIsDisplayed()
        rule.onAllNodesWithText("Done, you can move").assertCountEquals(0)
        rule.mainClock.autoAdvance = true
    }

    @Test fun nightWaitsForEarlierPhotosButPhotoDoesNot() {
        var mode by mutableStateOf("photo")
        show("camera-saving") { CameraScreen(CameraUi(Settings(), looks, "neutral", mode = mode, saving = 1), CameraActions(), scene) }
        rule.onNodeWithContentDescription("Take photo").assertIsEnabled()
        mode = "night"
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun aHotPhoneWarnsButTheShutterStaysOpen() {
        var closed by mutableStateOf(0)
        show("camera-hot") {
            CameraScreen(CameraUi(Settings(), looks, "neutral", mode = "night", heat = heatSign(Heat.HOT, 45.4f)), CameraActions(), scene)
            if (closed == 0) HeatWarning(Heat.HOT, 45.4f) { closed++ }
        }
        assertEquals(null, heatSign(Heat.FINE, 40f))
        assertEquals("Phone is very hot", heatSign(Heat.VERY_HOT, Float.NaN))
        rule.onNodeWithText("Got it").performClick()
        assertEquals(1, closed)
        rule.onNodeWithText("Phone is hot, 45 °C").assertIsDisplayed()
        rule.onNodeWithContentDescription("Take photo").assertIsEnabled()
        picture("camera-hot-sign")
    }

    @Test fun zoomButtonsAndPinch() {
        var zoom by mutableStateOf(1f)
        show("camera-zoom") { CameraScreen(CameraUi(Settings(), looks, "neutral", zoom = zoom), CameraActions(zoom = { zoom = it }, pinch = { zoom *= it }), scene) }
        rule.onNodeWithContentDescription("Zoom 1x").assertIsSelected().assertHeightIsAtLeast(48.dp)
        rule.onNodeWithContentDescription("Zoom 2x").performClick()
        assertEquals(2f, zoom)
        rule.onNodeWithContentDescription("Zoom 2x").assertIsSelected()
        zoom = 1f
        rule.onRoot().performTouchInput {
            val middle = Offset(centerX, height * 0.35f)
            pinch(middle - Offset(60f, 0f), middle - Offset(110f, 0f), middle + Offset(60f, 0f), middle + Offset(110f, 0f))
        }
        rule.waitForIdle()
        assertTrue("$zoom", zoom in 1.2f..2.2f)
        picture("camera-zoom")
    }

    @Test fun aCameraWithoutZoomShowsNoButtons() {
        show("camera-no-zoom") { CameraScreen(CameraUi(Settings(), looks, "neutral", maxZoom = 1f), CameraActions(), scene) }
        rule.onAllNodesWithContentDescription("Zoom 2x").assertCountEquals(0)
    }

    @Test fun holdingLocksAndTappingFocuses() {
        val asked = mutableListOf<String>()
        var locked by mutableStateOf(false)
        show("camera-lock") {
            CameraScreen(
                CameraUi(Settings(), looks, "neutral", focusPoint = 0.4f to 0.5f, locked = locked, heat = "Phone is hot".takeIf { locked }),
                CameraActions(focus = { _, _ -> asked += "tap" }, lock = { _, _ -> asked += "hold"; locked = true }), scene,
            )
        }
        rule.onRoot().performTouchInput { click(Offset(centerX, height * 0.3f)) }
        rule.mainClock.advanceTimeBy(500)
        rule.onRoot().performTouchInput { longClick(Offset(centerX, height * 0.3f)) }
        rule.waitForIdle()
        assertEquals(listOf("tap", "hold"), asked)
        rule.onNodeWithText("Focus and brightness locked").assertIsDisplayed()
        picture("camera-lock")
    }

    @Test fun everythingCanBeSetByHandAndGivenBack() {
        var manual by mutableStateOf(Manual())
        show("camera-manual") { CameraScreen(CameraUi(Settings(), looks, "neutral", mode = "manual", manual = manual, exposure = 0.7f), CameraActions(manual = { manual = it }), scene) }
        rule.onNodeWithContentDescription("Exposure").assertIsDisplayed()
        rule.onNodeWithText("Shutter").performClick()
        rule.onNodeWithContentDescription("Shutter time").performSemanticsAction(SemanticsActions.SetProgress) { it(13f) }
        assertEquals(1_000_000_000L, manual.exposureNs)
        rule.onNodeWithText("ISO").performClick()
        rule.onNodeWithContentDescription("ISO").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        assertEquals(200, manual.iso)
        // nothing left for the exposure slider to change
        rule.onAllNodesWithContentDescription("Exposure").assertCountEquals(0)
        rule.onNodeWithText("Light").performClick()
        rule.onNodeWithText("Cloudy").performClick()
        assertEquals(6, manual.whiteBalance)
        rule.onNodeWithText("Focus").performClick()
        rule.onNodeWithContentDescription("Focus distance").performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        rule.onNodeWithText("25 cm").assertIsDisplayed()
        rule.onNodeWithText("1 s").assertIsDisplayed()
        picture("camera-manual")
        rule.onNodeWithText("Auto").performClick()
        assertEquals(null, manual.focus)
        assertEquals("Far", focusText(0f, ManualReach()))
        assertEquals("40 % near", focusText(4f, ManualReach(knowsDistance = false)))
    }

    @Test fun holdingALookMarksIt() {
        var settings by mutableStateOf(Settings())
        show("camera-favourites") {
            CameraScreen(
                CameraUi(settings, arranged(looks, settings.favourites()), "neutral"),
                CameraActions(favourite = { settings = settings.withFavourite(it, it !in settings.favourites()) }), scene,
            )
        }
        rule.onNodeWithText("Velvia").performTouchInput { longClick() }
        assertEquals(listOf("velvia"), settings.favourites())
        rule.waitForIdle()
        rule.onNodeWithText("Velvia").assertIsDisplayed()
        picture("camera-favourites")
        rule.onNodeWithText("Velvia").performTouchInput { longClick() }
        assertEquals(emptyList<String>(), settings.favourites())
    }

    @Test fun deniedCameraExplainsAndRetries() {
        var again = 0
        show("camera-denied") {
            CameraScreen(CameraUi(Settings(), looks, "neutral", ready = false, problem = "Xlab needs the camera."), CameraActions(retry = { again++ }), scene)
        }
        rule.onNodeWithText("Try again").performClick()
        assertEquals(1, again)
    }

    @Test fun settingsSearchFindsAndChanges() {
        var s by mutableStateOf(Settings())
        show("settings") { SettingsScreen(s, looks, SettingsActions(set = { k, v -> s = s.with(k, v) })) }
        rule.onNodeWithText("Looks").assertIsSelected()
        rule.onNodeWithText("Processing").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Processing").assertIsSelected()
        rule.onNodeWithText("Looks").assertIsNotSelected()
        rule.onNodeWithText("PROCESSING").assertIsDisplayed()
        picture("settings-processing")
        rule.onNodeWithContentDescription("Search settings").performTextInput("thirds")
        rule.onNodeWithText("Grid").performClick()
        assertEquals(true, s.on(Keys.GRID))
    }

    @Test fun keepLampsAtNightCanBeFoundAndTurnedOff() {
        var s by mutableStateOf(Settings())
        show("settings-night-lamps") { SettingsScreen(s, looks, SettingsActions(set = { k, v -> s = s.with(k, v) })) }
        rule.onNodeWithContentDescription("Search settings").performTextInput("lamps")
        rule.onNodeWithText("Keep lamps at night").assertIsDisplayed().performClick()
        assertEquals(false, s.on(Keys.NIGHT_LAMP))
    }

    @Test fun aPastedLineBreakDoesNotSpoilTheSearch() {
        show("settings-pasted") { SettingsScreen(Settings(), looks, SettingsActions()) }
        rule.onNodeWithContentDescription("Search settings").performTextInput("thirds\n")
        rule.onNodeWithText("Grid").assertIsDisplayed()
    }

    @Test fun lookEditor() {
        val look = looks.first { it.id == "gold" }
        show("look") { LookScreen(look, null, true, false, false, false, false, LookActions()) }
        rule.onNodeWithText("Contrast").assertIsDisplayed()
    }

    @Test fun renamingALookKeepsItsOtherChanges() {
        val saved = mutableListOf<Look>()
        var look by mutableStateOf(looks.first { it.id == "gold" }.copy(id = "mine", name = "Mine"))
        show("look-name") { LookScreen(look, null, false, false, false, false, false, LookActions(save = { saved += it; look = it })) }
        assertEquals("nothing is saved by just looking", 0, saved.size)
        look = look.copy(contrast = 0.17f)
        rule.waitForIdle()
        rule.onNodeWithText("Mine").performTextReplacement("Evening ")
        rule.waitForIdle()
        assertEquals("Evening", look.name)
        assertEquals(0.17f, look.contrast)
        // an empty name is never saved
        rule.onNodeWithText("Evening ").performTextReplacement("")
        rule.waitForIdle()
        assertEquals("Evening", look.name)
    }

    @Test fun aLookNameIsOneShortLine() {
        var look by mutableStateOf(looks.first { it.id == "gold" }.copy(id = "mine", name = "Mine"))
        show("look-name") { LookScreen(look, null, false, false, false, false, false, LookActions(save = { look = it })) }
        rule.onNodeWithText("Mine").performTextReplacement("a".repeat(45))
        rule.waitForIdle()
        assertEquals("a".repeat(30), look.name)
    }

    @Test fun theJumpRowFollowsTheScrollingList() {
        show("settings-top") { SettingsScreen(Settings(), looks, SettingsActions()) }
        repeat(20) { rule.onAllNodes(hasScrollToIndexAction())[1].performTouchInput { swipeUp() } }
        rule.waitForIdle()
        rule.onNodeWithText("App").assertIsSelected()
        rule.onNodeWithText("Reset everything").assertIsDisplayed()
        picture("settings-end")
    }

    @Test fun aChangedLookCanBeResetFromTheTop() {
        var resets = 0
        var changed by mutableStateOf(false)
        val look = looks.first { it.id == "gold" }
        show("look-photo") { LookScreen(look, tone(3), true, changed, false, false, false, LookActions(reset = { resets++ })) }
        rule.onNodeWithText("Reset").assertDoesNotExist()
        changed = true
        rule.waitForIdle()
        picture("look-photo")
        rule.onNodeWithText("Reset").performClick()
        assertEquals(1, resets)
    }

    private fun samples() = app.samplePicture().let { p -> looks.associate { it.id to lookSample(p, bakeLook(it, Correction(), app.looks.table(it), 17), it) } }

    @Test fun samplePictureFillsTheTilesAndTellsLooksApart() {
        val all = samples()
        assertEquals(looks.size, all.size)
        assertEquals(looks.size, all.values.map { b -> List(200) { b.getPixel(it * 37 % b.width, it * 11 % b.height) } }.distinct().size)
    }

    @Test fun filmIsChangedOnTheLivePicture() {
        var shown by mutableStateOf(looks)
        var tuning by mutableStateOf(false)
        val samples = samples()
        show("camera-films") {
            CameraScreen(
                CameraUi(Settings(), shown, "classic-chrome", samples = samples, tuning = tuning, focusPoint = 0.5f to 0.4f, lookChanged = shown != looks),
                CameraActions(tune = { tuning = !tuning }, changeLook = { l -> shown = shown.map { if (it.id == l.id) l else it } }), scene,
            )
        }
        rule.onNodeWithText("Edit film").performClick()
        rule.waitForIdle()
        picture("camera-tuning")
        rule.onNodeWithText("Fuji Classic Chrome").assertIsDisplayed()
        rule.onNodeWithText("Undo changes").assertDoesNotExist()
        rule.onNodeWithContentDescription("Grain amount").performSemanticsAction(SemanticsActions.SetProgress) { it(0.8f) }
        assertEquals(0.8f, shown.first { it.id == "classic-chrome" }.grain, 0.01f)
        rule.onNodeWithText("Undo changes").assertIsDisplayed()
        rule.onNodeWithText("Warmth").performScrollTo().performClick()
        rule.waitForIdle()
        picture("camera-warmth")
        rule.onNodeWithText("Done").performClick()
        rule.onNodeWithText("Night").assertIsDisplayed()
    }

    private fun tone(i: Int) = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.HSVToColor(floatArrayOf(i * 47f % 360, 0.35f, 0.7f))) }
    private val album = List(8) { Photo(Uri.parse("content://photos/$it"), "XLAB_20261225_07000${it}_000_${if (it % 2 == 0) "HDR" else "Night"}_Fuji-Velvia.jpg", if (it == 1) null else Uri.parse("content://originals/$it")) }
    private val source = PictureSource({ tone(it.lastPathSegment!!.toInt()) }, { uri, _ -> tone(uri.lastPathSegment!!.toInt()) })

    @Test fun noPhotosYet() {
        show("photos-empty") { PhotoGrid(emptyList(), 0, source, {}, {}) }
        rule.onNodeWithText("No photos yet").assertIsDisplayed()
    }

    @Test fun gridOpensAPhoto() {
        var opened = -1
        show("photos-grid") { PhotoGrid(album, 1, source, {}, { opened = it }) }
        rule.onNodeWithText("1 photo is still being finished").assertIsDisplayed()
        assertEquals(4, rule.onAllNodesWithText("HDR", useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithContentDescription("Photo 5").performClick()
        assertEquals(4, opened)
    }

    private fun manyPhotos(n: Int) = List(n) { Photo(Uri.parse("content://photos/$it"), "XLAB_20261225_070000_%03d_Photo_Neutral.jpg".format(it), null) }
    private fun tile(n: Int) = rule.onNodeWithContentDescription("Photo $n")
    private fun chosen() = rule.onAllNodes(isSelected()).fetchSemanticsNodes().map { it.config[SemanticsProperties.ContentDescription].single().removePrefix("Photo ").toInt() }

    /** Holds the middle of one photo, then moves over the others, all without letting go. */
    private fun hold(from: Int, vararg over: Int, release: Boolean = true) {
        val stops = (listOf(from) + over.toList()).map { tile(it).fetchSemanticsNode().boundsInRoot.center }
        rule.onRoot().performTouchInput {
            down(stops[0])
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            move()
            for ((a, b) in stops.zipWithNext()) for (step in 1..5) moveTo(a + (b - a) * (step / 5f))
            if (release) up()
        }
        rule.waitForIdle()
    }

    @Test fun holdingAPhotoStartsChoosingAndTapsToggle() {
        var opened = -1
        show("photos-choosing") { PhotoGrid(album, 0, source, {}, { opened = it }) }
        rule.onNodeWithText("Select").assertDoesNotExist()
        hold(2)
        assertEquals(listOf(2), chosen())
        rule.onNodeWithText("Photos").assertDoesNotExist()
        tile(5).performClick()
        tile(6).performClick()
        tile(2).performClick()
        assertEquals(listOf(5, 6), chosen())
        picture("photos-choosing")
        rule.onNodeWithText("All").performClick()
        assertEquals((1..8).toList(), chosen())
        rule.onNodeWithText("None").performClick()
        assertEquals(emptyList<Int>(), chosen())
        rule.onNodeWithText("Delete (0)").assertIsNotEnabled()
        assertEquals(-1, opened)
        rule.onNodeWithText("Cancel").performClick()
        rule.onNodeWithText("Photos").assertIsDisplayed()
        tile(3).performClick()
        assertEquals(2, opened)
    }

    @Test fun draggingChoosesEverythingOnTheWay() {
        show("photos-drag") { PhotoGrid(album, 0, source, {}, {}) }
        hold(2, 6)
        assertEquals(listOf(2, 3, 4, 5, 6), chosen())
        // back over the start: only what lies between the start and the finger counts
        hold(8, 4, 7)
        assertEquals((2..8).toList(), chosen())
        // starting on a chosen photo takes away
        hold(3, 5)
        assertEquals(listOf(2, 6, 7, 8), chosen())
        hold(3, 7, 3)
        assertEquals(listOf(2, 3, 6, 7, 8), chosen())
    }

    @Test fun draggingToTheEdgeScrollsOn() {
        show("photos-many") { PhotoGrid(manyPhotos(90), 0, PictureSource({ null }, { _, _ -> null }), {}, {}) }
        val bottom = rule.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        hold(5, release = false)
        rule.onRoot().performTouchInput { for (step in 1..10) moveTo(Offset(centerX, centerY + (bottom - centerY) * step / 10f)) }
        rule.waitForIdle()
        tile(90).assertIsDisplayed()
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        // the finger ended in the middle column of the last row
        rule.onNodeWithText("Delete (85)").assertIsEnabled()
        // and above the bar, not under it
        assertTrue(tile(90).fetchSemanticsNode().boundsInRoot.bottom <= rule.onNodeWithText("Delete (85)").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test fun holdingStillNearTheEdgeDoesNotScroll() {
        show("photos-still") { PhotoGrid(manyPhotos(90), 0, PictureSource({ null }, { _, _ -> null }), {}, {}) }
        val low = rule.onAllNodes(hasContentDescription("Photo ", substring = true)).fetchSemanticsNodes().maxOf { it.config[SemanticsProperties.ContentDescription].single().removePrefix("Photo ").toInt() }
        hold(low)
        assertEquals(listOf(low), chosen())
        tile(1).assertIsDisplayed()
    }

    @Test fun backEndsChoosingAndStaysOnThePage() {
        var left = 0
        lateinit var owner: OnBackPressedDispatcherOwner
        show("photos-back") {
            owner = LocalOnBackPressedDispatcherOwner.current!!
            BackHandler { left++ }
            PhotoGrid(album, 0, source, {}, {})
        }
        hold(1, 3)
        rule.runOnUiThread { owner.onBackPressedDispatcher.onBackPressed() }
        rule.onNodeWithText("Photos").assertIsDisplayed()
        assertEquals(0, left)
        // nothing is left over from last time
        hold(4)
        assertEquals(listOf(4), chosen())
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        rule.runOnUiThread { owner.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, left)
    }

    @Test fun severalPhotosAreDeletedOnlyAfterAsking() {
        var photos by mutableStateOf(album)
        val gone = mutableListOf<List<Photo>>()
        show("photos-delete") { PhotoGrid(photos, 0, source, {}, {}, { gone += it; photos = photos - it.toSet() }) }
        hold(2, 4)
        rule.onNodeWithText("Delete (3)").performClick()
        rule.onNodeWithText("Delete 3 photos?").assertIsDisplayed()
        picture("photos-delete")
        rule.onNodeWithText("Keep").performClick()
        assertEquals(0, gone.size)
        assertEquals(listOf(2, 3, 4), chosen())
        rule.onNodeWithText("Delete (3)").performClick()
        rule.onNodeWithText("Delete").performClick()
        assertEquals(listOf(album.subList(1, 4)), gone)
        rule.onNodeWithText("Photos").assertIsDisplayed()
        tile(5).assertIsDisplayed()
        tile(6).assertDoesNotExist()
    }

    @Test fun aNewPhotoWhileChoosingKeepsTheChoice() {
        var photos by mutableStateOf(album.drop(1))
        show("photos-new") { PhotoGrid(photos, 1, source, {}, {}) }
        hold(1, 2)
        photos = album
        rule.waitForIdle()
        assertEquals(listOf(2, 3), chosen())
        hold(5)
        assertEquals(listOf(2, 3, 5), chosen())
    }

    @Test fun viewerSwipesAndAsksBeforeDeleting() {
        var deleted: Photo? = null
        show("photo") { PhotoViewer(album, 0, 0, source, ViewerActions(delete = { deleted = it })) }
        rule.onNodeWithText("Edit").assertIsEnabled()
        rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("Photo 1 of 8").fetchSemanticsNodes().isNotEmpty() }
        picture("photo")
        rule.onNodeWithText("HDR · Fuji Velvia").assertIsDisplayed()
        rule.onNodeWithContentDescription("Photo 1 of 8").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Edit").assertIsNotEnabled()
        rule.onNodeWithText("Delete").performClick()
        assertEquals(null, deleted)
        rule.onNodeWithText("Delete photo").performClick()
        assertEquals(album[1], deleted)
    }

    @Test fun zoomedPhotoMovesInsteadOfSwiping() {
        show("photo-zoom") { PhotoViewer(album, 0, 0, source, ViewerActions()) }
        rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("Photo 1 of 8").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithContentDescription("Photo 1 of 8").performTouchInput { doubleClick() }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Photo 1 of 8").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Edit").assertIsEnabled()
    }

    @Test fun editing() {
        var look by mutableStateOf("gold")
        var edit by mutableStateOf(Edit())
        var extras by mutableStateOf(Extras())
        var moved = 0f
        val samples = samples()
        show("edit-film") {
            EditPhoto(
                tone(3), looks, look, samples, edit, extras, null, false,
                EditActions(look = { look = it }, edit = { edit = it }, extras = { extras = it }, move = { dx, _, _ -> moved += dx }),
            )
        }
        rule.onNodeWithText("Kodak Gold").assertIsDisplayed()
        rule.onNodeWithText("Portra").performClick()
        rule.onNodeWithText("Kodak Portra").assertIsDisplayed()
        // the picture only moves while it is being cut
        rule.onNodeWithContentDescription("The photo as it will be saved").performTouchInput { swipeRight() }
        assertEquals(0f, moved, 0f)

        rule.onNodeWithText("Light").performClick()
        rule.onNodeWithContentDescription("Brightness").performSemanticsAction(SemanticsActions.SetProgress) { it(0.2f) }
        rule.runOnIdle { assertEquals(0.2f, edit.brightness, 0.01f) }
        picture("edit-light")

        rule.onNodeWithText("Crop").performClick()
        rule.onNodeWithText("1:1").performClick()
        rule.onNodeWithText("Turn").performClick()
        rule.onNodeWithContentDescription("Straighten").performSemanticsAction(SemanticsActions.SetProgress) { it(-3f) }
        rule.runOnIdle { assertEquals("1:1" to 1, edit.shape to edit.quarter); assertEquals(-3f, edit.angle, 0.1f) }
        rule.onNodeWithContentDescription("The photo as it will be saved").performTouchInput { swipeRight() }
        assertTrue("$moved", moved > 0.2f)
        picture("edit-crop")

        rule.onNodeWithText("Extras").performClick()
        rule.onNodeWithText("White").performClick()
        rule.onNodeWithText("Date").performClick()
        rule.onNodeWithText("Strong").performClick()
        rule.runOnIdle { assertEquals(Extras(border = "white", date = true, leak = "strong"), extras) }
        picture("edit-extras")
    }

    @Test fun testingOverlayIsMissingWhenTestModeIsOff() {
        val hud = TestingHud(listOf(Area(0.2f, 0.2f, 0.5f, 0.6f)), ShortFrame.REPLACED, 800, 0.0016f, 2.1e-5f)
        show("camera-testing-off") {
            CameraScreen(CameraUi(Settings().with(Keys.TEST_MODE, "false"), looks, "neutral", testing = hud), CameraActions(), scene)
        }
        rule.onAllNodesWithContentDescription("Testing overlay").assertCountEquals(0)
        rule.onAllNodesWithText("short replaced").assertCountEquals(0)
        rule.onAllNodesWithText("faces 1").assertCountEquals(0)
    }

    @Test fun testingOverlayShowsFacesShortFrameAndNoiseWhenTestModeIsOn() {
        val hud = TestingHud(listOf(Area(0.2f, 0.2f, 0.5f, 0.6f)), ShortFrame.REPLACED, 800, 0.0016f, 2.1e-5f)
        show("camera-testing-on") {
            CameraScreen(CameraUi(Settings(), looks, "neutral", testing = hud), CameraActions(), scene)
        }
        rule.onNodeWithContentDescription("Testing overlay").assertIsDisplayed()
        rule.onNodeWithText("faces 1").assertIsDisplayed()
        rule.onNodeWithText("short replaced").assertIsDisplayed()
        rule.onNodeWithText("noise 0.001600 2.100e-05  ISO 800").assertIsDisplayed()
    }
}
