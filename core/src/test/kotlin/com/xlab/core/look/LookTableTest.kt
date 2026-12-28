package com.xlab.core.look

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTableTest {
    private val looks = File("../app/src/main/assets/looks")
    private val tables = looks.listFiles { f -> f.extension == "table" }!!.sortedBy { it.name }

    /** Same layout as tools/make_fuji_looks.py: little-endian size, then every color as 16-bit numbers. */
    private fun expectedBytes(size: Int) = 2 + size * size * size * 3 * 2

    private fun tableBytes(size: Int, fill: (Int) -> Int = { it }): ByteArray {
        val colors = size * size * size * 3
        val bytes = ByteArray(expectedBytes(size))
        val numbers = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        numbers.put(size.toShort())
        for (i in 0 until colors) numbers.put(fill(i).toShort())
        return bytes
    }

    private fun independent(bytes: ByteArray): Pair<Int, FloatArray> {
        val numbers = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val size = numbers.get(0).toInt() and 0xffff
        val data = FloatArray(numbers.limit() - 1) { (numbers.get(it + 1).toInt() and 0xffff) / 65535f }
        return size to data
    }

    private fun failMessage(bytes: ByteArray): String {
        val error = assertThrows(IllegalArgumentException::class.java) { CubeLut.parse(bytes) }
        return requireNotNull(error.message)
    }

    @Test fun truncatedTableFailsWithExpectedAndActualBytes() {
        val full = File(looks, "provia.table").readBytes()
        val cut = full.copyOf(full.size - 2)
        val message = failMessage(cut)
        assertTrue(message, cut.size.toString() in message)
        assertTrue(message, full.size.toString() in message)
        assertTrue(message, "33" in message)
    }

    @Test fun emptyAndOddTablesFail() {
        assertTrue(failMessage(ByteArray(0)).isNotEmpty())
        assertTrue(failMessage(byteArrayOf(33)).isNotEmpty())
        val odd = File(looks, "velvia.table").readBytes().copyOf(215623)
        val message = failMessage(odd)
        assertTrue(message, "215623" in message)
        assertTrue(message, "215624" in message)
    }

    @Test fun oversizedTableFailsWithExpectedAndActualBytes() {
        val full = File(looks, "astia.table").readBytes()
        val big = full + byteArrayOf(0, 0)
        val message = failMessage(big)
        assertTrue(message, big.size.toString() in message)
        assertTrue(message, full.size.toString() in message)
    }

    @Test fun headerThatDoesNotMatchTheBodyFails() {
        val full = File(looks, "eterna.table").readBytes()
        val wrong = full.copyOf()
        wrong[0] = 17
        wrong[1] = 0
        val message = failMessage(wrong)
        assertTrue(message, full.size.toString() in message)
        assertTrue(message, expectedBytes(17).toString() in message)
        assertTrue(message, "17" in message)
    }

    @Test fun badHeaderSizeFails() {
        for (size in listOf(0, 1, 129, 65535)) {
            val bytes = tableBytes(33).also {
                it[0] = (size and 0xff).toByte()
                it[1] = (size shr 8).toByte()
            }
            val message = failMessage(bytes)
            assertTrue(message, size.toString() in message)
            assertTrue(message, "2" in message && "128" in message)
        }
    }

    @Test fun everyBundledTableLoadsWithIdenticalNumbers() {
        assertEquals(11, tables.size)
        val samples = listOf(
            floatArrayOf(0f, 0f, 0f),
            floatArrayOf(1f, 1f, 1f),
            floatArrayOf(0.25f, 0.5f, 0.85f),
            floatArrayOf(0.13f, 0.5f, 0.77f),
            floatArrayOf(0.8f, 0.6f, 0.5f),
        )
        for (file in tables) {
            val bytes = file.readBytes()
            val (size, data) = independent(bytes)
            assertEquals(file.name, 33, size)
            assertEquals(file.name, expectedBytes(33), bytes.size)
            val lut = CubeLut.parse(bytes)
            assertEquals(file.name, size, lut.size)
            assertArrayEquals(file.name, data, lut.data, 0f)
            val again = CubeLut.parse(bytes)
            assertArrayEquals(file.name, lut.data, again.data, 0f)
            val out = FloatArray(3)
            val expected = FloatArray(3)
            for (c in samples) {
                lut.sample(c[0], c[1], c[2], out)
                CubeLut(size, data).sample(c[0], c[1], c[2], expected)
                assertArrayEquals("${file.name} ${c.contentToString()}", expected, out, 0f)
            }
        }
    }

    @Test fun aWellFormedSmallTableStillLoads() {
        val bytes = tableBytes(2) { i -> (i * 1000) and 0xffff }
        val (size, data) = independent(bytes)
        val lut = CubeLut.parse(bytes)
        assertEquals(2, lut.size)
        assertArrayEquals(data, lut.data, 0f)
        assertEquals(size, 2)
    }
}
