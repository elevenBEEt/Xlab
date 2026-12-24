package com.xlab.core.camera

import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class Nv21Test {
    @Test fun interleavesVThenUAndDropsPadding() {
        // 4x2 image, luma rows padded to 6, chroma pixel stride 2, chroma rows padded to 6
        val y = ByteBuffer.wrap(byteArrayOf(1, 2, 3, 4, 0, 0, 5, 6, 7, 8))
        val u = ByteBuffer.wrap(byteArrayOf(10, 0, 11))
        val v = ByteBuffer.wrap(byteArrayOf(20, 0, 21))
        assertArrayEquals(
            byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 20, 10, 21, 11),
            yuv420ToNv21(4, 2, y, 6, u, v, 6, 2),
        )
    }
}
