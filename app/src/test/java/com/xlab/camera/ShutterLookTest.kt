package com.xlab.camera

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.ui.CameraModel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** The colors a photo is made with follow the choice on the screen, however fast the shutter is pressed. */
@RunWith(RobolectricTestRunner::class)
class ShutterLookTest {
    private fun CameraModel.lookFor(mode: String): String {
        val answer = MainScope().async { bakedFor(mode).look.id }
        val end = System.currentTimeMillis() + 10_000
        while (!answer.isCompleted && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        return answer.getCompleted()
    }

    @Test fun aPhotoRightAfterSwitchingWaitsForTheColorsOfThatChoice() {
        val model = CameraModel(ApplicationProvider.getApplicationContext<App>())
        assertEquals("normal", model.lookFor("photo"))
        for (kind in listOf("hdr", "night", "manual")) {
            model.chooseMode("photo")
            assertEquals("normal", model.lookFor("photo"))
            model.chooseMode(kind)
            // asked at once, before the new table can be ready
            assertEquals(kind, "neutral", model.lookFor(kind))
        }
    }

    @Test fun aPressStillGetsItsColorsWhenTheChoiceChangesMeanwhile() {
        val model = CameraModel(ApplicationProvider.getApplicationContext<App>())
        for ((pressed, touched) in listOf("hdr" to "photo", "night" to "raw", "photo" to "hdr")) {
            model.chooseMode(touched)
            // the shared colors now follow the other choice and stay there
            model.lookFor(touched)
            assertEquals(pressed, if (pressed == "photo") "normal" else "neutral", model.lookFor(pressed))
        }
    }

    @Test fun nothingStartsWhileAPhotoIsStillTaken() {
        val model = CameraModel(ApplicationProvider.getApplicationContext<App>())
        model.set(com.xlab.core.settings.Keys.SOUND, "false")
        model.timer.value = "3"
        val cues = mutableListOf<com.xlab.camera.ui.Cue>()
        fun press() { model.shutter({ 0 }) { cues += it }; shadowOf(Looper.getMainLooper()).idle() }
        model.busy.value = true
        press()
        assertEquals(0 to 0, model.countdown.value to cues.size)
        model.busy.value = false
        press()
        assertEquals(3 to 1, model.countdown.value to cues.size)
        // and a second press takes it back
        press()
        assertEquals(0, model.countdown.value)
    }
}
