package com.xlab.core.camera

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class RawCropTest {
    @Test fun cropIsCenteredOnAnEvenOrigin() {
        assertEquals(Crop(1272, 764, 1536, 1536), centerCrop(4080, 3064, 1536))
    }

    @Test fun cropNeverExceedsTheImage() {
        assertEquals(Crop(0, 0, 640, 480), centerCrop(640, 480, 1536))
    }

    @Test fun copiesOnlyTheCropAndSkipsRowPadding() {
        // 4x4 pixels of 2 bytes, rows padded to 10 bytes; pixel byte = y*10+x
        val src = ByteBuffer.allocate(40)
        for (y in 0 until 4) for (x in 0 until 4) repeat(2) { src.put(y * 10 + x * 2 + it, (y * 10 + x).toByte()) }
        assertArrayEquals(
            byteArrayOf(21, 21, 22, 22, 31, 31, 32, 32),
            cropRaw16(src, 10, Crop(1, 2, 2, 2)),
        )
    }

    @Test fun zoomTakesTheMiddleAndKeepsTheColorOrder() {
        assertEquals(Crop(1020, 764, 2040, 1530), zoomCrop(4080, 3060, 2f))
        assertEquals(Crop(0, 0, 4080, 3060), zoomCrop(4080, 3060, 1f))
        assertEquals(Crop(0, 0, 4080, 3060), zoomCrop(4080, 3060, 0.5f))
        for (i in 100..300) zoomCrop(4080, 3060, i / 100f).run {
            assertEquals("$this", 0, (x or y or width or height) and 1)
            assertEquals("$this", 4080 / 2f, x + width / 2f, 1.5f)
            assertEquals("$this", 3060 / 2f, y + height / 2f, 1.5f)
        }
    }
}
