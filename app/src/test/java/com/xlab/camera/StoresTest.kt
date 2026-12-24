package com.xlab.camera

import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.exifinterface.media.ExifInterface
import com.xlab.camera.save.LookStore
import com.xlab.camera.save.SettingsStore
import com.xlab.camera.save.ShotMeta
import com.xlab.camera.save.renderBitmap
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import com.xlab.core.settings.Keys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoresTest {
    private val app get() = ApplicationProvider.getApplicationContext<App>()

    @Test fun settingsAreStillThereAfterARestart() {
        SettingsStore(app).set(Keys.GRID, "true")
        assertTrue(SettingsStore(app).settings.value.on(Keys.GRID))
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

    @Test fun fileNamesSortByTime() = assertTrue(ShotMeta(2_000, 0).name > ShotMeta(1_000, 0).name)
}
