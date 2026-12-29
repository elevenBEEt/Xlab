package com.xlab.core.raw

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.xlab.core.NativeImage.toDirect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DngTest {
    private val meta = RawMeta(
        Cfa.GRBG, floatArrayOf(64f, 65f, 66f, 64f), 1023f, floatArrayOf(2f, 1f, 1f, 1.6f),
        floatArrayOf(1.6f, -0.5f, -0.1f, -0.2f, 1.5f, -0.3f, 0f, -0.6f, 1.6f), null, 1e-4f, 1e-6f,
    )

    @Test fun writesEveryPixelAndTheTagsReadersNeed() {
        val raw = ArrayRaw(64, 48, ShortArray(64 * 48) { (64 + it % 900).toShort() })
        val bytes = ByteArrayOutputStream().also { writeDng(it, raw, meta, 6, "Xiaomi", "Test", "2026:12:24 22:30:00") }.toByteArray()
        File("build/test.dng").writeBytes(bytes)
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(42, b.getShort(2).toInt())
        val at = b.getInt(4)
        val tags = (0 until b.getShort(at)).map { val e = at + 2 + 12 * it; (b.getShort(e).toInt() and 0xffff) to b.getInt(e + 8) }
        assertEquals(tags.map { it.first }.sorted(), tags.map { it.first })
        val m = tags.toMap()
        assertEquals(64, m[256]); assertEquals(48, m[257]); assertEquals(6, m[274]!! and 0xffff)
        assertTrue(m.keys.containsAll(listOf(33422, 50706, 50714, 50717, 50721, 50728, 50778)))
        // other apps open the file by this number of bytes
        assertEquals(64 * 48 * 2, m[279])
        val data = m[273]!!
        assertEquals(bytes.size, data + 64 * 48 * 2)
        for (i in 0 until 64 * 48) assertEquals(raw.data[i], b.getShort(data + 2 * i))
    }

    @Test fun smallCopyKeepsColorsLightAndFineSteps() {
        val light = floatArrayOf(0.1f, 0.4f, 0.0203f, 1f)
        val merged = MergedRaw(BayerImage(320, 240, FloatArray(320 * 240) { light[(it / 320 % 2) * 2 + it % 2] }), 6f)
        val (small, m) = smallCopy(merged, meta)
        assertEquals(80, small.width); assertEquals(60, small.height)
        for (y in 0 until 60) for (x in 0 until 80) {
            val i = (y % 2) * 2 + x % 2
            val v = ((small.data[y * 80 + x].toInt() and 0xffff) - m.black[i]) / (m.white - m.black[i])
            assertEquals(light[i], v, 2e-5f)
        }
        assertEquals(meta.cfa, m.cfa)
        assertTrue(m.colorMatrix.contentEquals(meta.colorMatrix) && m.wbGains.contentEquals(meta.wbGains))
    }

    /** In Test mode every HDR and Night photo makes this copy. Each thread made its own array of the whole picture for it, up to 389 MB together. */
    @Test fun theSmallCopyNeedsNoArrayOfTheWholePicture() {
        val pixels = FloatArray(512 * 384) { (it % 977) / 977f }
        val fromArray = smallCopy(MergedRaw(BayerImage(512, 384, pixels), 5f), meta).first
        val image = BayerImage(512, 384, null, pixels.toDirect())
        val fromBuffer = smallCopy(MergedRaw(image, 5f), meta).first
        org.junit.Assert.assertArrayEquals(fromArray.data, fromBuffer.data)
        org.junit.Assert.assertFalse("the array was made", image.arrayHeld)
    }

    /** Whoever asks for the pixels at the same time has to get the same array and not one each. */
    @Test fun manyThreadsShareOneArray() {
        fun <T : Any> same(what: String, ask: () -> T) {
            val start = java.util.concurrent.CyclicBarrier(8)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
            val got = try { List(8) { pool.submit<T> { start.await(); ask() } }.map { it.get() } } finally { pool.shutdown() }
            org.junit.Assert.assertEquals(what, 1, got.map { System.identityHashCode(it) }.distinct().size)
        }
        repeat(5) {
            val floats = FloatArray(2048 * 1536).toDirect()
            val bayer = BayerImage(2048, 1536, null, floats)
            same("sensor picture") { bayer.data }
            val merged = MergedRaw(BayerImage(4096, 3072, null, floats), 5f, null, floats)
            same("weights") { merged.weights!! }
            val packed = PackedImage(2048, 1536, null, floats)
            same("finished picture") { packed.data }
        }
    }
}
