package com.xlab.camera

import android.Manifest
import android.app.Application
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.opengl.GLES20
import android.os.Looper
import android.util.Size
import android.view.Surface
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.camera.CameraController
import com.xlab.camera.camera.CameraState
import com.xlab.camera.render.LookPreview
import com.xlab.camera.ui.CameraModel
import java.time.Duration
import java.util.concurrent.CountDownLatch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.ShadowGLES20
import org.robolectric.shadows.StreamConfigurationMapBuilder

/** Without it the log of a shader is null, which it never is on a phone. */
@Implements(GLES20::class)
class QuietShaders : ShadowGLES20() {
    companion object {
        @JvmStatic @Implementation fun glGetShaderInfoLog(@Suppress("UNUSED_PARAMETER") shader: Int) = ""
    }
}

/** What the camera used is given back when Android says the camera is closed: not before, and not some time later. */
@RunWith(RobolectricTestRunner::class)
class TeardownTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val gate = CountDownLatch(1)

    @Before fun aPhoneWithACamera() {
        shadowOf(app as Application).grantPermissions(Manifest.permission.CAMERA)
        val map = StreamConfigurationMapBuilder.newBuilder()
            .addOutputSize(Size(1440, 1080))
            .addOutputSize(ImageFormat.YUV_420_888, Size(640, 480))
            .build()
        val told = ShadowCameraCharacteristics.newCameraCharacteristics()
        shadowOf(told).set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, map)
        shadowOf(told).set(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE, Rect(0, 0, 4000, 3000))
        shadowOf(app.getSystemService(CameraManager::class.java)).addCamera("0", told)
    }

    @After fun letTheCameraThreadGoOn() = gate.countDown()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun comes(what: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            idle()
            if (what()) return true
            Thread.sleep(5)
        }
        return false
    }

    /** Long enough for the camera thread and the main thread to do what they can. */
    private fun settle() = repeat(20) { idle(); Thread.sleep(5) }

    private fun surface() = Surface(SurfaceTexture(0))

    private fun CameraController.opened(surface: Surface) = apply {
        open(surface)
        assertTrue("still ${state.value}", comes { state.value == CameraState.Ready })
    }

    /** From here on the camera says nothing, also not that it is closed, until [gate] opens. */
    private fun CameraController.keptWaiting() = apply { handler.post { gate.await() } }

    @Test fun theThreadEndsOnceTheCameraIsClosed() {
        val camera = CameraController(app).opened(surface()).keptWaiting()
        camera.shutDown()
        settle()
        assertTrue("the thread ended before the camera was closed", camera.handler.post {})
        gate.countDown()
        assertTrue("the thread goes on", comes { !camera.handler.looper.thread.isAlive })
    }

    @Test fun aTapWhileTheCameraOpensCounts() {
        val camera = CameraController(app).keptWaiting()
        camera.open(surface())
        settle()
        assertEquals(CameraState.Opening, camera.state.value)
        camera.focus(0.3f to 0.3f)
        gate.countDown()
        assertTrue(comes { camera.state.value == CameraState.Ready })
        assertNotNull("the tap was forgotten", camera.spot)
    }

    @Test fun theThreadEndsWithoutACameraToo() {
        val camera = CameraController(app)
        camera.shutDown()
        assertTrue(comes { !camera.handler.looper.thread.isAlive })
    }

    @Test fun nothingOpensAfterTheEnd() {
        val camera = CameraController(app).opened(surface())
        camera.shutDown()
        assertTrue(comes { !camera.handler.looper.thread.isAlive })
        val before = camera.state.value
        camera.open(surface())
        settle()
        assertEquals(before, camera.state.value)
    }

    @Test fun leavingTheAppForGoodEndsTheThread() {
        val store = ViewModelStore()
        val model = ViewModelProvider(store, ViewModelProvider.AndroidViewModelFactory.getInstance(app))[CameraModel::class.java]
        val thread = model.camera.handler.looper.thread
        store.clear()
        assertTrue(comes { !thread.isAlive })
    }

    @Test fun aSurfaceIsLetGoOnceTheCameraIsClosed() {
        val surface = surface()
        val camera = CameraController(app).opened(surface).keptWaiting()
        var free = false
        camera.letGo(surface) { free = true }
        camera.close()
        settle()
        assertFalse("the camera still has it", free)
        gate.countDown()
        assertTrue(comes { free })
    }

    @Test fun aSurfaceIsNotLetGoWhileTheCameraOpensWithIt() {
        val surface = surface()
        val camera = CameraController(app).keptWaiting()
        var free = false
        // the second has to wait for the first
        camera.open(surface())
        camera.open(surface)
        camera.letGo(surface) { free = true }
        camera.close()
        settle()
        assertFalse("the camera is about to get it", free)
        gate.countDown()
        assertTrue(comes { free })
    }

    @Test fun anOldSurfaceDoesNotWaitForTheCameraOfANewOne() {
        val old = surface()
        val camera = CameraController(app).opened(old).opened(surface())
        var free = false
        camera.letGo(old) { free = true }
        assertTrue(comes { free })
        assertEquals(CameraState.Ready, camera.state.value)
    }

    @Test fun aSurfaceCanStillBeLetGoAfterTheEnd() {
        val surface = surface()
        val camera = CameraController(app).opened(surface)
        camera.shutDown()
        assertTrue(comes { !camera.handler.looper.thread.isAlive })
        var free = false
        camera.letGo(surface) { free = true }
        assertTrue(comes { free })
    }

    @Test fun aCameraThatCannotBeOpenedHoldsNothing() {
        val surface = surface()
        shadowOf(app.getSystemService(CameraManager::class.java)).removeCamera("0")
        val camera = CameraController(app)
        camera.open(surface)
        assertTrue(comes { camera.state.value is CameraState.Error })
        var free = false
        camera.letGo(surface) { free = true }
        assertTrue(comes { free })
    }

    // only the simpler graphics remember whether a surface was released
    @GraphicsMode(GraphicsMode.Mode.LEGACY)
    @Config(shadows = [QuietShaders::class])
    @Test fun thePreviewIsGivenBackWhenTheCameraSaysSo() {
        var shown: Surface? = null
        var asked: Surface? = null
        var closed = {}
        val preview = LookPreview(app, { Size(1440, 1080) }, { shown = it }, { s, then -> asked = s; closed = then })
        preview.onSurfaceCreated(null, null)
        idle()
        val surface = checkNotNull(shown)
        preview.release()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(null, shown)
        assertEquals(surface, asked)
        assertTrue("given back while the camera has it", surface.isValid)
        closed()
        assertFalse(surface.isValid)
    }
}
