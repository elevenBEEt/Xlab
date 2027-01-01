package com.xlab.camera

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.save.ORIGINALS
import com.xlab.camera.save.PHOTOS
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.deletePhoto
import com.xlab.camera.save.deletePhotos
import com.xlab.camera.save.dropEdit
import com.xlab.camera.save.editOf
import com.xlab.camera.save.gallery
import com.xlab.camera.save.hideOldFiles
import com.xlab.camera.save.jpegOf
import com.xlab.camera.save.loadOriginal
import com.xlab.camera.save.mayReadLater
import com.xlab.camera.save.photos
import com.xlab.camera.save.pictureStart
import com.xlab.camera.save.saveAgain
import com.xlab.camera.save.saveDownload
import com.xlab.camera.save.saveJpeg
import com.xlab.camera.save.savePicture
import com.xlab.camera.save.timeOf
import com.xlab.camera.ui.openPicture
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Curves
import com.xlab.core.edit.Mix
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Extras
import com.xlab.core.render.Frame
import com.xlab.core.settings.Settings
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

/** Stands in for Android's media library: real rows, real files, one table for each collection. */
class FakeMedia : ContentProvider() {
    private val db = SQLiteDatabase.create(null)
    var failCopies = false
    /** Files can only be read once this is open. */
    @Volatile var gate: java.util.concurrent.CountDownLatch? = null

    override fun onCreate(): Boolean {
        for (t in listOf("images", "downloads")) db.execSQL("CREATE TABLE $t (_id INTEGER PRIMARY KEY, _display_name TEXT, mime_type TEXT, relative_path TEXT, is_pending INTEGER, datetaken INTEGER, date_modified INTEGER, bucket_id TEXT, bucket_display_name TEXT, is_trashed INTEGER DEFAULT 0)")
        return true
    }

    private fun table(uri: Uri) = if ("images" in uri.pathSegments) "images" else "downloads"
    private fun one(uri: Uri) = uri.lastPathSegment?.toLongOrNull()?.let { "_id = $it" }
    private fun file(uri: Uri) = File(context!!.cacheDir, "${table(uri)}-${uri.lastPathSegment}")
    override fun insert(uri: Uri, values: ContentValues?): Uri {
        val row = ContentValues(values).apply {
            val folder = getAsString("relative_path").trimEnd('/')
            put("relative_path", "$folder/")
            put("bucket_id", folder.hashCode().toString())
            put("bucket_display_name", folder.substringAfterLast('/'))
        }
        return ContentUris.withAppendedId(uri, db.insertOrThrow(table(uri), null, row)).also { file(it).writeBytes(ByteArray(0)) }
    }
    /** Answers nothing, as when it was ended. */
    var silent = false
    override fun query(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor? =
        rows(uri, columns, "(${where ?: one(uri) ?: "1"}) AND is_trashed = 0", args, order)
    /** As in Android, what is in the trash is only told to those who ask for it. */
    override fun query(uri: Uri, columns: Array<String>?, asked: Bundle?, signal: CancellationSignal?): Cursor? {
        if (asked?.getInt(MediaStore.QUERY_ARG_MATCH_TRASHED) != MediaStore.MATCH_INCLUDE) return super.query(uri, columns, asked, signal)
        return rows(uri, columns, asked.getString(ContentResolver.QUERY_ARG_SQL_SELECTION), asked.getStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS), null)
    }
    private fun rows(uri: Uri, columns: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor? =
        if (silent) null else db.query(table(uri), columns, where, args, null, null, order)
    fun trash(uri: Uri, there: Boolean) = db.update(table(uri), ContentValues().apply { put("is_trashed", if (there) 1 else 0) }, one(uri), null)
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = db.update(table(uri), values, one(uri), null)
    /** Cannot be deleted. */
    var stuck: Uri? = null
    override fun delete(uri: Uri, where: String?, args: Array<String>?): Int = if (uri == stuck) throw SecurityException("not yours") else db.delete(table(uri), one(uri), null).also { file(uri).delete() }
    override fun getType(uri: Uri): String? = query(uri, arrayOf("mime_type"), null, null, null)!!.use { if (it.moveToFirst()) it.getString(0) else null }
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (failCopies && "w" in mode) error("storage is full")
        if ("r" == mode) gate?.await(20, java.util.concurrent.TimeUnit.SECONDS)
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.parseMode(mode))
    }

    /** A photo that another app put there. */
    fun elsewhere(name: String, bytes: ByteArray, folder: String = "DCIM/Camera", taken: Long? = null, modified: Long = 1_600_000_000, type: String = "image/png"): Uri =
        insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply { put("_display_name", name); put("relative_path", folder); put("mime_type", type); put("datetaken", taken); put("date_modified", modified) })
            .also { file(it).writeBytes(bytes) }

    fun names(collection: String): List<String> =
        db.query(collection, arrayOf("relative_path || _display_name"), null, null, null, null, "1").use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
}

