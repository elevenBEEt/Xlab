package com.xlab.camera

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.camera.CameraController
import com.xlab.camera.camera.CameraState
import com.xlab.camera.camera.Recipe
import com.xlab.camera.camera.Shooter
import com.xlab.camera.camera.firstAccepted
import com.xlab.camera.camera.jpegToPacked
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import java.io.ByteArrayOutputStream
import java.time.Duration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadows.StreamConfigurationMapBuilder

/** A camera gets as much as it can take, and what it refuses costs no more than that. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@Config(shadows = [ShootingSession::class, PickyCamera::class, GreyImage::class])
class CameraStreamsTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val small = Size(640, 480)
    private val frameBytes = 640L * 480 * 2

    @Before fun aFreshCamera() {
        PickyCamera.forget()
        ShootingSession.forget()
        shadowOf(app as Application).grantPermissions(Manifest.permission.CAMERA)
    }

    private fun comes(what: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (what()) return true
            Thread.sleep(5)
        }
        return false
    }

    private fun opened(formats: List<Int> = listOf(ImageFormat.YUV_420_888, ImageFormat.RAW_SENSOR, ImageFormat.JPEG), rawStreams: Int? = null): CameraController {
        val told = ShadowCameraCharacteristics.newCameraCharacteristics()
        val sizes = StreamConfigurationMapBuilder.newBuilder().addOutputSize(small)
        // inside Android a JPEG is only a blob
        formats.forEach { sizes.addOutputSize(if (it == ImageFormat.JPEG) 0x21 else it, small) }
        shadowOf(told).set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, sizes.build())
        shadowOf(told).set(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE, Range(50, 3200))
        if (rawStreams != null) shadowOf(told).set(CameraCharacteristics.REQUEST_MAX_NUM_OUTPUT_RAW, rawStreams)
        val manager = app.getSystemService(CameraManager::class.java)
        if ("0" in manager.cameraIdList) shadowOf(manager).removeCamera("0")
        shadowOf(manager).addCamera("0", told)
        return CameraController(app).also { camera ->
            camera.open(Surface(SurfaceTexture(0)))
            assertTrue(comes { camera.state.value != CameraState.Opening })
        }
    }

    private fun CameraController.take(settings: Settings = Settings(), how: suspend Shooter.(Recipe) -> Unit) {
        Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        assertTrue(comes { lastResult != null })
        val photo = CoroutineScope(Dispatchers.Main).async { Shooter(app, this@take).how(Recipe(Look("normal", "Normal"), CubeLut.identity(2), settings, 0)) }
        assertTrue(comes { photo.isCompleted })
        photo.getCompleted()
        assertTrue(comes { app.pending.value == 0 })
        assertEquals(null, app.saveError.value)
    }

    @Test fun everythingIsAskedForFirst() {
        val camera = opened()
        assertEquals(listOf(CameraState.Ready, true), listOf(camera.state.value, camera.hasRaw.value))
        assertEquals(listOf(3), PickyCamera.outputs)
    }

    @Test fun everyKindOfRefusalGoesOnWithoutRaw() {
        for (no in listOf(null, CameraAccessException(CameraAccessException.CAMERA_ERROR), IllegalArgumentException("size"), IllegalStateException("busy"))) {
            PickyCamera.forget()
            PickyCamera.refusals += no
            val camera = opened()
            assertEquals("$no", listOf(CameraState.Ready, false), listOf(camera.state.value, camera.hasRaw.value))
            assertEquals("$no", listOf(3, 2), PickyCamera.outputs)
        }
    }

    @Test fun theLastChanceIsAJpegAndItStillMakesAPhoto() {
        PickyCamera.refusals += listOf(IllegalArgumentException("no"), IllegalArgumentException("no"))
        val camera = opened()
        assertEquals(listOf(CameraState.Ready, false), listOf(camera.state.value, camera.hasRaw.value))
        assertEquals(listOf(3, 2, 2), PickyCamera.outputs)
        camera.take { photo(it) }
        assertTrue(app.lastPhoto.value != null)
    }

    @Test fun whatWasRefusedOnceIsNotAskedForAfterATool() {
        PickyCamera.refusals += IllegalArgumentException("no")
        val camera = opened()
        val tool = CoroutineScope(Dispatchers.Main).async { runCatching { camera.withOutputs(emptyList()) { _, _ -> } } }
        assertTrue(comes { tool.isCompleted })
        // with RAW, without, the tool with the live picture alone, and without RAW again
        assertEquals(listOf(3, 2, 1, 2), PickyCamera.outputs)
        assertEquals(CameraState.Ready, camera.state.value)
    }

    @Test fun aRefusalAfterAToolStillGoesOnWithoutRaw() {
        val camera = opened()
        val tool = CoroutineScope(Dispatchers.Main).async { runCatching { camera.withOutputs(emptyList()) { _, _ -> } } }
        assertTrue(comes { PickyCamera.outputs.size == 2 })
        PickyCamera.refusals += IllegalStateException("busy")
        assertTrue(comes { tool.isCompleted })
        assertEquals(listOf(3, 1, 3, 2), PickyCamera.outputs)
        assertEquals(listOf(CameraState.Ready, false), listOf(camera.state.value, camera.hasRaw.value))
    }

    @Test fun aCameraThatOnlyGivesJpegsOpens() = assertEquals(CameraState.Ready, opened(listOf(ImageFormat.JPEG)).state.value)

    @Test fun whenNothingWorksTheFirstReasonIsTold() {
        PickyCamera.refusals += listOf("one", "two", "three").map(::IllegalStateException)
        assertEquals(CameraState.Error("one"), opened().state.value)
    }

    @Test fun aCameraWithoutRoomForARawStreamIsNotAskedForOne() {
        assertEquals(false, opened(rawStreams = 0).hasRaw.value)
        assertEquals(listOf(2), PickyCamera.outputs)
    }

    private fun memory(frames: Int) = shadowOf(app.getSystemService(ActivityManager::class.java))
        .setMemoryInfo(ActivityManager.MemoryInfo().apply { totalMem = frameBytes * frames * 10 })

    @Test fun nightTakesNoMoreFramesThanThereIsRoomFor() {
        memory(frames = 7)
        opened().take { night(it) }
        assertEquals(7, ShootingSession.bursts.last())
    }

    @Test fun hdrTakesNoMoreFramesThanThereIsRoomFor() {
        memory(frames = 6)
        opened().take(Settings().with(Keys.HDR_FRAMES, "8")) { hdr(it) }
        assertEquals(6, ShootingSession.bursts.last())
    }

    @Test fun withRoomNightTakesAllItsFrames() {
        opened().take { night(it) }
        assertTrue("${ShootingSession.bursts}", ShootingSession.bursts.last() >= 10)
    }

    @Test fun withoutMemoryForRawTheCameraStillOpens() {
        memory(frames = 3)
        val camera = opened()
        assertEquals(listOf(CameraState.Ready, false), listOf(camera.state.value, camera.hasRaw.value))
    }

    @Test fun whoeverStopsWaitingIsNotAskedAgain() {
        var asked = 0
        assertThrows(CancellationException::class.java) {
            runBlocking { firstAccepted(listOf(1, 2)) { asked++; throw CancellationException("gone") } }
        }
        assertEquals(1, asked)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun aJpegKeepsItsColors() {
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xffc08040.toInt()) }
        val picture = jpegToPacked(ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray())
        assertEquals(64 to 48, picture.width to picture.height)
        listOf(0xc0, 0x80, 0x40).zip(picture.rgb(32, 24).toList()).forEach { (want, got) -> assertEquals(want / 255f, got, 0.02f) }
    }
}
