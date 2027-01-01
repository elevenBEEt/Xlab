package com.xlab.camera

import android.graphics.Bitmap
import android.hardware.camera2.CaptureResult
import androidx.test.core.app.ApplicationProvider
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.camera.testInfo
import com.xlab.camera.save.EditStore
import com.xlab.camera.save.LookStore
import com.xlab.camera.save.PatternStore
import com.xlab.camera.save.SettingsStore
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.forExif
import com.xlab.camera.save.renderBitmap
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.night.SensorPattern
import com.xlab.core.raw.Cfa
import com.xlab.core.raw.PackedImage
import com.xlab.core.raw.RawMeta
import com.xlab.core.raw.ShadingMap
import com.xlab.core.render.Frame
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowCaptureResult

@RunWith(RobolectricTestRunner::class)
class StoresTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    @Test fun settingsAreStillThereAfterARestart() {
        SettingsStore(app).set(Keys.GRID, "true")
        assertTrue(SettingsStore(app).settings.value.on(Keys.GRID))
    }

    @Test fun turningOffKeepLampsAtNightIsStillThereAfterARestart() {
        assertTrue(SettingsStore(app).settings.value.on(Keys.NIGHT_LAMP))
        SettingsStore(app).set(Keys.NIGHT_LAMP, "false")
        assertFalse(SettingsStore(app).settings.value.on(Keys.NIGHT_LAMP))
        SettingsStore(app).set(Keys.NIGHT_LAMP, "true")
        assertTrue(SettingsStore(app).settings.value.on(Keys.NIGHT_LAMP))
    }

    private fun photo(n: Int, name: String = "a.jpg") = com.xlab.camera.save.Photo(android.net.Uri.parse("content://photos/$n"), name, android.net.Uri.parse("content://originals/$n"), foreign = n % 2 == 1)
    private fun warm(w: Float) = com.xlab.core.edit.PhotoEdit(adjust = com.xlab.core.edit.Adjust(temperature = w))

    @Test fun editsAreStillThereAfterARestart() {
        val store = EditStore(app)
        val odd = photo(1, "two = lines\nedit=none;%.jpg")
        store.keep(odd, warm(0.5f))
        store.keep(photo(2), warm(0.1f))
        // the last one counts, however fast they come
        for (i in 1..200) store.keep(photo(2), warm(i / 200f))
        store.settle()
        val again = EditStore(app)
        assertEquals(store.edits.value, again.edits.value)
        assertEquals(odd, again.edits.value.getValue(odd.uri).photo)
        assertEquals(listOf(warm(0.5f), warm(1f)), listOf(again.of(odd.uri), again.of(photo(2).uri)))
        assertEquals(2, java.io.File(app.filesDir, "edits").list()!!.size)
        again.drop(odd.uri)
        again.settle()
        assertEquals(setOf(photo(2).uri), EditStore(app).edits.value.keys)
    }

    @Test fun onlyThePictureOfTheLastChangeIsShown() {
        fun plain(c: Int) = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }
        fun names() = java.io.File(app.filesDir, "edits").list()!!.filter { "jpg" in it }
        val store = EditStore(app)
        val uri = photo(1).uri
        fun now() = store.edits.value.getValue(uri)
        store.keep(photo(1), warm(0.1f))
        val first = now()
        store.paint(first, plain(android.graphics.Color.RED))
        // there at once, also before its file is
        store.picture(first, 400)!!.getPixel(5, 5).let { assertTrue(Integer.toHexString(it), it shr 16 and 255 > 240 && it and 255 < 15) }
        store.settle()
        store.picture(now(), 400)!!.let { assertEquals(300 to 400, it.width to it.height) }
        assertEquals(now().changed, now().drawn)
        assertEquals(now(), EditStore(app).edits.value.getValue(uri))
        // changed again: the old picture is not what it looks like
        store.keep(photo(1), warm(0.2f))
        assertEquals(null, store.picture(now(), 400))
        store.paint(now(), plain(android.graphics.Color.BLUE))
        // one that comes too late is not kept
        store.paint(first, plain(android.graphics.Color.GREEN))
        store.settle()
        val left = store.picture(now(), 400)!!.getPixel(5, 5)
        assertTrue(Integer.toHexString(left), left and 255 > 200 && left shr 8 and 255 < 50)
        assertEquals(1, names().size)
        store.drop(uri)
        store.settle()
        assertEquals(emptyList<String>(), java.io.File(app.filesDir, "edits").list()!!.toList())
    }

    /** Android can count its addresses anew, and then one leads to another photo. */
    @Test fun anEditBelongsToItsNameAndNotToAnAddress() {
        fun uri(n: Int) = android.net.Uri.parse("content://photos/$n")
        fun shot(n: Int) = "XLAB_20261225_07000${n}_000"
        fun taken(n: Int, at: Int) = com.xlab.camera.save.Photo(uri(at), "${shot(n)}_Photo_Normal.jpg", uri(at + 100))
        val store = EditStore(app)
        for (n in 1..3) store.keep(taken(n, n), warm(n / 10f))
        val import = com.xlab.camera.save.Photo(uri(50), "", uri(50), foreign = true)
        store.keep(import, warm(0.9f))
        // the first two changed places, the third is gone, and a new photo has its address
        val now = listOf(taken(1, 2), taken(2, 1), taken(4, 3))
        store.match(now, (now.associate { com.xlab.core.save.shotOf(it.name)!! to it.original!! } + (shot(3) to uri(200))))
        store.settle()
        for (s in listOf(store, EditStore(app))) {
            assertEquals(listOf(warm(0.1f), warm(0.2f), null, warm(0.9f)), listOf(s.of(uri(2)), s.of(uri(1)), s.of(uri(3)), s.of(uri(50))))
            assertEquals(4, s.edits.value.size)
            assertEquals(uri(200), s.edits.value.values.single { it.photo.name == taken(3, 3).name }.photo.original)
            assertEquals(uri(102), s.edits.value.getValue(uri(2)).photo.original)
        }
        // when the third is there again, it has its edit
        store.match(now + taken(3, 7), emptyMap())
        assertEquals(warm(0.3f), store.of(uri(7)))
        // nothing could be listed, and nothing is lost
        store.match(emptyList(), emptyMap())
        assertEquals(4, store.edits.value.size)
    }

    private fun uri(n: Int) = android.net.Uri.parse("content://media/external/images/media/$n")
    private fun photo(n: Int, time: Long, place: String) = com.xlab.camera.save.Photo(uri(n), "$time $place", uri(n), foreign = true)

    /** The edits of the store as they are, and as they are read again after the app was closed. */
    private fun EditStore.both(): List<EditStore> { settle(); return listOf(this, EditStore(app)) }

    /** Many cameras begin again with 1. */
    @Test fun anotherPhotoWithTheSameNameGetsNoEdit() {
        val store = EditStore(app)
        store.keep(photo(1, 100, "DCIM/Camera/IMG_0001.jpg"), warm(0.1f))
        store.matchGallery(listOf(photo(7, 999, "DCIM/Camera/IMG_0001.jpg")))
        for (s in store.both()) assertEquals(listOf(null, warm(0.1f)), listOf(7, 1).map { s.of(uri(it)) })
    }

    /** The phone and its card are in one list, and folders and names can be the same on both. */
    @Test fun theSameNameOnACardTakesNoEditAway() {
        val store = EditStore(app)
        val (phone, card) = photo(1, 100, "DCIM/Camera/a.jpg") to photo(2, 200, "DCIM/Camera/a.jpg")
        store.keep(phone, warm(0.1f))
        store.matchGallery(listOf(phone, card))
        for (s in store.both()) assertEquals(listOf(warm(0.1f), null), listOf(1, 2).map { s.of(uri(it)) })
        store.keep(card, warm(0.2f))
        store.matchGallery(listOf(phone, card))
        for (s in store.both()) assertEquals(listOf(warm(0.1f), warm(0.2f)), listOf(1, 2).map { s.of(uri(it)) })
    }

    @Test fun anExactCopyTakesNoEditAway() {
        val store = EditStore(app)
        val copies = listOf(1, 2).map { photo(it, 100, "DCIM/Camera/a.jpg") }
        store.keep(copies[0], warm(0.1f))
        for (order in listOf(copies, copies.reversed())) {
            store.matchGallery(order)
            assertEquals(warm(0.1f), store.of(uri(1)))
        }
        store.keep(copies[1], warm(0.2f))
        // the card is taken out, and comes back with another address
        for (there in listOf(copies.take(1), copies.drop(1), listOf(copies[0], copies[1].copy(uri = uri(3), original = uri(3))))) {
            store.matchGallery(there)
            for (s in store.both()) assertEquals(setOf(warm(0.1f), warm(0.2f)), s.edits.value.keys.map { s.of(it) }.toSet())
        }
        assertEquals(listOf(warm(0.1f), warm(0.2f)), listOf(1, 3).map { store.of(uri(it)) })
    }

    @Test fun aScreenshotCutInItsPlaceKeepsItsEdit() {
        val store = EditStore(app)
        store.keep(photo(1, 100, "Pictures/Screenshots/a.png"), warm(0.1f))
        store.matchGallery(listOf(photo(1, 200, "Pictures/Screenshots/a.png")))
        for (s in store.both()) assertEquals(warm(0.1f), s.of(uri(1)))
    }

    /** Photos taken quickly can have the same time, and a new list moves each of them by one. */
    @Test fun photosOfOneSecondKeepTheirOwnEdits() {
        val store = EditStore(app)
        for (n in 1..3) store.keep(photo(n, 100, "DCIM/Camera/a$n.jpg"), warm(n / 10f))
        store.matchGallery((1..3).map { photo(it + 1, 100, "DCIM/Camera/a$it.jpg") })
        for (s in store.both()) assertEquals(listOf(null, warm(0.1f), warm(0.2f), warm(0.3f)), (1..4).map { s.of(uri(it)) })
    }

    /** The surest goes first, whichever edit is older. */
    @Test fun theEditWithTheNameGetsThePhoto() {
        val store = EditStore(app)
        // the second of two quick photos has the address of the first, which was deleted
        store.keep(photo(1, 100, "DCIM/Camera/a1.jpg"), warm(0.1f))
        store.keep(photo(2, 100, "DCIM/Camera/a2.jpg"), warm(0.2f))
        store.matchGallery(listOf(photo(1, 100, "DCIM/Camera/a2.jpg")))
        for (s in store.both()) assertEquals(warm(0.2f) to 2, s.of(uri(1)) to s.edits.value.size)
    }

    @Test fun anEditWhoseCopyIsGoneTakesNoPhotoAway() {
        val store = EditStore(app)
        store.keep(photo(9, 100, "DCIM/Camera/a.jpg"), warm(0.9f))
        store.keep(photo(1, 100, "DCIM/Camera/a.jpg"), warm(0.1f))
        store.matchGallery(listOf(photo(1, 100, "DCIM/Camera/a.jpg")))
        for (s in store.both()) assertEquals(listOf(warm(0.1f), warm(0.9f)), listOf(1, 9).map { s.of(uri(it)) })
    }

    @Test fun aPhotoOfXlabGetsNoEditFromTheGallery() {
        val store = EditStore(app)
        store.keep(photo(1, 100, "DCIM/Camera/a.jpg"), warm(0.1f))
        store.match(listOf(com.xlab.camera.save.Photo(uri(1), "XLAB_20261225_070001_000_Photo_Normal.jpg", null)), emptyMap())
        for (s in store.both()) assertEquals(null to 1, s.of(uri(1)) to s.edits.value.size)
    }

    /** Both lists come from Android's one, so an address of one can turn up in the other. */
    @Test fun noEditChangesBetweenXlabAndTheGallery() {
        val store = EditStore(app)
        val own = com.xlab.camera.save.Photo(uri(1), "XLAB_20261225_070001_000_Photo_Normal.jpg", null)
        store.keep(own, warm(0.1f))
        store.keep(photo(2, 200, "DCIM/Camera/a.jpg"), warm(0.2f))
        val moved = own.copy(uri = uri(2))
        store.match(listOf(moved), emptyMap())
        for (s in store.both()) assertEquals(listOf(null, warm(0.1f)) to 2, listOf(1, 2).map { s.of(uri(it)) } to s.edits.value.size)
        store.matchGallery(listOf(photo(1, 200, "DCIM/Camera/a.jpg")))
        for (s in store.both()) assertEquals(listOf(warm(0.2f), warm(0.1f)), listOf(1, 2).map { s.of(uri(it)) })
        // Xlab's own is deleted by another app, and a photo from elsewhere gets its address
        store.matchGallery(listOf(photo(1, 200, "DCIM/Camera/a.jpg"), photo(2, 300, "DCIM/Camera/b.jpg")))
        for (s in store.both()) assertEquals(listOf(warm(0.2f), null) to 2, listOf(1, 2).map { s.of(uri(it)) } to s.edits.value.size)
        store.match(listOf(own.copy(uri = uri(5))), emptyMap())
        assertEquals(warm(0.1f), store.of(uri(5)))
    }

    @Test fun anEditFollowsItsPhotoInTheGallery() {
        val store = EditStore(app)
        store.keep(photo(1, 100, "DCIM/a.jpg"), warm(0.1f))
        store.keep(photo(2, 200, "DCIM/b b.jpg"), warm(0.2f))
        store.keep(photo(3, 300, "DCIM/c.jpg"), warm(0.3f))
        store.keep(photo(4, 400, "DCIM/d.jpg"), warm(0.4f))
        store.keep(photo(5), warm(0.5f))
        // the first has another address, the second another name, something else is at that of the third, and the fourth is not to be seen
        store.matchGallery(listOf(photo(11, 100, "DCIM/a.jpg"), photo(2, 200, "Pictures/new.jpg"), photo(3, 999, "DCIM/z.jpg")))
        store.match(listOf(com.xlab.camera.save.Photo(uri(44), "XLAB_20261225_070001_000_Photo_Normal.jpg", null)), emptyMap())
        store.settle()
        for (s in listOf(store, EditStore(app))) {
            assertEquals(listOf(warm(0.1f), null, warm(0.2f), null, warm(0.4f)), listOf(11, 1, 2, 3, 4).map { s.of(uri(it)) })
            assertEquals(5, s.edits.value.size)
            assertEquals(uri(11), s.edits.value.getValue(uri(11)).photo.original)
            assertEquals("200 Pictures/new.jpg", s.edits.value.getValue(uri(2)).photo.name)
        }
        store.matchGallery(listOf(photo(33, 300, "DCIM/c.jpg")))
        assertEquals(warm(0.3f), store.of(uri(33)))
        store.matchGallery(emptyList())
        assertEquals(5, store.edits.value.size)
    }

    @Test fun aBrokenEditCostsNoOther() {
        EditStore(app).run { keep(photo(1), warm(0.5f)); settle() }
        java.io.File(app.filesDir, "edits/7.edit").writeText("photo=content://photos/9\nedit=")
        java.io.File(app.filesDir, "edits/8.edit").writeText("")
        assertEquals(setOf(photo(1).uri), EditStore(app).edits.value.keys)
    }

    @Test fun anEditThatCannotBeWrittenIsSaid() {
        var said = 0
        val store = EditStore(app) { said++ }
        java.io.File(app.filesDir, "edits").deleteRecursively()
        store.keep(photo(1), warm(0.5f))
        store.settle()
        assertEquals(1, said)
        // as long as the app runs it is there all the same
        assertEquals(warm(0.5f), store.of(photo(1).uri))
    }

    @Test fun theSensorPatternIsStillThereAfterARestart() {
        assertEquals(null, PatternStore(app).get())
        val data = java.nio.ByteBuffer.allocateDirect(12).apply { put(5, -7) }
        PatternStore(app).set(SensorPattern(4, 3, data, 0.9f))
        val again = PatternStore(app).get()!!
        assertEquals(listOf(4, 3, -7), listOf(again.width, again.height, again.at(1, 1)))
        // a damaged file is as good as none
        java.io.File(app.filesDir, "sensor-pattern.bin").writeBytes(ByteArray(20))
        assertEquals(null, PatternStore(app).get())
        PatternStore(app).clear()
        assertEquals(null, PatternStore(app).get())
    }

    @Test fun changedLookSurvivesAndCanBeUndone() {
        val store = LookStore(app)
        val gold = store.looks.value.first { it.id == "gold" }
        store.save(gold.copy(grain = 0.9f))
        assertEquals(0.9f, LookStore(app).looks.value.first { it.id == "gold" }.grain)
        store.reset("gold")
        assertEquals(gold, store.looks.value.first { it.id == "gold" })
        assertFalse(store.isChanged("gold"))
    }

    @Test fun looksComeInTheirOrder() = assertEquals("neutral", app.looks.looks.value.first().id)

    @Test fun bitmapGetsEveryRow() {
        val src = PackedImage(40, 90, IntArray(3600) { val v = (it / 40) / 90f; PackedImage.pack(v, v, v) })
        val b: Bitmap = renderBitmap(src, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, 40, 90), 0f, 1)
        assertTrue(b.getPixel(5, 88) and 255 > 240)
        assertTrue(b.getPixel(5, 1) and 255 < 8)
    }

    @Test fun fileNamesSayModeAndLook() {
        val name = ShotMeta(1_000, 0, note = "Fuji Velvia", kind = "HDR").name
        assertTrue(name, name.endsWith("_HDR_Fuji-Velvia"))
    }

    @Test fun fileNamesSortByTime() = assertTrue(ShotMeta(2_000, 0).name > ShotMeta(1_000, 0).name)

    @Test fun testDetailsTellTheNoiseThePhoneClaimsFromTheNoiseUsed() {
        val result = ShadowCaptureResult.newCaptureResult()
        shadowOf(result).set(CaptureResult.SENSOR_NOISE_PROFILE, Array(4) { android.util.Pair(0.00287, 0.0) })
        val raw = RawMeta(Cfa.GRBG, FloatArray(4) { 64f }, 1023f, FloatArray(4) { 1f }, FloatArray(9), null, 1.6e-3f, 2.1e-5f)
        val text = testInfo("0.8", "Night", "Neutral", Settings(), listOf(result), raw, emptyMap())
        assertTrue(text, "the phone claims noise 0.00287 0.0\n" in text && "noise used for the darkest frame: 0.0016 2.1E-5\n" in text)
    }

    @Test fun testDetailsFitInsideAPhoto() {
        val raw = RawMeta(
            Cfa.GRBG, FloatArray(4) { 64f }, 1023f, FloatArray(4) { 1.5f }, FloatArray(9) { 0.123456f },
            ShadingMap(17, 13, FloatArray(17 * 13 * 4) { 1.23456f }), 1e-4f, 1e-6f,
        )
        val text = testInfo("0.5", "HDR", "Mein Café", Settings().with(Keys.GRID, "true"), listOf(ShadowCaptureResult.newCaptureResult()), raw, mapOf("plan" to "two stops"))
        assertTrue(text, listOf("mode: HDR", "grid=true", "plan: two stops", "lens map 17x13").all { it in text })
        val file = java.io.File(app.cacheDir, "x.jpg")
        file.outputStream().use { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG, 90, it) }
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_USER_COMMENT, forExif(text)); saveAttributes() }
        assertEquals(forExif(text), ExifInterface(file).getAttribute(ExifInterface.TAG_USER_COMMENT))
    }

    @Test fun aPresetKeptByAnOlderVersionStaysAndCanBeChanged() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>()
        java.io.File(app.filesDir, "presets").mkdirs()
        // these two lines are all that version 0.58 wrote
        java.io.File(app.filesDir, "presets/1700000000000.preset").writeText("Beach day\nXlab edit 1;film=gold;strength=0.5;shadows=0.4")
        val store = com.xlab.camera.save.PresetStore(app)
        val edit = com.xlab.core.edit.PhotoEdit("gold", 0.5f, com.xlab.core.edit.Adjust(shadows = 0.4f))
        val p = store.presets.value.single()
        assertEquals("Beach day" to edit, p.name to p.edit)
        assertEquals(com.xlab.core.edit.Share.colors, p.shares)
        store.change(p.copy(favourite = true))
        assertEquals(p.copy(favourite = true), com.xlab.camera.save.PresetStore(app).presets.value.single())
        store.deleteAll()
    }

    @Test fun anyGroupCanBeNamed() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>()
        val store = com.xlab.camera.save.PresetStore(app)
        val group = "Sun; sea=100% & hidden=true"
        store.add("One", com.xlab.core.edit.PhotoEdit("gold"), setOf(com.xlab.core.edit.Share.FILM), group)
        val p = com.xlab.camera.save.PresetStore(app).presets.value.single()
        assertEquals(group to false, p.group to p.hidden)
        assertEquals(setOf(com.xlab.core.edit.Share.FILM), p.shares)
        store.deleteAll()
    }

    @Test fun movingPastAHiddenPresetKeepsItHidden() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>()
        val store = com.xlab.camera.save.PresetStore(app)
        for (n in listOf("One", "Two", "Three")) store.add(n, com.xlab.core.edit.PhotoEdit("gold"))
        val (one, two, three) = store.presets.value
        store.change(two.copy(hidden = true, favourite = true))
        store.swap(one.id, three.id)
        // its number changed, and nothing else
        assertEquals(listOf("Three" to false, "Two" to true, "One" to false), com.xlab.camera.save.PresetStore(app).presets.value.map { it.name to it.hidden })
        assertTrue(store.presets.value[1].favourite)
        store.deleteAll()
    }

    @Test fun presetsStayInTheOrderTheyWereMovedTo() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>()
        val store = com.xlab.camera.save.PresetStore(app)
        for (n in listOf("One", "Two", "Three")) store.add(n, com.xlab.core.edit.PhotoEdit("gold"))
        fun names() = com.xlab.camera.save.PresetStore(app).presets.value.map { it.name }
        assertEquals(listOf("One", "Two", "Three"), names())
        val (one, two, three) = store.presets.value
        store.swap(three.id, two.id)
        assertEquals(listOf("One", "Three", "Two"), names())
        store.swap(one.id, "gone")
        assertEquals(listOf("One", "Three", "Two"), names())
        // hidden ones stay hidden, and the one between stays between
        store.change(three.copy(hidden = true, order = store.presets.value[1].order))
        store.swap(one.id, two.id)
        assertEquals(listOf("Two", "Three", "One"), names())
        assertEquals(listOf(false, true, false), com.xlab.camera.save.PresetStore(app).presets.value.map { it.hidden })
        store.swap(one.id, two.id)
        store.add("Four", com.xlab.core.edit.PhotoEdit("gold"))
        assertEquals(listOf("One", "Three", "Two", "Four"), names())
        store.deleteAll()
    }

    @Test fun aPresetKeepsColorsAndNothingOfThePhotoItWasMadeOn() {
        val edit = com.xlab.core.edit.PhotoEdit("gold", 0.5f, com.xlab.core.edit.Adjust(shadows = 0.4f), com.xlab.core.render.Edit(quarter = 1), com.xlab.core.render.Extras(border = "white"))
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<App>()
        val store = com.xlab.camera.save.PresetStore(app)
        store.add("Beach\nday", edit)
        store.add("  ", edit)
        java.io.File(app.filesDir, "presets/0.preset").writeText("Broken")
        // as after the app was closed
        val again = com.xlab.camera.save.PresetStore(app)
        assertEquals(listOf("Beach day", "My preset"), again.presets.value.map { it.name })
        assertEquals(com.xlab.core.edit.PhotoEdit("gold", 0.5f, com.xlab.core.edit.Adjust(shadows = 0.4f)), again.presets.value.first().edit)
        again.delete(again.presets.value.first().id)
        assertEquals(listOf("My preset"), again.presets.value.map { it.name })
        again.deleteAll()
        assertEquals(0, com.xlab.camera.save.PresetStore(app).presets.value.size)
    }
}