@RunWith(RobolectricTestRunner::class)
class LibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()
    private lateinit var media: FakeMedia
    private val shot = "XLAB_20261225_075343_617"

    @Before fun library() {
        // the app tidies up by itself when it starts, which must not happen in the middle of a test
        Thread.getAllStackTraces().keys.filter { it.name == "hide old files" }.forEach { it.join() }
        media = Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
    }

    private fun picture() = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff336699.toInt()) }
    private fun jpeg() = java.io.ByteArrayOutputStream().also { picture().compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()

    /** What version 0.6 left behind for one HDR shot. */
    private fun oldShot() {
        app.savePicture("${shot}_HDR_Neutral.jpg", "image/jpeg") { it.write(jpeg()) }
        app.savePicture("${shot}_HDR_Original.jpg", "image/jpeg", "Pictures/Xlab/Originals") { it.write(jpeg()) }
        app.saveDownload("${shot}_HDR_TEST.dng", "image/x-adobe-dng") { it.write(ByteArray(5000) { 7 }) }
    }

    @Test fun newOriginalsAreNoPicturesToAGallery() {
        val meta = ShotMeta(1_000, 0, note = "Neutral", kind = "HDR")
        app.saveJpeg(jpeg(), meta)
        val original = app.saveJpeg(jpeg(), meta.copy(note = "Original"), original = true)
        assertEquals(listOf("$PHOTOS/${meta.name}.jpg"), media.names("images"))
        assertEquals("application/octet-stream", media.getType(original))
        assertEquals(original, app.photos().single().original)
    }

    @Test fun aSavedPhotoCarriesItsNotesAndTheWholePicture() {
        val meta = ShotMeta(1_000, 90, exposureNs = 10_000_000, iso = 400, note = "Kodak Gold", details = "Xlab: test\nwork: 5 frames")
        val file = jpeg()
        val uri = app.saveJpeg(file, meta)
        val saved = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val notes = ExifInterface(saved.inputStream())
        assertEquals(6, notes.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals("Kodak Gold", notes.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION))
        assertEquals("Xlab: test | work: 5 frames", notes.getAttribute(ExifInterface.TAG_USER_COMMENT))
        assertEquals(400, notes.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0))
        // what is shown is byte for byte what was made
        val start = pictureStart(file)
        assertEquals(file.drop(start), saved.drop(pictureStart(saved)))
        val shown = BitmapFactory.decodeByteArray(saved, 0, saved.size)
        assertEquals(64 to 48, shown.width to shown.height)
        assertEquals(emptyList<String>(), app.cacheDir.list().orEmpty().filter { it.startsWith("notes") })
    }

    @Test fun oldFilesLeaveTheGalleryAndTheFilmCanStillBeChanged() {
        oldShot()
        assertEquals(2, app.hideOldFiles())
        assertEquals(listOf("$PHOTOS/${shot}_HDR_Neutral.jpg"), media.names("images"))
        assertEquals(listOf("$ORIGINALS/${shot}_HDR_Original.jpg.bin", "Download/Xlab/${shot}_HDR_TEST.dng.bin").sorted(), media.names("downloads").sorted())
        val photo = app.photos().single()
        assertEquals(64, app.loadOriginal(photo.original!!).width)
        app.saveAgain(photo.original!!, Look("gold", "Gold", "Kodak"), CubeLut.identity(2), Settings(), PhotoEdit("gold"))
        assertTrue(media.names("images").toString(), "$PHOTOS/${shot}_HDR_Kodak-Gold.jpg" in media.names("images"))
        assertEquals(0, app.hideOldFiles())
    }

    @Test fun nothingIsLostWhenACopyFails() {
        oldShot()
        media.failCopies = true
        assertEquals(0, app.hideOldFiles())
        assertEquals(2, media.names("images").size)
        assertNotNull(app.photos().single().original)
        media.failCopies = false
        assertEquals(2, app.hideOldFiles())
    }

    @Test fun deletingAPhotoDeletesItsHiddenOriginal() {
        oldShot()
        app.hideOldFiles()
        val all = app.photos()
        app.deletePhoto(all.single(), all)
        assertEquals(listOf("Download/Xlab/${shot}_HDR_TEST.dng.bin"), media.names("downloads"))
    }

    @Test fun deletingEveryFilmOfAShotDeletesTheOriginalTheyShare() {
        oldShot()
        app.hideOldFiles()
        app.saveAgain(app.photos().single().original!!, Look("gold", "Gold", "Kodak"), CubeLut.identity(2), Settings(), PhotoEdit("gold"))
        val all = app.photos()
        assertEquals(2, all.size)
        app.deletePhotos(all.take(1), all)
        assertEquals(2, media.names("downloads").size)
        app.saveAgain(app.photos().single().original!!, Look("gold", "Gold", "Kodak"), CubeLut.identity(2), Settings(), PhotoEdit("gold"))
        val both = app.photos()
        app.deletePhotos(both, both)
        assertEquals(emptyList<String>(), media.names("images"))
        assertEquals(listOf("Download/Xlab/${shot}_HDR_TEST.dng.bin"), media.names("downloads"))
    }

    @Test fun timeComesFromTheName() {
        assertEquals("${shot}_Photo_X", ShotMeta(timeOf("${shot}_HDR_Original.jpg.bin")!!, 0, note = "X").name)
        assertNull(timeOf("holiday.jpg"))
    }

    @Test fun anEditedPhotoIsNewAndTheOriginalStaysAsItWas() {
        oldShot()
        app.hideOldFiles()
        val original = app.photos().single().original!!
        fun bytes(uri: Uri) = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val before = bytes(original)
        val edit = PhotoEdit(
            "gold", 0.6f, Adjust(exposure = 0.75f, mixer = List(8) { Mix(saturation = it / 10f) }, curves = Curves(red = listOf(0f to 0f, 0.4f to 0.5f, 1f to 1f))),
            Edit(quarter = 1, angle = 2f, shape = "1:1", zoom = 1.2f), Extras(border = "white", date = true, leak = "soft"),
        )
        val made = app.saveAgain(original, Look("gold", "Gold", "Kodak"), CubeLut.identity(2), Settings(), edit)
        // the copy knows all that was changed, so it can be changed again
        assertEquals(edit, app.editOf(made))
        assertNull(app.editOf(app.photos().last { it.uri != made }.uri))
        org.junit.Assert.assertArrayEquals(before, bytes(original))
        val shown = bytes(made).let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        assertEquals(shown.width, shown.height)
        assertEquals(3, app.photos().size + 1)
    }

    @Test fun aBorderIsAddedAroundTheWholePhoto() {
        val src = PackedImage(100, 60, IntArray(6000) { PackedImage.pack(0.5f, 0.5f, 0.5f) })
        val file = jpegOf(src, CubeLut.identity(2), Look("x", "X"), Frame(0, 0, 100, 60), 0f, 1, 95, Extras(border = "black"))
        val shown = BitmapFactory.decodeByteArray(file, 0, file.size)
        assertEquals(104 to 64, shown.width to shown.height)
    }

    /** Someone's own photo, taken with another camera, under a name that looks like one of Xlab's. */
    private fun ownPhoto(name: String, comment: String? = null): Uri {
        val file = File(app.filesDir, name).apply { writeBytes(jpeg()) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2015:07:04 12:30:00")
            setAttribute(ExifInterface.TAG_MODEL, "Old camera")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "1/1,0/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            if (comment != null) setAttribute(ExifInterface.TAG_USER_COMMENT, comment)
            saveAttributes()
        }
        return Uri.fromFile(file)
    }

    @Test fun aPhotoFromElsewhereIsOnlyReadAndItsCopyFindsItAgain() {
        oldShot()
        app.hideOldFiles()
        val own = ownPhoto("${shot}_HDR_Neutral.jpg")
        fun bytes(uri: Uri) = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val before = bytes(own)
        val a = app.saveAgain(own, null, CubeLut.identity(2), Settings(), PhotoEdit(cut = Edit(shape = "full")), foreign = true)
        val b = app.saveAgain(own, null, CubeLut.identity(2), Settings(), PhotoEdit(cut = Edit(shape = "1:1")), foreign = true)
        val copies = app.photos().filter { it.uri == a || it.uri == b }
        assertEquals(listOf(own, own), copies.map { it.original })
        assertTrue(copies.all { it.foreign })
        assertEquals("both belong together", 1, copies.map { com.xlab.core.save.shotOf(it.name) }.toSet().size)
        assertTrue("its name says nothing about it", copies.none { shot in it.name })
        assertTrue(app.photos().filter { it !in copies }.none { it.foreign })
        // the copy says when and with what the photo was taken, and not where
        val notes = ExifInterface(bytes(a).inputStream())
        assertEquals("2015:07:04 12:30:00", notes.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("Old camera", notes.getAttribute(ExifInterface.TAG_MODEL))
        assertNull(notes.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(notes.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertTrue("nor which file it was", own.toString() !in String(bytes(a), Charsets.ISO_8859_1))
        fun held() = app.contentResolver.persistedUriPermissions.map { it.uri }
        assertEquals(listOf(own), held())
        app.deletePhoto(copies[0], app.photos())
        assertEquals("the other one still needs it", listOf(own), held())
        app.deletePhoto(copies[1], app.photos())
        assertEquals(emptyList<Uri>(), held())
        org.junit.Assert.assertArrayEquals("it stays as it was", before, bytes(own))
        assertEquals(1, app.photos().size)
        assertNotNull(app.photos().single().original)
    }

    @Test fun deletingTheCopyOfOnePhotoLeavesThoseOfOthersAlone() {
        val own = listOf("one.png", "two.png").map { name -> Uri.fromFile(File(app.filesDir, name).apply { outputStream().use { Bitmap.createBitmap(60, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }) }
        for (uri in own) app.saveAgain(uri, null, CubeLut.identity(2), Settings(), PhotoEdit(cut = Edit(shape = "full")), foreign = true)
        val all = app.photos()
        assertEquals(own.toSet(), all.map { it.original }.toSet())
        app.deletePhoto(all.first { it.original == own[0] }, all)
        assertEquals(listOf(own[1]), app.photos().map { it.original })
        assertEquals(listOf(own[1]), app.contentResolver.persistedUriPermissions.map { it.uri })
    }

    /** It may only be given back when neither a copy nor an edit needs it. */
    @Test fun aKeptEditHoldsAPhotoFromElsewhere() {
        val own = ownPhoto("holiday.jpg")
        val photo = com.xlab.camera.save.Photo(own, "", own, foreign = true)
        fun held() = app.contentResolver.persistedUriPermissions.map { it.uri }
        assertTrue(app.mayReadLater(own))
        app.edits.keep(photo, PhotoEdit(adjust = Adjust(exposure = 1f)))
        app.saveAgain(own, null, CubeLut.identity(2), Settings(), PhotoEdit(cut = Edit(shape = "full")), foreign = true)
        val copy = app.photos().single()
        app.deletePhotos(listOf(copy), listOf(copy)) { app.dropEdit(it.uri) }
        assertEquals("the edit needs it", listOf(own), held())
        app.saveAgain(own, null, CubeLut.identity(2), Settings(), PhotoEdit(cut = Edit(shape = "full")), foreign = true)
        app.dropEdit(own)
        assertEquals("the copy needs it", listOf(own), held())
        val last = app.photos().single()
        app.edits.keep(last, PhotoEdit(adjust = Adjust(exposure = 2f)))
        app.deletePhotos(listOf(last), listOf(last)) { app.dropEdit(it.uri) }
        assertEquals(emptyList<Uri>(), held())
    }

    /** This phone can take photos of 200 megapixels, which need 800 MB when they are open. */
    @Test fun aHugePhotoIsLookedAtSmaller() {
        val out = java.io.ByteArrayOutputStream()
        Bitmap.createBitmap(6000, 4000, Bitmap.Config.RGB_565).compress(Bitmap.CompressFormat.JPEG, 50, out)
        val huge = media.elsewhere("huge.jpg", out.toByteArray())
        app.openPicture(huge, Int.MAX_VALUE)!!.let { assertTrue("${it.width} x ${it.height}", it.width * it.height in 12_000_000..12_490_000) }
        assertEquals(1200, app.openPicture(huge, 1200)!!.width)
        assertEquals(64, app.openPicture(media.elsewhere("small.jpg", jpeg()), Int.MAX_VALUE)!!.width)
    }

    @Test fun theGalleryHasAllButXlabsOwn() {
        oldShot()
        app.hideOldFiles()
        val a = media.elsewhere("IMG_1.jpg", jpeg(), taken = 2_000_000_000_000)
        val b = media.elsewhere("Screenshot.png", jpeg(), folder = "Pictures/Screenshots", modified = 2_100_000_000)
        media.elsewhere("IMG_2.dng", jpeg(), type = "image/x-adobe-dng")
        media.elsewhere("XLAB_1.dng", jpeg(), folder = "Pictures/Xlab")
        // only begins like it
        val c = media.elsewhere("IMG_1.jpg", jpeg(), folder = "Pictures/Xlabels", taken = 1_000)
        val all = app.gallery()
        assertEquals(listOf(b, a, c), all.map { it.photo.uri })
        assertEquals(listOf("Screenshots", "Camera", "Xlabels"), all.map { it.albumName })
        assertEquals(3, all.map { it.album }.toSet().size)
        assertEquals(2_100_000_000_000, all[0].taken)
        assertTrue(all.all { it.photo.foreign && it.photo.original == it.photo.uri })
        // there is nothing to ask Android for, one by one
        assertTrue(app.mayReadLater(a))
        assertEquals(0, app.contentResolver.persistedUriPermissions.size)
        assertEquals(1, app.photos().size)
    }

    @Test fun aKeptEditHoldsItsOriginal() {
        oldShot()
        app.hideOldFiles()
        val photo = app.photos().single()
        val original = photo.original!!
        fun there() = media.names("downloads").any { "Original" in it }
        app.edits.keep(photo, PhotoEdit(adjust = Adjust(exposure = 1f)))
        app.saveAgain(original, Look("gold", "Gold", "Kodak"), CubeLut.identity(2), Settings(), PhotoEdit("gold"))
        // another app deletes the photo, and then its copy goes here
        app.contentResolver.delete(photo.uri, null, null)
        val copy = app.photos().single()
        app.edits.keep(copy, PhotoEdit(adjust = Adjust(exposure = 2f)))
        app.deletePhotos(listOf(copy), listOf(copy)) { app.dropEdit(it.uri) }
        assertTrue("the edit needs it", there())
        assertEquals(64, app.loadOriginal(app.edits.edits.value.values.single().photo.original!!).width)
        // with the last edit it goes too, or nobody would ever find it
        app.dropEdit(photo.uri)
        assertTrue(!there())
    }

    /** Android keeps it for 30 days, and it can come back. */
    @Test fun aPhotoInTheTrashKeepsItsOriginal() {
        oldShot()
        app.hideOldFiles()
        val photo = app.photos().single()
        app.edits.keep(photo, PhotoEdit(adjust = Adjust(exposure = 1f)))
        media.trash(photo.uri, true)
        assertEquals(0, app.photos().size)
        app.dropEdit(photo.uri)
        media.trash(photo.uri, false)
        assertEquals(photo, app.photos().single())
        // also when another copy of it is deleted
        app.saveAgain(photo.original!!, Look("gold", "Gold", "Kodak"), CubeLut.identity(2), Settings(), PhotoEdit("gold"))
        media.trash(photo.uri, true)
        val copy = app.photos().single()
        app.deletePhotos(listOf(copy), listOf(copy))
        media.trash(photo.uri, false)
        assertEquals(photo, app.photos().single())
        app.deletePhotos(listOf(photo), listOf(photo))
        assertTrue(media.names("downloads").none { "Original" in it })
    }

    @Test fun deletingAnEditLeavesTheOriginalOfAPhotoThatIsThere() {
        oldShot()
        app.hideOldFiles()
        val photo = app.photos().single()
        app.edits.keep(photo, PhotoEdit(adjust = Adjust(exposure = 1f)))
        app.dropEdit(photo.uri)
        assertEquals(photo, app.photos().single())
        // nor when the photos cannot be listed
        app.edits.keep(photo, PhotoEdit(adjust = Adjust(exposure = 1f)))
        media.silent = true
        app.dropEdit(photo.uri)
        media.silent = false
        assertEquals(photo, app.photos().single())
    }

    @Test fun aHugePhotoIsOpenedSmallerAndATinyOneNotAtAll() {
        assertEquals(1f, com.xlab.camera.save.openedAt(4080, 3060), 0f)
        for ((w, h) in listOf(16320 to 12240, 12000 to 3000, 3000 to 30000)) com.xlab.camera.save.openedAt(w, h).let { assertEquals(12.48f, w * it * h * it / 1e6f, 0.02f) }
        assertEquals(1800f / 4080, com.xlab.camera.save.openedAt(4080, 3060, 1800), 1e-6f)
        val file = File(app.filesDir, "tiny.png").apply { outputStream().use { Bitmap.createBitmap(20, 400, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) } }
        assertEquals("it is too small", runCatching { app.loadOriginal(Uri.fromFile(file)) }.exceptionOrNull()?.message)
    }
}
