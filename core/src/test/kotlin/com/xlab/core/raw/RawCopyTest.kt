package com.xlab.core.raw

import com.xlab.core.NativeTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RawCopyTest {
    @Test fun aCopyKeepsEverySensorValueAndTheRowPadding() {
        val raw = ArrayRaw(8, 6, ShortArray(48) { (it * 17).toShort() })
        val direct = NativeTest.Direct(raw)
        val copy = direct.copied()
        assertEquals(direct.width to direct.height, copy.width to copy.height)
        assertEquals(direct.stride, copy.stride)
        assertTrue(copy.buffer.isDirect)
        val line = ShortArray(raw.width)
        val copied = ShortArray(raw.width)
        for (y in 0 until raw.height) {
            direct.row(y, line, 0)
            copy.row(y, copied, 0)
            assertTrue("row $y", line.contentEquals(copied))
        }
        val pad = copy.buffer.duplicate().order(java.nio.ByteOrder.nativeOrder())
        assertEquals(direct.buffer.getShort(raw.width * 2), pad.getShort(raw.width * 2))
    }
}
