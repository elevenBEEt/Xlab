package com.xlab.camera

import android.Manifest
import android.app.Application
import android.content.ContentUris
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.util.SizeF
import android.view.Surface
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.camera.CameraController
import com.xlab.camera.camera.CameraDeviceCatalog
import com.xlab.camera.camera.CameraState
import com.xlab.camera.camera.Recipe
import com.xlab.camera.camera.Shooter
import com.xlab.camera.camera.buildDeviceReport
import com.xlab.camera.ui.CameraModel
import com.xlab.core.camera.LensKind
import com.xlab.core.camera.Manual
import com.xlab.core.camera.Side
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.settings.Settings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/** Xlab asks the phone which cameras it has, and can go from one to another. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CameraDeviceCatalogTest {
    private val app = ApplicationProvider.getApplicationContext<App>()
    private val manager = app.getSystemService(CameraManager::class.java)
    private val back = CameraMetadata.LENS_FACING_BACK
    private val front = CameraMetadata.LENS_FACING_FRONT
    private val several = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA

    /** Hidden in Android, which reads the names of the lenses inside a camera from it. */
    @Suppress("UNCHECKED_CAST")
    private val partsKey = CameraCharacteristics::class.java.getField("LOGICAL_MULTI_CAMERA_PHYSICAL_IDS").get(null) as CameraCharacteristics.Key<ByteArray>
    private val depthOnly = intArrayOf(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT)

    @Before fun allowed() = shadowOf(app as Application).grantPermissions(Manifest.permission.CAMERA)

    private fun add(
        id: String, facing: Int, focal: Float = 5.6f, wide: Int = 1440, iso: Int = 3200, can: IntArray? = null, parts: String? = null,
        nearest: Float = 0f, white: Int = 1023,
    ) {
        val told = ShadowCameraCharacteristics.newCameraCharacteristics()
        val sizes = StreamConfigurationMapBuilder.newBuilder()
            .addOutputSize(Size(wide, wide * 3 / 4)).addOutputSize(ImageFormat.YUV_420_888, Size(640, 480))
            .addOutputSize(ImageFormat.RAW_SENSOR, Size(640, 480)).build()
        shadowOf(told).apply {
            set(CameraCharacteristics.LENS_FACING, facing)
            set(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS, floatArrayOf(focal))
            set(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE, SizeF(8f, 6f))
            set(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE, Range(50, iso))
            set(CameraCharacteristics.SENSOR_ORIENTATION, if (facing == front) 270 else 90)
            set(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP, sizes)
            set(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES, intArrayOf(CameraMetadata.CONTROL_AF_MODE_OFF))
            set(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE, nearest)
            set(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL, white)
            parts?.let { set(partsKey, it.toByteArray()) }
            can?.let { set(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES, it) }
        }
        shadowOf(manager).addCamera(id, told)
    }

    private fun usual() = CameraDeviceCatalog(manager).usual.id

    /** The camera that is really open, as nothing in the app asks for it. */
    private val CameraController.opened: String?
        get() = CameraController::class.java.getDeclaredField("device").apply { isAccessible = true }.get(this)?.let { (it as CameraDevice).id }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** [step] is how many milliseconds go by on the clock of the app each time. */
    private fun comes(step: Long = 0, what: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(step))
            if (what()) return true
            Thread.sleep(5)
        }
        return false
    }

    @Test fun theFirstCameraAtTheBackIsTheUsualOneWhateverItsName() {
        add("3", front)
        add("7", back)
        add("8", back)
        assertEquals("7", usual())
    }

    @Test fun withoutOneAtTheBackTheFrontIsUsed() {
        add("4", CameraMetadata.LENS_FACING_EXTERNAL)
        add("5", front)
        assertEquals("5", usual())
    }

    @Test fun aCameraThatOnlyMeasuresDepthIsNoCamera() {
        add("0", back, can = depthOnly)
        add("2", back)
        assertEquals("2", usual())
        assertEquals(listOf("2"), CameraDeviceCatalog(manager).lenses().map { it.id })
    }

    @Test fun aPhoneWithoutACameraSaysSoAndIsAskedAgain() {
        val catalog = CameraDeviceCatalog(manager)
        assertThrows(IllegalStateException::class.java) { catalog.usual }
        add("1", back)
        assertEquals("1", catalog.usual.id)
    }

    @Test fun everyLensIsListedWithWhatItIs() {
        add("0", back)
        add("1", front)
        add("2", back, focal = 3f)
        val lenses = CameraDeviceCatalog(manager).lenses()
        assertEquals(listOf(LensKind.MAIN, LensKind.MAIN, LensKind.ULTRA_WIDE), lenses.map { it.kind })
        assertEquals(listOf(Side.BACK, Side.FRONT, Side.BACK), lenses.map { it.side })
        val report = buildDeviceReport(CameraDeviceCatalog(manager).usual.characteristics, lenses)
        assertTrue(report, "Camera 2: back, ultra-wide, as 13 mm on film" in report)
    }

    @Test fun theLensesInsideOneCameraAreListedWithIt() {
        add("0", back, can = intArrayOf(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE, several), parts = "20\u000021\u0000")
        add("20", back)
        add("21", back, focal = 3f)
        val first = CameraDeviceCatalog(manager).lenses().first()
        assertEquals(listOf("20" to LensKind.MAIN, "21" to LensKind.ULTRA_WIDE), first.parts.map { it.id to it.kind })
    }

    @Test fun afterSwitchingEverythingIsReadFromTheOtherCamera() {
        add("0", back)
        add("1", front, wide = 1280, iso = 1600)
        val camera = CameraController(app)
        assertEquals(listOf(Size(1440, 1080), 3200, 90), camera.lens.run { listOf(previewSize, limits.maxIso, uprightRotation(0)) })
        camera.choose(checkNotNull(camera.catalog.find("1")))
        idle()
        assertEquals("1", camera.lens.id)
        assertEquals(listOf(Size(1280, 960), 1600, 270), camera.lens.run { listOf(previewSize, limits.maxIso, uprightRotation(0)) })
        camera.choose(camera.catalog.usual)
        idle()
        assertEquals(3200, camera.lens.limits.maxIso)
    }

    @Test fun aTapOnTheMirroredPictureOfTheFrontMeansTheOtherSide() {
        add("0", back)
        add("1", front)
        val catalog = CameraDeviceCatalog(manager)
        assertEquals(0.3f to 0.8f, catalog.find("0")?.onSensor(0.2f, 0.3f))
        // without the mirror it would be 0.7 to 0.2
        assertEquals(0.7f to 0.8f, catalog.find("1")?.onSensor(0.2f, 0.3f))
    }

    @Test fun theChosenCameraIsTheOneThatOpens() {
        add("0", back)
        add("1", front)
        val camera = CameraController(app)
        camera.open(Surface(SurfaceTexture(0)))
        assertTrue(comes { camera.state.value == CameraState.Ready })
        assertEquals("0", camera.opened)
        camera.choose(checkNotNull(camera.catalog.find("1")))
        idle()
        assertEquals("the old one is closed until there is a surface for the new one", null, camera.opened)
        assertEquals(CameraState.Opening, camera.state.value)
        camera.open(Surface(SurfaceTexture(0)))
        assertTrue(comes { camera.state.value == CameraState.Ready })
        assertEquals("1", camera.opened)
    }

    @Test fun whatWasSetForOneLensDoesNotGoToTheNext() {
        add("0", back)
        add("1", front)
        val model = CameraModel(app)
        model.zoom.value = 2f
        model.manual.value = Manual(iso = 3200)
        model.chooseLens("1")
        idle()
        assertEquals("1", model.camera.lens.id)
        assertEquals(1f, model.zoom.value)
        assertEquals(Manual(), model.manual.value)
    }

    @Test fun nobodySwitchesInTheMiddleOfAPhoto() {
        add("0", back)
        add("1", front)
        val model = CameraModel(app)
        model.busy.value = true
        model.chooseLens("1")
        idle()
        assertNotEquals("1", model.camera.lens.id)
    }

    @Test fun aCameraInUseOrNotThereChangesNothing() {
        add("0", back)
        val model = CameraModel(app)
        model.camera.open(Surface(SurfaceTexture(0)))
        assertTrue(comes { model.camera.state.value == CameraState.Ready })
        for (id in listOf("0", "6")) {
            model.zoom.value = 2f
            model.manual.value = Manual(iso = 3200)
            model.chooseLens(id)
            idle()
            assertEquals(id, listOf("0", CameraState.Ready), model.camera.run { listOf(opened, state.value) })
            assertEquals(id, listOf(2f, Manual(iso = 3200)), listOf(model.zoom.value, model.manual.value))
        }
    }

    private fun CameraController.start() {
        open(Surface(SurfaceTexture(0)))
        assertTrue(comes { state.value == CameraState.Ready && lastResult != null })
    }

    /** Whether the camera tried to look far away, in the dark with the lens close by. */
    private fun CameraController.looksFar(): Boolean {
        val answer = CoroutineScope(Dispatchers.Main).async { lookFar(1e15, null) }
        assertTrue(comes(step = 50) { answer.isCompleted })
        return answer.getCompleted() != null
    }

    @Test @Config(shadows = [ShootingSession::class])
    fun whetherALensCanMoveIsAskedOfEachCamera() {
        add("0", back, nearest = 0f)
        add("1", front, nearest = 10f)
        val camera = CameraController(app)
        camera.start()
        assertFalse(camera.looksFar())
        camera.choose(checkNotNull(camera.catalog.find("1")))
        idle()
        camera.start()
        assertTrue(camera.looksFar())
    }

    @Test @Config(shadows = [ShootingSession::class, GreyImage::class]) @GraphicsMode(GraphicsMode.Mode.LEGACY)
    fun aPhotoInTheQueueKeepsTheNumbersOfItsOwnCamera() {
        add("0", back, white = 1000)
        add("1", front, white = 4000)
        val media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        val camera = CameraController(app)
        camera.start()
        val gate = CountDownLatch(1)
        app.enqueue { gate.await() }
        val recipe = Recipe(Look("normal", "Normal"), CubeLut.identity(2), Settings(), 0)
        val photo = CoroutineScope(Dispatchers.Main).async { Shooter(app, camera).raw(recipe) }
        assertTrue(comes { photo.isCompleted })
        photo.getCompleted()
        camera.choose(checkNotNull(camera.catalog.find("1")))
        idle()
        assertEquals("1", camera.lens.id)
        gate.countDown()
        assertTrue(comes { app.pending.value == 0 })
        assertEquals(null, app.saveError.value)
        assertEquals(1000, whiteIn(media.dng()))
    }

    private fun FakeMedia.dng(): ByteArray {
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val id = query(uri, arrayOf("_id"), "_display_name LIKE '%.dng'", null, null)!!.use { it.moveToFirst(); it.getLong(0) }
        return app.contentResolver.openInputStream(ContentUris.withAppendedId(uri, id))!!.use { it.readBytes() }
    }

    /** The brightest value a sensor file says its sensor can tell, entry 50717: one number of four bytes. */
    private fun whiteIn(dng: ByteArray): Int {
        val all = ByteBuffer.wrap(dng).order(ByteOrder.LITTLE_ENDIAN)
        val at = (0..dng.size - 12 step 2).first { all.getShort(it) == 50717.toShort() && all.getShort(it + 2) == 4.toShort() && all.getInt(it + 4) == 1 }
        return all.getInt(at + 8)
    }
}
