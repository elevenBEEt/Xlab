package com.xlab.camera

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.ui.CameraActions
import com.xlab.camera.ui.CameraScreen
import com.xlab.camera.ui.CameraUi
import com.xlab.camera.ui.LookActions
import com.xlab.camera.ui.LookScreen
import com.xlab.camera.ui.PhotoActions
import com.xlab.camera.ui.PhotoScreen
import com.xlab.camera.ui.SettingsActions
import com.xlab.camera.ui.SettingsScreen
import com.xlab.camera.ui.XlabTheme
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

    private fun show(name: String, content: @Composable () -> Unit) {
        rule.setContent { XlabTheme { Surface(Modifier.fillMaxSize()) { Box(Modifier.padding(top = 38.dp, bottom = 16.dp)) { content() } } } }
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
            CameraScreen(CameraUi(Settings().with(Keys.GRID, "true"), app.looks.looks.value, look, tilt = 0f), CameraActions(shutter = { shots++ }, look = { look = it }), scene)
        }
        rule.onNodeWithContentDescription("Take photo").assertIsDisplayed().performClick()
        assertEquals(1, shots)
        rule.onNodeWithText("Fuji Velvia").performClick()
        assertEquals("velvia", look)
        rule.onNodeWithText("Night").assertIsDisplayed()
        rule.onNodeWithText("Settings").assertIsDisplayed()
    }

    @Test fun nightWhileBusyInWideShape() {
        val s = Settings().with(Keys.ASPECT, "16:9").with(Keys.HAND, "right")
        show("camera-night") { CameraScreen(CameraUi(s, app.looks.looks.value, "leica", mode = "night", busy = true, saving = 1, tilt = 4f), CameraActions(), scene) }
        rule.onNodeWithText("Hold still").assertIsDisplayed()
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun nightWaitsForEarlierPhotosButPhotoDoesNot() {
        var mode by mutableStateOf("photo")
        show("camera-saving") { CameraScreen(CameraUi(Settings(), app.looks.looks.value, "neutral", mode = mode, saving = 1), CameraActions(), scene) }
        rule.onNodeWithContentDescription("Take photo").assertIsEnabled()
        mode = "night"
        rule.onNodeWithContentDescription("Take photo").assertIsNotEnabled()
    }

    @Test fun deniedCameraExplainsAndRetries() {
        var again = 0
        show("camera-denied") {
            CameraScreen(CameraUi(Settings(), app.looks.looks.value, "neutral", ready = false, problem = "Xlab needs the camera."), CameraActions(retry = { again++ }), scene)
        }
        rule.onNodeWithText("Try again").performClick()
        assertEquals(1, again)
    }

    @Test fun settingsSearchFindsAndChanges() {
        var s by mutableStateOf(Settings())
        show("settings") { SettingsScreen(s, app.looks.looks.value, SettingsActions(set = { k, v -> s = s.with(k, v) })) }
        rule.onNodeWithText("Processing").performClick()
        rule.waitForIdle()
        picture("settings-processing")
        rule.onNodeWithContentDescription("Search settings").performTextInput("thirds")
        rule.onNodeWithText("Grid").performClick()
        assertEquals(true, s.on(Keys.GRID))
    }

    @Test fun lookEditor() {
        val look = app.looks.looks.value.first { it.id == "gold" }
        show("look") { LookScreen(look, null, true, false, false, false, LookActions()) }
        rule.onNodeWithText("Contrast").assertIsDisplayed()
    }

    @Test fun photosEmpty() {
        show("photos-empty") { PhotoScreen(null, 0, 0, app.looks.looks.value, "neutral", null, false, false, PhotoActions()) }
        rule.onNodeWithText("Open the gallery").assertIsDisplayed()
    }

    @Test fun photosWithAPicture() {
        val b = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF7A8C5A.toInt()) }
        show("photos") { PhotoScreen(b, 0, 3, app.looks.looks.value, "gold", "Saved a copy with Kodak Gold", false, true, PhotoActions()) }
        rule.onNodeWithText("Save a copy").assertIsDisplayed()
    }
}
