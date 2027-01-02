package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamsTest {
    private val gb = 1L shl 30
    private fun room(megapixels: Int, gigabytes: Double) = rawRoom(megapixels * 1_000_000L, (gigabytes * gb).toLong())

    @Test fun theBestIsTriedFirst() {
        assertEquals(listOf(Streams.YUV_AND_RAW, Streams.YUV, Streams.JPEG), streamsToTry(yuv = true, jpeg = true, raw = true))
        assertEquals(listOf(Streams.YUV, Streams.JPEG), streamsToTry(yuv = true, jpeg = true, raw = false))
        assertEquals(listOf(Streams.JPEG), streamsToTry(yuv = false, jpeg = true, raw = true))
        assertEquals(listOf(Streams.YUV_AND_RAW, Streams.YUV), streamsToTry(yuv = true, jpeg = false, raw = true))
        assertEquals(emptyList<Streams>(), streamsToTry(yuv = false, jpeg = false, raw = true))
    }

    /** 17 is what every phone got before: 15 Night frames and two more. */
    @Test fun aPhoneWithEnoughMemoryKeepsAllItsRoom() {
        for (gigabytes in listOf(5.5, 7.3, 11.2, 15.0)) assertEquals("$gigabytes GB", 17, room(12, gigabytes))
    }

    @Test fun lessMemoryOrALargerSensorMeansLessRoom() {
        assertTrue(room(12, 3.6) in 10..16)
        assertTrue(room(12, 1.8) in 5..9)
        assertTrue(room(50, 7.3) in 5..9)
    }

    /** HDR with its spare frame and a photo in the dark both take five. */
    @Test fun withoutRoomForAPhotoInTheDarkThereIsNone() {
        assertEquals(0, room(50, 3.6))
        assertEquals(0, room(200, 7.3))
    }

    @Test fun aPhoneThatDoesNotTellItsMemoryIsNotHeldBack() = assertEquals(17, rawRoom(12_000_000, 0))
}
