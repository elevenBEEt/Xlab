package com.xlab.camera

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.Photo
import com.xlab.camera.ui.CameraActions
import com.xlab.camera.ui.CameraScreen
import com.xlab.camera.ui.CameraUi
import com.xlab.camera.ui.ChangeFilm
import com.xlab.camera.ui.FilmActions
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
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.io.File
import org.junit.Assert.assertEquals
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
        rule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test fun nightWhileBusyInWideShape() {
        val s = Settings().with(Keys.ASPECT, "16:9").with(Keys.HAND, "right")
        show("camera-night") { CameraScreen(CameraUi(s, looks, "leica", mode = "night", busy = true, saving = 1, tilt = { 4f }), CameraActions(), scene) }
        rule.onNodeWithText("Hold still").assertIsDisplayed()
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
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
        rule.onNodeWithText("Processing").performClick()
        rule.waitForIdle()
        picture("settings-processing")
        rule.onNodeWithContentDescription("Search settings").performTextInput("thirds")
        rule.onNodeWithText("Grid").performClick()
        assertEquals(true, s.on(Keys.GRID))
    }

    @Test fun lookEditor() {
        val look = looks.first { it.id == "gold" }
        show("look") { LookScreen(look, null, true, false, false, false, LookActions()) }
        rule.onNodeWithText("Contrast").assertIsDisplayed()
    }

    private fun samples() = app.samplePicture().let { p -> looks.associate { it.id to lookSample(p, bakeLook(it, Correction(), app.looks.table(it), 17)) } }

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
                CameraUi(Settings(), shown, "classic-chrome", samples = samples, tuning = tuning, focusPoint = 0.5f to 0.4f),
                CameraActions(tune = { tuning = !tuning }, changeLook = { l -> shown = shown.map { if (it.id == l.id) l else it } }), scene,
            )
        }
        rule.onNodeWithText("Edit film").performClick()
        rule.waitForIdle()
        picture("camera-tuning")
        rule.onNodeWithText("Fuji Classic Chrome").assertIsDisplayed()
        rule.onNodeWithContentDescription("Grain amount").performSemanticsAction(SemanticsActions.SetProgress) { it(0.8f) }
        assertEquals(0.8f, shown.first { it.id == "classic-chrome" }.grain, 0.01f)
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

    @Test fun viewerSwipesAndAsksBeforeDeleting() {
        var deleted: Photo? = null
        show("photo") { PhotoViewer(album, 0, 0, source, ViewerActions(delete = { deleted = it })) }
        rule.onNodeWithText("Change film").assertIsEnabled()
        rule.waitUntil(5_000) { rule.onAllNodesWithContentDescription("Photo 1 of 8").fetchSemanticsNodes().isNotEmpty() }
        picture("photo")
        rule.onNodeWithText("HDR · Fuji Velvia").assertIsDisplayed()
        rule.onNodeWithContentDescription("Photo 1 of 8").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Change film").assertIsNotEnabled()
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
        rule.onNodeWithText("Change film").assertIsEnabled()
    }

    @Test fun changeFilm() {
        var look by mutableStateOf("gold")
        val samples = samples()
        show("change-film") { ChangeFilm(tone(3), looks, look, samples, null, false, FilmActions(look = { look = it })) }
        rule.onNodeWithText("Kodak Gold").assertIsDisplayed()
        rule.onNodeWithText("Portra").performClick()
        rule.onNodeWithText("Kodak Portra").assertIsDisplayed()
    }
}
