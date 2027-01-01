package com.xlab.camera

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import com.xlab.core.edit.colorSliders
import com.xlab.core.edit.lightSliders
import com.xlab.core.edit.Mix
import com.xlab.core.edit.History
import com.xlab.core.edit.PhotoEdit
import com.xlab.camera.ui.edit.EditUi
import com.xlab.camera.save.Preset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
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
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.Photo
import com.xlab.camera.camera.ShortFrame
import com.xlab.camera.ui.CameraActions
import com.xlab.camera.ui.CameraScreen
import com.xlab.camera.ui.CameraUi
import com.xlab.camera.ui.TestingHud
import com.xlab.core.face.Area
import com.xlab.camera.ui.edit.EditActions
import com.xlab.camera.ui.edit.EditPhoto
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
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pinch
import com.xlab.camera.ui.ManualReach
import com.xlab.camera.ui.focusText
import com.xlab.core.camera.Manual
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.getBoundsInRoot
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

    @Test fun cameraTakesAPhoto() {
        var shots = 0
        show("camera") { CameraScreen(CameraUi(Settings().with(Keys.GRID, "true"), tilt = { 0f }), CameraActions(shutter = { shots++ }), scene) }
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed().performClick()
        assertEquals(1, shots)
        rule.onNodeWithText("Night").assertIsDisplayed()
        rule.onNodeWithContentDescription("Settings").assertIsDisplayed().assertHasClickAction()
    }

    @Test fun theCameraSaysWhatEachChoiceGives() {
        var mode by mutableStateOf("photo")
        show("camera-choices") { CameraScreen(CameraUi(Settings(), mode = mode, tilt = { 0f }), CameraActions(mode = { mode = it }), scene) }
        val says = listOf(
            "Normal" to "Your phone's own 8 MP photo",
            "RAW" to "12 MP sensor file, with a normal photo beside it",
            "HDR" to "12 MP from several frames, for bright and dark together",
            "Night" to "Several frames for the dark. Hold still",
            "Manual" to "12 MP with your own time, ISO and focus",
        )
        for ((name, line) in says) {
            rule.onNodeWithText(name).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
            rule.onNodeWithText(name).assertIsSelected()
            rule.onNodeWithText(line).assertIsDisplayed()
            picture("camera-choice-$name")
        }
        assertEquals("manual", mode)
    }

    @Test fun filmsAreNotOnTheCameraScreen() {
        show("camera-no-films") { CameraScreen(CameraUi(Settings()), CameraActions(), scene) }
        rule.onAllNodesWithText("Edit film").assertCountEquals(0)
    }

    private fun everyChoiceCanBeReached() {
        var mode by mutableStateOf("photo")
        show("camera-choices-large") { CameraScreen(CameraUi(Settings(), mode = mode), CameraActions(mode = { mode = it }), scene) }
        rule.onNodeWithText("Manual").performScrollTo().assertIsDisplayed().performClick()
        assertEquals("manual", mode)
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun everyChoiceFitsASmallScreen() = everyChoiceCanBeReached()

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun everyChoiceCanBeReachedWithTheLargestText() = everyChoiceCanBeReached()

    @Test fun flashIsForNormalAndRawAndTheyDoNotWaitForEarlierPhotos() {
        var mode by mutableStateOf("photo")
        show("camera-raw-flash") { CameraScreen(CameraUi(Settings(), mode = mode, saving = 1), CameraActions(), scene) }
        for (kind in listOf("photo", "raw")) {
            mode = kind
            rule.onNodeWithContentDescription("Flash off").assertIsEnabled()
            rule.onNodeWithContentDescription("Take photo").assertIsEnabled()
        }
        mode = "hdr"
        rule.onNodeWithContentDescription("Flash off").assertIsNotEnabled()
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun aPhoneWithoutSensorFilesOffersOnlyNormal() {
        show("camera-no-raw") { CameraScreen(CameraUi(Settings(), hasRaw = false), CameraActions(), scene) }
        rule.onNodeWithText("Normal").assertIsEnabled()
        for (name in listOf("RAW", "HDR", "Night", "Manual")) rule.onNodeWithText(name).assertIsNotEnabled()
    }

    @Test fun pillsSayAndChangeTheirState() {
        var flash by mutableStateOf("off")
        var exposure by mutableStateOf(0.7f)
        show("camera-pills") {
            CameraScreen(
                CameraUi(Settings().with(Keys.HAND, "left"), flash = flash, timer = "3", exposure = exposure, tilt = { 0f }),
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
        show("camera-night") { CameraScreen(CameraUi(s, mode = "night", busy = true, saving = 1, tilt = { 4f }), CameraActions(), scene) }
        rule.onNodeWithText("Hold still").assertIsDisplayed()
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun everyModeSaysWhenToHoldStillAndWhenToMove() {
        var busy by mutableStateOf(true)
        rule.mainClock.autoAdvance = false
        show("camera-hold") { CameraScreen(CameraUi(Settings(), busy = busy), CameraActions(), scene) }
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
        show("camera-failed") { CameraScreen(CameraUi(Settings(), busy = busy, message = message), CameraActions(), scene) }
        message = "The photo failed"
        busy = false
        rule.mainClock.advanceTimeBy(300)
        rule.onNodeWithText("The photo failed").assertIsDisplayed()
        rule.onAllNodesWithText("Done, you can move").assertCountEquals(0)
        rule.mainClock.autoAdvance = true
    }

    @Test fun nightWaitsForEarlierPhotosButPhotoDoesNot() {
        var mode by mutableStateOf("photo")
        show("camera-saving") { CameraScreen(CameraUi(Settings(), mode = mode, saving = 1), CameraActions(), scene) }
        rule.onNodeWithContentDescription("Take photo").assertIsEnabled()
        mode = "night"
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun aHotPhoneWarnsButTheShutterStaysOpen() {
        var closed by mutableStateOf(0)
        show("camera-hot") {
            CameraScreen(CameraUi(Settings(), mode = "night", heat = heatSign(Heat.HOT, 45.4f)), CameraActions(), scene)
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
        show("camera-zoom") { CameraScreen(CameraUi(Settings(), zoom = zoom), CameraActions(zoom = { zoom = it }, pinch = { zoom *= it }), scene) }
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
        show("camera-no-zoom") { CameraScreen(CameraUi(Settings(), maxZoom = 1f), CameraActions(), scene) }
        rule.onAllNodesWithContentDescription("Zoom 2x").assertCountEquals(0)
    }

    @Test fun holdingLocksAndTappingFocuses() {
        val asked = mutableListOf<String>()
        var locked by mutableStateOf(false)
        show("camera-lock") {
            CameraScreen(
                CameraUi(Settings(), focusPoint = 0.4f to 0.5f, locked = locked, heat = "Phone is hot".takeIf { locked }),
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
        show("camera-manual") { CameraScreen(CameraUi(Settings(), mode = "manual", manual = manual, exposure = 0.7f), CameraActions(manual = { manual = it }), scene) }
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
        // the first belongs to the open slider, the other is what the camera decides about the frames
        rule.onAllNodesWithText("Auto")[0].performClick()
        assertEquals(null, manual.focus)
        rule.onNodeWithText("Frames").performClick()
        rule.onNodeWithText("One frame").performClick()
        assertEquals(true, manual.oneFrame)
        rule.onNodeWithText("One").assertIsDisplayed()
        picture("camera-one-frame")
        rule.onAllNodesWithText("Auto")[0].performClick()
        assertEquals(false, manual.oneFrame)
        assertEquals("Far", focusText(0f, ManualReach()))
        assertEquals("40 % near", focusText(4f, ManualReach(knowsDistance = false)))
    }

    private fun manualFits(name: String, large: Boolean) {
        show(name) { CameraScreen(CameraUi(Settings(), mode = "manual", manual = Manual(exposureNs = 125_000L, iso = 6400, whiteBalance = 4, focus = 4f, oneFrame = true)), CameraActions(), scene) }
        for (part in listOf("Shutter", "ISO", "Light", "Focus", "Frames")) {
            val node = rule.onNodeWithText(part)
            if (large) node.performScrollTo()
            val text = node.assertIsDisplayed().getBoundsInRoot()
            assertTrue("$part $text", text.left >= 0.dp && text.right <= rule.onRoot().getBoundsInRoot().right)
        }
        rule.onNodeWithText("Frames").performClick()
        rule.onNodeWithText("One frame").performScrollTo().assertIsDisplayed()
        picture(name)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun manualFitsASmallScreen() = manualFits("manual-small", large = false)
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun manualFitsTheLargestText() = manualFits("manual-largest", large = true)

    @Test fun deniedCameraExplainsAndRetries() {
        var again = 0
        show("camera-denied") {
            CameraScreen(CameraUi(Settings(), ready = false, problem = "Xlab needs the camera."), CameraActions(retry = { again++ }), scene)
        }
        rule.onNodeWithText("Try again").performClick()
        assertEquals(1, again)
    }

    @Test fun settingsSearchFindsAndChanges() {
        var s by mutableStateOf(Settings())
        show("settings") { SettingsScreen(s, looks, SettingsActions(set = { k, v -> s = s.with(k, v) })) }
        fun jump(name: String) = rule.onNode(hasText(name) and isSelectable())
        jump("Photo").assertIsSelected()
        jump("Processing").performClick()
        rule.waitForIdle()
        jump("Processing").assertIsSelected()
        jump("Photo").assertIsNotSelected()
        rule.onNode(hasText("Processing") and isHeading()).assertIsDisplayed()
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
        rule.onNode(hasText("App") and isSelectable()).assertIsSelected()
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

    private fun samples() = checkNotNull(BitmapFactory.decodeStream(javaClass.getResourceAsStream("/sample.jpg"))).let { p -> looks.associate { it.id to lookSample(p, bakeLook(it, Correction(), app.looks.table(it), 17), it) } }

    @Test fun samplePictureFillsTheTilesAndTellsLooksApart() {
        val all = samples()
        assertEquals(looks.size, all.size)
        assertEquals(looks.size, all.values.map { b -> List(200) { b.getPixel(it * 37 % b.width, it * 11 % b.height) } }.distinct().size)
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

    /** The name of a day lies between the photos, and a finger that stops there has still passed those before it. */
    @Test fun choosingGoesOnOverTheNameOfADay() {
        val photos = List(6) { Photo(Uri.parse("content://photos/$it"), "XLAB_202612${25 - it / 3}_07000${9 - it}_000_Photo_Neutral.jpg", null) }
        show("photos-days") { PhotoGrid(photos, 0, source, {}, {}) }
        val day = rule.onNodeWithText("24 December", substring = true).fetchSemanticsNode().boundsInRoot.center
        val from = tile(1).fetchSemanticsNode().boundsInRoot.center
        val right = tile(3).fetchSemanticsNode().boundsInRoot.center.x
        rule.onRoot().performTouchInput {
            down(from)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveTo(Offset(right, day.y))
            up()
        }
        rule.waitForIdle()
        assertTrue("${chosen()}", chosen().containsAll(listOf(1, 2, 3)))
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
        rule.onNodeWithText("25 Dec 2026, 07:00").assertIsDisplayed()
        rule.onNodeWithText("HDR, Fuji Velvia").assertIsDisplayed()
        rule.onNodeWithContentDescription("Photo 1 of 8").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Edit").assertIsNotEnabled()
        rule.onNodeWithText("Delete").performClick()
        assertEquals(null, deleted)
        rule.onNodeWithText("Delete photo").performClick()
        assertEquals(album[1], deleted)
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun anEditedPhotoSaysSoOnASmallScreen() = edited("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun anEditedPhotoSaysSoWithTheLargestText() = edited("largest")

    private fun edited(size: String) {
        show("photo-edited-$size") { PhotoViewer(album, 0, 0, source, ViewerActions(), setOf(album[0].uri)) }
        rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("Photo 1 of 8").fetchSemanticsNodes().isNotEmpty() }
        picture("photo-edited-$size")
        // all of it can be read
        val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        rule.onNodeWithText("Keep editing", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(results)
        assertEquals("Keep editing".length, results.single().getLineEnd(0, visibleEnd = true))
        rule.onNodeWithContentDescription("Photo 1 of 8").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Edit").assertIsDisplayed()
    }

    @Test fun aTimeIsSaidAsSomeoneWouldSayIt() {
        val zone = java.time.ZoneId.of("Asia/Kolkata")
        fun at(text: String) = java.time.LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
        val now = at("2027-01-01T13:40:00")
        for ((then, said) in listOf(
            "2027-01-01T13:39:30" to "Just now", "2027-01-01T13:35:00" to "5 min ago", "2027-01-01T12:41:00" to "59 min ago", "2027-01-01T11:30:00" to "2 h ago", "2026-12-31T23:59:00" to "Yesterday",
            "2026-12-31T00:01:00" to "Yesterday", "2026-12-30T23:59:00" to "30 Dec 2026", "2027-01-01T14:00:00" to "Just now",
        )) assertEquals(said, com.xlab.camera.ui.ago(at(then), now, zone))
        assertEquals("10 min ago", com.xlab.camera.ui.ago(at("2026-12-31T23:55:00"), at("2027-01-01T00:05:00"), zone))
        assertEquals("2 Mar", com.xlab.camera.ui.ago(at("2027-03-02T10:00:00"), at("2027-04-02T10:00:00"), zone))
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun editsFitOnASmallScreen() = edits("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun editsFitWithTheLargestText() = edits("largest")

    private fun edits(size: String) {
        val now = System.currentTimeMillis()
        val kept = List(5) { com.xlab.camera.save.KeptEdit("$it", album[it], now - it * it * 5_000_000L - 300_000, "") }
        val pictures = com.xlab.camera.ui.EditPictures({ k, _ -> tone(k.id.toInt()) }, { tone(7) })
        var page by mutableStateOf("grid")
        var tab by mutableStateOf(com.xlab.camera.ui.PhotoTab.EDITS)
        show("edits-$size") {
            when (page) {
                "grid" -> com.xlab.camera.ui.EditsGrid(kept, pictures, {}, {}) { com.xlab.camera.ui.PhotoTabs(tab) { tab = it } }
                "none" -> com.xlab.camera.ui.EditsGrid(emptyList(), pictures, {}, {}) { com.xlab.camera.ui.PhotoTabs(tab) { tab = it } }
                else -> com.xlab.camera.ui.EditViewer(kept, 1, pictures, com.xlab.camera.ui.EditViewerActions())
            }
        }
        repeat(5) { Thread.sleep(50); rule.waitForIdle() }
        picture("edits-$size")
        rule.onNodeWithText("Edits").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("Xlab").assertIsDisplayed().performClick()
        assertEquals(com.xlab.camera.ui.PhotoTab.XLAB, tab)
        for (name in listOf("none", "viewer")) {
            page = name
            repeat(5) { Thread.sleep(50); rule.waitForIdle() }
            picture("edits-$name-$size")
        }
        for (name in listOf("Keep editing", "Delete edit", "Hold to see the original")) {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNodeWithText(name, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(results)
            assertEquals(name.length, results.single().getLineEnd(0, visibleEnd = true))
        }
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

    /** The editor with everything behind it but the picture itself. */
    private class Editing(start: PhotoEdit, val looks: List<Look>, picture: Bitmap, val samples: Map<String, Bitmap> = emptyMap()) {
        var picture by mutableStateOf(picture)
        var history by mutableStateOf(History(start))
        var family by mutableStateOf(0)
        var touched by mutableStateOf<Offset?>(null)
        var comparing by mutableStateOf(false)
        var mine by mutableStateOf(emptyList<Preset>())
        var whole by mutableStateOf(false)
        var source by mutableStateOf<com.xlab.core.edit.Worked?>(null)
        var part by mutableStateOf<com.xlab.core.render.Part?>(null)
        val edit get() = history.now
        var working by mutableStateOf(false)
        val bars = List(64) { kotlin.math.exp(-(it - 22f) * (it - 22f) / 220f) }

        @Composable
        fun Show() = EditPhoto(
            EditUi(picture, edit, looks, samples, mine, history.canUndo, history.canRedo, bars, family, touched, comparing, working = working, source = source, whole = whole),
            EditActions(
                change = { e, key -> history = history.put(e, key) }, done = { history = history.settled() }, undo = { history = history.undo() }, redo = { history = history.redo() },
                compare = { comparing = it }, family = { family = it }, pick = { at, picked -> touched = at; family = 1; picked(1) }, whole = { whole = it }, closer = { part = it },
                keepPreset = { n, s, g -> mine = mine + Preset("p${mine.size}", n, edit, s, g) }, changePreset = { p -> mine = mine.map { if (it.id == p.id) p else it } }, deletePreset = { mine = mine - it },
            ),
        )
    }

    private fun slide(name: String, to: Float) = rule.onNodeWithContentDescription(name).performSemanticsAction(SemanticsActions.SetProgress) { it(to) }
    private val thePhoto get() = rule.onNodeWithContentDescription("The photo as it will be saved")

    @Test fun editing() {
        val e = Editing(PhotoEdit("gold"), looks, tone(3), samples())
        show("edit-presets") { e.Show() }
        rule.openTool("Presets")
        rule.onNodeWithText("Portra").performClick()
        assertEquals("portra", e.edit.film)
        slide("Strength", 0.6f)
        assertEquals(0.6f, e.edit.strength, 0.01f)
        // a frame only moves while it is being cut
        val cut = e.edit.cut
        thePhoto.performTouchInput { swipeRight() }
        assertEquals(cut, e.edit.cut)

        rule.openTool("Light")
        for ((name, slider) in lightSliders) {
            slide(slider.label, 0.5f)
            assertEquals(name, 0.5f, slider.get(e.edit.adjust), 0.001f)
        }
        picture("edit-light")
        rule.openTool("Color")
        for ((name, slider) in colorSliders) {
            slide(slider.label, -0.25f)
            assertEquals(name, -0.25f, slider.get(e.edit.adjust), 0.001f)
        }
        picture("edit-color")

        rule.openTool("Crop")
        // the shapes need to know how large the photo is
        e.source = com.xlab.core.edit.Worked(com.xlab.core.raw.PackedImage(400, 300, IntArray(120_000)))
        rule.waitForIdle()
        rule.onNodeWithText("1:1").performClick()
        rule.onNodeWithContentDescription("Turn").performClick()
        slide("Straighten", -3f)
        assertEquals("1:1" to 1, e.edit.cut.shape to e.edit.cut.quarter)
        assertEquals(-3f, e.edit.cut.angle, 0.1f)
        // it is as wide as the photo, so it moves up and down
        val y = e.edit.cut.y
        thePhoto.performTouchInput { down(center); moveBy(Offset(0f, height * 0.05f)); moveBy(Offset(0f, height * 0.05f)); up() }
        assertTrue("${e.edit.cut}", e.edit.cut.y > y + 0.05f)
        picture("edit-crop")

        rule.openTool("Extras")
        rule.onNodeWithText("White").performClick()
        rule.onNodeWithText("On").performClick()
        rule.onNodeWithText("Strong").performClick()
        assertEquals(Extras(border = "white", date = true, leak = "strong"), e.edit.extras)
        picture("edit-extras")
    }

    @Test fun aSliderFollowsTheFingerAndTwoTapsSetItBack() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-slider") { e.Show() }
        rule.openTool("Light")
        val shadows = rule.onNodeWithContentDescription("Shadows").performScrollTo()
        // a tap beside the knob is a small step, and one on the knob or the name is none
        fun tapAt(x: Float) { shadows.performTouchInput { click(Offset(width * x, height * 0.7f)) }; rule.mainClock.advanceTimeBy(1_000); rule.waitForIdle() }
        tapAt(0.75f)
        assertEquals(0.01f, e.edit.adjust.shadows, 1e-5f)
        repeat(2) { tapAt(0.3f) }
        assertEquals(-0.01f, e.edit.adjust.shadows, 1e-5f)
        tapAt(0.53f)
        shadows.performTouchInput { click(Offset(width * 0.08f, height * 0.15f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(-0.01f, e.edit.adjust.shadows, 1e-5f)
        repeat(3) { rule.onNodeWithContentDescription("Undo").performClick() }
        assertEquals(0f, e.edit.adjust.shadows, 0f)
        rule.onNodeWithContentDescription("Undo").assertIsNotEnabled()
        // a finger that only rested there to see something is no tap
        shadows.performTouchInput { down(Offset(width * 0.75f, height * 0.7f)); advanceEventTime(900) }
        rule.mainClock.advanceTimeBy(900)
        shadows.performTouchInput { up() }
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(0f, e.edit.adjust.shadows, 0f)
        shadows.performTouchInput { down(center); repeat(10) { moveBy(Offset(width * 0.02f, 0f)) }; up() }
        assertTrue("${e.edit.adjust.shadows}", e.edit.adjust.shadows in 0.2f..0.9f)
        rule.onNodeWithContentDescription("Undo").assertIsEnabled()
        // each time the finger is lifted ends a step
        val once = e.edit.adjust.shadows
        shadows.performTouchInput { down(center); repeat(10) { moveBy(Offset(width * 0.02f, 0f)) }; up() }
        assertTrue(e.edit.adjust.shadows > once)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(once, e.edit.adjust.shadows, 0f)
        rule.mainClock.advanceTimeBy(1_000)
        // on the knob, which moved with the finger, and on the name. Beside the knob it would be two small steps
        val at = e.edit.adjust.shadows
        shadows.performTouchInput { val from = 22.dp.toPx(); doubleClick(Offset(from + (at + 1f) / 2f * (width - 2 * from), height * 0.7f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0f, e.edit.adjust.shadows, 0f)
        rule.onNodeWithContentDescription("Undo").performClick()
        assertEquals(at, e.edit.adjust.shadows, 0f)
        shadows.performTouchInput { doubleClick(Offset(30.dp.toPx(), height * 0.15f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0f, e.edit.adjust.shadows, 0f)
        // back to where the finger left it, then to the start
        rule.onNodeWithContentDescription("Undo").performClick()
        assertTrue(e.edit.adjust.shadows > 0.2f)
        rule.onNodeWithContentDescription("Undo").performClick().assertIsNotEnabled()
        assertEquals(PhotoEdit(), e.edit)
        rule.onNodeWithContentDescription("Redo").performClick()
        assertTrue(e.edit.adjust.shadows > 0.2f)
    }

    @Test fun holdingThePhotoShowsItAsItWas() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-hold") { e.Show() }
        thePhoto.performTouchInput { down(center); advanceEventTime(800) }
        rule.mainClock.advanceTimeBy(800)
        rule.waitForIdle()
        assertTrue(e.comparing)
        rule.onNodeWithText("As it was").assertIsDisplayed()
        thePhoto.performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(!e.comparing)
    }

    @Test fun aCurveIsBentByHand() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-curve") { e.Show() }
        rule.openTool("Curve")
        fun field(of: String) = rule.onNode(hasContentDescription("Curve of $of", substring = true))
        // a tap puts a point on the line, and the picture stays as it is
        field("all").performTouchInput { click(Offset(width * 0.3f, height * 0.6f)) }
        val point = e.edit.adjust.curves.all[1]
        assertEquals(point.first, point.second, 0.01f)
        field("all").performTouchInput { down(Offset(width * 0.3f, height * 0.7f)); moveBy(Offset(0f, -height * 0.05f)); moveBy(Offset(0f, -height * 0.05f)); up() }
        assertEquals(3, e.edit.adjust.curves.all.size)
        assertTrue("${e.edit.adjust.curves.all}", e.edit.adjust.curves.all[1].second > point.second + 0.08f)
        picture("edit-curve")
        val bent = e.edit.adjust.curves.all[1]
        rule.onNodeWithText("Blue").performClick()
        field("blue").performTouchInput { down(Offset(width * 0.95f, height * 0.05f)); moveBy(Offset(0f, height * 0.2f)); up() }
        assertTrue("${e.edit.adjust.curves.blue}", e.edit.adjust.curves.blue.last().second < 0.9f)
        reset()
        assertEquals(emptyList<Any>(), e.edit.adjust.curves.blue)
        // off the field takes the point away
        rule.onNodeWithText("All").performClick()
        field("all").performTouchInput { down(Offset(width * (0.04f + 0.92f * bent.first), height * (0.96f - 0.92f * bent.second))); moveTo(Offset(width * 0.4f, -height * 0.3f)); up() }
        assertEquals(PhotoEdit(), e.edit)
    }

    @Test fun twoFingersLookCloserAndTwoTapsShowAllOfItAgain() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-zoom") { e.Show() }
        rule.openTool("Light")
        assertEquals(null, e.part)
        val whole = thePhoto.getBoundsInRoot()
        // what lies between the fingers stays there
        thePhoto.performTouchInput { pinch(Offset(width * 0.2f, height * 0.25f), Offset(width * 0.1f, height * 0.25f), Offset(width * 0.3f, height * 0.25f), Offset(width * 0.4f, height * 0.25f)) }
        rule.waitForIdle()
        val part = e.part!!
        assertEquals("$part", 0.25f - 0.25f / 3, part.top, 0.01f)
        assertEquals("$part", 0.25f + 0.75f / 3, part.bottom, 0.01f)
        // sideways it only starts to move once it is as wide as the screen
        assertEquals("$part", 0.25f, (part.left + part.right) / 2, 0.13f)
        picture("edit-zoom-close")

        // one finger moves it, but not past its edges, and changes nothing about the photo
        val room = rule.onRoot()
        room.performTouchInput { down(center.copy(y = height * 0.3f)); repeat(12) { moveBy(Offset(-width * 0.2f, 0f)) }; up() }
        rule.waitForIdle()
        assertEquals("${e.part}", 1f, e.part!!.right, 0.001f)
        assertEquals(part.right - part.left, e.part!!.right - e.part!!.left, 0.01f)
        room.performTouchInput { down(center.copy(y = height * 0.3f)); repeat(12) { moveBy(Offset(0f, height * 0.05f)) }; up() }
        rule.waitForIdle()
        assertEquals("${e.part}", 0f, e.part!!.top, 0.001f)
        assertEquals("${e.part}", part.bottom - part.top, e.part!!.bottom, 0.01f)
        assertEquals(PhotoEdit(), e.edit)

        // it stays that close in another tool
        rule.openTool("Color")
        rule.waitForIdle()
        assertTrue(e.part != null)
        rule.mainClock.advanceTimeBy(1_000)
        room.performTouchInput { doubleClick(center.copy(y = height * 0.3f)) }
        rule.waitForIdle()
        assertEquals(null, e.part)
        assertEquals(whole, thePhoto.getBoundsInRoot())
    }

    @Test fun holdingStillComparesCloseUpAndCropShowsAllOfIt() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-zoom-hold") { e.Show() }
        rule.openTool("Mixer")
        val room = rule.onRoot()
        room.performTouchInput { doubleClick(center.copy(y = height * 0.3f)) }
        rule.waitForIdle()
        val part = e.part!!
        assertEquals("$part", 0.5f, (part.left + part.right) / 2, 0.02f)
        // a finger is never quite still
        room.performTouchInput { down(center.copy(y = height * 0.3f)); moveBy(Offset(2f, 1f)); advanceEventTime(800) }
        rule.mainClock.advanceTimeBy(800)
        rule.waitForIdle()
        assertTrue(e.comparing)
        assertEquals(part, e.part)
        room.performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(!e.comparing)
        // a touch finds its place in the photo, not on the screen
        rule.mainClock.advanceTimeBy(1_000)
        room.performTouchInput { click(center.copy(y = height * 0.3f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0.5f, e.touched!!.x, 0.02f)
        assertTrue("${e.touched} in $part", e.touched!!.y in part.top..part.bottom)
        // also far from the middle, where a photo that is not close up would give another place
        rule.mainClock.advanceTimeBy(1_000)
        room.performTouchInput { click(Offset(width * 0.9f, height * 0.3f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals("$part", part.left + 0.9f * (part.right - part.left), e.touched!!.x, 0.02f)
        rule.openTool("Crop")
        rule.waitForIdle()
        assertEquals(null, e.part)
    }

    /** A message or a smaller window leaves the photo less room while a tool is open, and touches have to know. */
    @Test fun touchesFindThePhotoAfterItChangedItsShape() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-shapes") { e.Show() }
        rule.openTool("Mixer")
        for ((w, h) in listOf(400 to 300, 300 to 500, 400 to 200)) {
            e.picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            rule.waitForIdle()
            thePhoto.performTouchInput { click(Offset(width * 0.1f, height * 0.9f)) }
            rule.mainClock.advanceTimeBy(1_000)
            rule.waitForIdle()
            assertEquals("$w x $h", 0.1f, e.touched!!.x, 0.02f)
            assertEquals("$w x $h", 0.9f, e.touched!!.y, 0.02f)
        }
    }

    /** Saving needs the memory of the close-up, and gives it back if it did not work. */
    @Test fun aCloseUpWaitsWhileThePhotoIsSaved() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-saving") { e.Show() }
        fun spread() { thePhoto.performTouchInput { pinch(center - Offset(60f, 0f), center - Offset(200f, 0f), center + Offset(60f, 0f), center + Offset(200f, 0f)) }; rule.waitForIdle() }
        spread()
        assertTrue(e.part != null)
        e.working = true
        rule.waitForIdle()
        assertEquals(null, e.part)
        spread()
        assertEquals(null, e.part)
        e.working = false
        rule.waitForIdle()
        assertTrue(e.part != null)
    }

    @Test fun touchesFindThePhotoAfterItChangedItsSize() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        var high by mutableStateOf(700.dp)
        e.source = com.xlab.core.edit.Worked(com.xlab.core.raw.PackedImage(400, 300, IntArray(120_000)))
        show("edit-sizes") { Box(Modifier.height(high)) { e.Show() } }
        for (tool in listOf("Crop", "Mixer")) {
            rule.openTool(tool)
            for (h in listOf(700.dp, 520.dp)) {
                high = h
                rule.waitForIdle()
                if (tool == "Crop") {
                    e.history = History(PhotoEdit())
                    rule.waitForIdle()
                    thePhoto.performTouchInput { down(centerLeft); moveBy(Offset(width * 0.25f, 0f)); moveBy(Offset(width * 0.25f, 0f)); up() }
                    rule.waitForIdle()
                    assertEquals("$h", 0.5f, e.edit.cut.wide, 0.02f)
                } else {
                    thePhoto.performTouchInput { click(Offset(width * 0.1f, height * 0.9f)) }
                    rule.mainClock.advanceTimeBy(1_000)
                    rule.waitForIdle()
                    assertEquals("$h", 0.1f, e.touched!!.x, 0.02f)
                    assertEquals("$h", 0.9f, e.touched!!.y, 0.02f)
                }
            }
        }
    }

    @Test fun aPointOfTheCurveIsWhereTheFingerIsAlsoAfterTheFieldChangedItsSize() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        var high by mutableStateOf(700.dp)
        show("edit-curve-size") { Box(Modifier.height(high)) { e.Show() } }
        rule.openTool("Curve")
        val field = rule.onNode(hasContentDescription("Curve of all", substring = true))
        val inset = with(rule.density) { 14.dp.toPx() }
        for (h in listOf(700.dp, 480.dp, 640.dp)) {
            high = h
            rule.waitForIdle()
            field.performTouchInput {
                fun at(x: Float, y: Float) = Offset(inset + x * (width - 2 * inset), inset + (1f - y) * (height - 2 * inset))
                down(at(0.75f, 0.75f))
                moveTo(at(0.7f, 0.8f))
                moveTo(at(0.6f, 0.9f))
                up()
            }
            rule.waitForIdle()
            val point = e.edit.adjust.curves.all.single { it.first > 0f && it.first < 1f }
            assertEquals("$h", 0.6f, point.first, 0.01f)
            assertEquals("$h", 0.9f, point.second, 0.01f)
            reset()
        }
    }

    @Test fun resetIsForTheChosenColorAndTheOthersKeepTheirMark() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-curve-reset") { e.Show() }
        rule.openTool("Curve")
        for (color in listOf("Red", "Blue")) {
            rule.onNodeWithText(color).performClick()
            rule.onNode(hasContentDescription("Curve of ${color.lowercase()}", substring = true)).performTouchInput { down(center); moveBy(Offset(0f, -height * 0.2f)); up() }
        }
        val red = e.edit.adjust.curves.red
        assertEquals(3, red.size)
        rule.onNodeWithContentDescription("Red is changed").assertIsDisplayed()
        rule.onNodeWithContentDescription("Blue is changed").assertIsDisplayed()
        rule.onNodeWithContentDescription("Green is changed").assertDoesNotExist()
        reset()
        assertEquals(com.xlab.core.edit.Curves(red = red), e.edit.adjust.curves)
        rule.onNodeWithContentDescription("Blue is changed").assertDoesNotExist()
        rule.onNodeWithContentDescription("Red is changed").assertIsDisplayed()
    }

    private fun theCurveIsLarge(share: Float) {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-curve-large") { e.Show() }
        rule.openTool("Light")
        val before = thePhoto.getBoundsInRoot()
        rule.openTool("Curve")
        val field = rule.onNode(hasContentDescription("Curve of all", substring = true)).getBoundsInRoot()
        val whole = rule.onRoot().getBoundsInRoot()
        assertTrue("${field.width} of ${whole.width}", field.width > whole.width * share)
        assertEquals(field.width.value, field.height.value, 1f)
        // it lies on the photo, which has more room now
        val photo = thePhoto.getBoundsInRoot()
        assertTrue("$photo was $before", photo.height > before.height)
        assertTrue("$field on $photo", field.top < photo.bottom && field.bottom > photo.top)
        // nothing covers the curve, and all beside it can be reached
        val compare = rule.onNodeWithText("Compare").assertIsDisplayed().getBoundsInRoot()
        assertTrue("$compare below $field", compare.top >= field.bottom)
        val bar = rule.onNodeWithContentDescription("More").getBoundsInRoot()
        assertTrue("$field below $bar", field.top >= bar.bottom)
        for (name in listOf("Red", "Green", "Blue", "All")) rule.onNodeWithText(name).performScrollTo().performClick().assertIsSelected()
    }

    @Test fun theCurveIsAlmostAsWideAsTheScreen() = theCurveIsLarge(0.85f)
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun theCurveIsLargeOnASmallScreen() = theCurveIsLarge(0.85f)
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theCurveIsLargeWithTheLargestText() = theCurveIsLarge(0.8f)
    // two apps on one screen: here the height is what limits it
    @Test @Config(qualifiers = "w411dp-h560dp", fontScale = 1f) fun theCurveLeavesRoomForItsButtonInAShortWindow() = theCurveIsLarge(0.5f)

    @Test fun holdingCompareTakesTheCurveOffThePhoto() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-curve-compare") { e.Show() }
        rule.openTool("Curve")
        val field = hasContentDescription("Curve of all", substring = true)
        rule.onNodeWithText("Compare").performTouchInput { down(center) }
        rule.waitForIdle()
        assertTrue(e.comparing)
        rule.onNode(field).assertDoesNotExist()
        rule.onNodeWithText("As it was").assertIsDisplayed()
        rule.onNodeWithText("Compare").performTouchInput { up() }
        rule.waitForIdle()
        assertTrue(!e.comparing)
        rule.onNode(field).assertIsDisplayed()
        // another finger picks another tool while this one still holds
        rule.onNodeWithText("Compare").performTouchInput { down(center) }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Back to Light").performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertTrue(!e.comparing)
        rule.onNode(field).assertDoesNotExist()
        rule.onNodeWithText("Compare").assertDoesNotExist()
        assertEquals(PhotoEdit(), e.edit)
    }

    @Test fun theMixerTakesAColorFromThePhoto() {
        val e = Editing(PhotoEdit(), looks, tone(3))
        show("edit-mixer") { e.Show() }
        rule.openTool("Mixer")
        thePhoto.performTouchInput { click(Offset(width * 0.25f, height * 0.5f)) }
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0.25f, e.touched!!.x, 0.02f)
        rule.onNodeWithContentDescription("Orange").assertIsSelected()
        slide("Hue", -0.1f)
        slide("Saturation", 0.35f)
        slide("Lightness", 0.14f)
        assertEquals(Mix(-0.1f, 0.35f, 0.14f), e.edit.adjust.mixer[1])
        assertEquals(7, e.edit.adjust.mixer.count { it == Mix() })
        picture("edit-mixer")
        rule.onNodeWithContentDescription("Blue").performClick()
        slide("Hue", 0.5f)
        assertEquals(0.5f, e.edit.adjust.mixer[5].hue, 0f)
    }

    @Test fun presetsOfMyOwn() {
        val e = Editing(PhotoEdit(cut = Edit(shape = "1:1")), looks, tone(3), samples())
        show("edit-own") { e.Show() }
        rule.openTool("Presets")
        rule.onNodeWithText("+ Save").performScrollTo().assertIsNotEnabled()
        rule.onNodeWithText("Warm").performScrollTo().performClick()
        rule.onNodeWithText("Honey").performClick()
        assertEquals("warm-honey", e.edit.film)
        picture("edit-warm")
        rule.onNodeWithText("+ Save").performScrollTo().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Beach")
        rule.onNodeWithText("Save").performClick()
        rule.onNodeWithText("Beach").assertIsDisplayed()
        picture("edit-mine")
        reset()
        assertEquals(PhotoEdit(cut = Edit(shape = "1:1")), e.edit)
        rule.onNodeWithText("Beach").performClick()
        assertEquals("warm-honey" to "1:1", e.edit.film to e.edit.cut.shape)
        rule.onNodeWithContentDescription("More about Beach").performScrollTo().performClick()
        rule.onNodeWithText("Delete Beach").performClick()
        assertEquals(0, e.mine.size)
        rule.onNodeWithText("Change a photo until", substring = true).assertIsDisplayed()
        rule.onNodeWithText("B&W").performScrollTo().performClick()
        rule.onNodeWithText("Soft").assertIsDisplayed()
    }

    private fun everyTool(name: String) {
        val e = Editing(PhotoEdit("gold"), looks, tone(3))
        show(name) { e.Show() }
        rule.onNodeWithContentDescription("Save copy").assertIsDisplayed()
        val parts = listOf("Light" to "Exposure", "Color" to "Warmth", "Curve" to "Green", "Mixer" to "Hue", "Effects" to "Texture", "Detail" to "Sharpening", "Crop" to "Straighten", "Extras" to "Border", "Presets" to "Gold")
        for ((tool, part) in parts) {
            rule.openTool(tool)
            // whatever leads to a tool is large enough for a thumb
            val buttons = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
            for (k in rule.onAllNodes(buttons).fetchSemanticsNodes().indices) rule.onAllNodes(buttons)[k].assertHeightIsAtLeast(48.dp)
            rule.onNode(if (tool == "Crop") hasContentDescription(part) else hasText(part), useUnmergedTree = true).assertIsDisplayed()
            picture("$name-$tool")
        }
        thePhoto.assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1.3f) fun everyToolOfTheEditorFitsASmallScreenWithLargeText() = everyTool("edit-small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun everyToolOfTheEditorCanBeUsedWithTheLargestText() = everyTool("edit-largest")

    /** A drawn evening over hills, for the pictures in the README. */
    private fun evening(warmth: Float = 0f): Bitmap {
        val w = 900
        val h = 1200
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        fun shift(color: Long) = AndroidColor.HSVToColor(FloatArray(3).also { AndroidColor.colorToHSV(color.toInt(), it); it[0] = (it[0] + warmth + 360f) % 360f })
        paint.shader = android.graphics.LinearGradient(0f, 0f, 0f, h * 0.7f, intArrayOf(shift(0xFF2F4B7C), shift(0xFF8E7BA6), shift(0xFFF2A65A)), null, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.shader = null
        paint.color = shift(0xFFFFE9B8)
        canvas.drawCircle(w * 0.64f, h * 0.47f, 62f, paint)
        for ((i, color) in listOf(0xFF8C6A86, 0xFF5B4A6B, 0xFF352F4C, 0xFF191A2C).withIndex()) {
            paint.color = shift(color)
            val hill = android.graphics.Path().apply {
                moveTo(0f, h.toFloat())
                for (x in 0..w step 6) lineTo(x.toFloat(), h * (0.55f + 0.105f * i) + 46f * kotlin.math.sin(x / (150f - 18f * i) + i * 2.1f) + 17f * kotlin.math.sin(x / 47f + i))
                lineTo(w.toFloat(), h.toFloat())
            }
            canvas.drawPath(hill, paint)
        }
        return out
    }

    @Test fun picturesForTheReadme() {
        val photo = evening()
        val live: @Composable (Modifier) -> Unit = { Image(photo.asImageBitmap(), null, it, contentScale = ContentScale.Crop) }
        val several = List(18) { evening(it * 19f % 90f - 45f) }
        val pictures = PictureSource({ several[it.lastPathSegment!!.toInt() % several.size] }, { _, _ -> photo })
        val roll = List(18) { Photo(Uri.parse("content://photos/$it"), "XLAB_20261225_18%02d00_000_%s.jpg".format(40 - it, listOf("Photo_Normal", "HDR_Neutral", "Photo_Normal", "Photo_Kodak-Gold", "Night_Neutral")[it % 5]), Uri.parse("content://originals/$it")) }
        val films = looks.associate { it.id to lookSample(Bitmap.createScaledBitmap(photo, 144, 192, true), bakeLook(it, Correction(), app.looks.table(it), 17), it) }
        val inGold = looks.first { it.id == "gold" }.let { lookSample(photo, bakeLook(it, Correction(), app.looks.table(it)), it) }
        var page by mutableStateOf("camera")
        show("readme-camera") {
            when (page) {
                "camera" -> CameraScreen(CameraUi(Settings(), thumbnail = several[3], tilt = { 0f }), CameraActions(), live)
                "edit" -> EditPhoto(EditUi(inGold, PhotoEdit("gold", 0.8f), looks, films, canUndo = true), EditActions(), 38.dp)
                "photos" -> PhotoGrid(roll, 0, pictures, {}, {}, bottom = { com.xlab.camera.ui.PhotoTabs(com.xlab.camera.ui.PhotoTab.XLAB) {} })
                else -> SettingsScreen(Settings(), looks, SettingsActions())
            }
        }
        for (name in listOf("edit", "photos", "settings")) {
            page = name
            rule.waitForIdle()
            if (name == "edit") rule.openTool("Presets")
            if (name == "photos") rule.waitUntil(5_000) { rule.onNodeWithContentDescription("Photo 1").captureToImage().asAndroidBitmap().let { it.getPixel(it.width / 2, it.height / 4) } != 0xFF2A2A2A.toInt() }
            picture("readme-$name")
        }
        rule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test fun testingOverlayIsMissingWhenTestModeIsOff() {
        val hud = TestingHud(listOf(Area(0.2f, 0.2f, 0.5f, 0.6f)), ShortFrame.REPLACED, 800, 0.0016f, 2.1e-5f)
        show("camera-testing-off") {
            CameraScreen(CameraUi(Settings().with(Keys.TEST_MODE, "false"), testing = hud), CameraActions(), scene)
        }
        rule.onAllNodesWithContentDescription("Testing overlay").assertCountEquals(0)
        rule.onAllNodesWithText("short replaced").assertCountEquals(0)
        rule.onAllNodesWithText("faces 1").assertCountEquals(0)
    }

    @Test fun testingOverlayShowsFacesShortFrameAndNoiseWhenTestModeIsOn() {
        val hud = TestingHud(listOf(Area(0.2f, 0.2f, 0.5f, 0.6f)), ShortFrame.REPLACED, 800, 0.0016f, 2.1e-5f)
        show("camera-testing-on") {
            CameraScreen(CameraUi(Settings(), testing = hud), CameraActions(), scene)
        }
        rule.onNodeWithContentDescription("Testing overlay").assertIsDisplayed()
        rule.onNodeWithText("faces 1").assertIsDisplayed()
        rule.onNodeWithText("short replaced").assertIsDisplayed()
        rule.onNodeWithText("noise 0.001600 2.100e-05  ISO 800").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 1f) fun theGalleryFitsOnASmallScreen() = gallery("small")
    @Test @Config(qualifiers = "w360dp-h640dp", fontScale = 2f) fun theGalleryFitsWithTheLargestText() = gallery("largest")

    private fun gallery(size: String) {
        val now = System.currentTimeMillis()
        val all = List(8) { com.xlab.camera.save.GalleryPhoto(album[it], now - it / 3 * 86_400_000L * 2, "${it % 2}", if (it % 2 == 0) "Camera" else "A very long name of an album") }
        var sees by mutableStateOf(com.xlab.camera.save.Sees.ALL)
        var chosen by mutableStateOf<String?>(null)
        var asked = 0
        var opened: Uri? = null
        show("gallery-$size") {
            com.xlab.camera.ui.GalleryGrid(all, sees, chosen, source, {}, { chosen = it }, { asked++ }, { opened = it.photo.uri }) { com.xlab.camera.ui.PhotoTabs(com.xlab.camera.ui.PhotoTab.GALLERY) {} }
        }
        repeat(4) { Thread.sleep(50); rule.waitForIdle() }
        picture("gallery-$size")
        rule.onNodeWithText("Today").assertIsDisplayed()
        for (name in listOf("Xlab", "Gallery", "Edits")) {
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            rule.onNodeWithText(name, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action!!(results)
            assertEquals(name.length, results.single().getLineEnd(0, visibleEnd = true))
        }
        rule.onNodeWithContentDescription("Photo 2").performClick()
        assertEquals(album[1].uri, opened)
        rule.onNodeWithContentDescription("Album: All albums").performClick()
        rule.onNodeWithText("A very long name of an album").performClick()
        rule.waitForIdle()
        picture("gallery-album-$size")
        rule.onNodeWithContentDescription("Photo 2").performClick()
        assertEquals(album[3].uri, opened)
        sees = com.xlab.camera.save.Sees.SOME
        rule.waitForIdle()
        picture("gallery-some-$size")
        rule.onNodeWithText("Allow all").assertIsDisplayed().performClick()
        sees = com.xlab.camera.save.Sees.NOTHING
        rule.waitForIdle()
        picture("gallery-nothing-$size")
        rule.onNodeWithContentDescription("Album: A very long name of an album").assertDoesNotExist()
        rule.onNodeWithText("Allow access").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(2, asked)
    }

    @Test fun photosAreGroupedByDay() {
        val zone = java.time.ZoneId.of("Asia/Kolkata")
        fun at(text: String) = java.time.LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
        val times = listOf(at("2027-02-02T09:00:00"), null, at("2027-02-02T00:01:00"), at("2027-02-01T23:59:00"), at("2027-01-03T12:00:00"), at("2026-01-03T12:00:00"))
        val days = com.xlab.camera.ui.daysOf(times, at("2027-02-02T10:00:00"), zone) { it }
        assertEquals(listOf("Today" to listOf(0, 1, 2), "Yesterday" to listOf(3), "3 January" to listOf(4), "3 January 2026" to listOf(5)), days.map { d -> d.title to d.photos.map { it.index } })
        assertEquals(listOf(""), com.xlab.camera.ui.daysOf(listOf(null, null), 0, zone) { it }.map { it.title })
    }

    @Test fun deletingSaysWhatStays() {
        assertTrue("original" in com.xlab.camera.ui.deletes(foreign = false, one = true))
        for (one in listOf(true, false)) com.xlab.camera.ui.deletes(foreign = true, one = one).let { assertTrue(it, "stays" in it && "original" !in it) }
        for (edited in listOf(true, false)) for (foreign in listOf(true, false)) assertEquals(edited, "in the editor" in com.xlab.camera.ui.deletes(foreign, one = true, edited))
    }

    /** Behind the three dots, for the tool that is open. */
    private fun reset() {
        rule.onNodeWithContentDescription("More").performClick()
        rule.onNodeWithText("Reset").performClick()
        rule.waitForIdle()
    }
}
