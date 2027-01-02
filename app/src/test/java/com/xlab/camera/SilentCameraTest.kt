package com.xlab.camera

import android.Manifest
import android.app.Application
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.StreamConfigurationMap
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.camera.CameraController
import com.xlab.camera.camera.CameraState
import com.xlab.camera.render.LookPreview
import com.xlab.camera.ui.CameraModel
import com.xlab.core.camera.AimEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.StreamConfigurationMapBuilder

/** A camera that leaves out what every camera should tell costs a message, never the app. */
@RunWith(RobolectricTestRunner::class)
class SilentCameraTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val live = Size(1440, 1080)

    @Before fun allowed() = shadowOf(app as Application).grantPermissions(Manifest.permission.CAMERA)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** What is on the screen once a camera that lists [sizes] was opened. */
    private fun openedWith(sizes: StreamConfigurationMap?): CameraState {
        val told = ShadowCameraCharacteristics.newCameraCharacteristics()
        if (sizes != null) shadowOf(told).set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, sizes)
        shadowOf(app.getSystemService(CameraManager::class.java)).addCamera("0", told)
        val camera = CameraController(app)
        camera.open(Surface(SurfaceTexture(0)))
        val end = System.currentTimeMillis() + 5_000
        while (camera.state.value == CameraState.Opening && System.currentTimeMillis() < end) {
            idle()
            Thread.sleep(5)
        }
        return camera.state.value
    }

    private fun sizes() = StreamConfigurationMapBuilder.newBuilder()

    @Test fun withoutAnySizesItSaysSo() = assertEquals(CameraState.Error("The camera lists no sizes"), openedWith(null))

    @Test fun withoutPicturesToReadItSaysSo() =
        assertEquals(CameraState.Error("The camera gives no pictures that Xlab can read"), openedWith(sizes().addOutputSize(live).build()))

    @Test fun withoutSensorFilesItStillOpens() =
        assertEquals(CameraState.Ready, openedWith(sizes().addOutputSize(live).addOutputSize(ImageFormat.YUV_420_888, live).build()))

    // without a surface the camera is never opened, and nobody would be told what is wrong
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Config(shadows = [QuietShaders::class])
    @Test fun theLivePictureIsMadeWithoutKnowingItsSize() {
        var shown: Surface? = null
        LookPreview(app, { error("The camera lists no sizes") }, { shown = it }, { _, _ -> }).onSurfaceCreated(null, null)
        idle()
        assertNotNull(shown)
    }

    @Test fun aHandOnTheScreenIsFineWithoutACamera() {
        val model = CameraModel(app)
        model.setZoom(2f)
        model.aim(AimEvent.Tap(0.5f, 0.5f))
        model.aim(AimEvent.Hold(0.5f, 0.5f))
        idle()
        assertEquals(1f, model.zoom.value)
    }
}
