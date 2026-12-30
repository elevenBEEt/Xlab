package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptureHandoffTest {
    @Test fun drainTakesEveryWaitingFrame() {
        val waiting = ArrayDeque(listOf(1, 2, 3, 4, 5))
        val taken = ArrayList<Int>()
        drainAvailable({ waiting.removeFirstOrNull() }) { taken += it }
        assertEquals(listOf(1, 2, 3, 4, 5), taken)
        assertEquals(0, waiting.size)
    }

    @Test fun drainStopsWhenTheReaderIsEmpty() {
        val taken = ArrayList<Int>()
        drainAvailable({ null as Int? }) { taken += it }
        assertEquals(emptyList<Int>(), taken)
    }

    @Test fun onlyFramesWithEveryImageAreKept() {
        assertEquals(listOf(10L, 30L), keptTimes(listOf(10L, 20L, 30L), yuvTimes = null, rawTimes = listOf(30L, 10L, 40L)))
        assertEquals(listOf(10L), keptTimes(listOf(10L, 20L), yuvTimes = listOf(10L), rawTimes = listOf(10L, 20L)))
        assertEquals(emptyList<Long>(), keptTimes(listOf(null, 7L), yuvTimes = null, rawTimes = emptyList()))
    }

    /** A RAW photo also takes the phone's own picture. When only the sensor frame gets lost, that picture is still a photo. */
    @Test fun aLostSensorFrameDoesNotCostThePictureBesideIt() {
        assertEquals(listOf(10L), keptTimes(listOf(10L), yuvTimes = listOf(10L), rawTimes = emptyList()))
        assertEquals(listOf(10L), keptTimes(listOf(10L), yuvTimes = listOf(10L), rawTimes = listOf(99L)))
        // the other way round there is nothing to show
        assertEquals(emptyList<Long>(), keptTimes(listOf(10L), yuvTimes = emptyList(), rawTimes = listOf(10L)))
        // and in a burst the sensor frames are the photo
        assertEquals(emptyList<Long>(), keptTimes(listOf(10L), yuvTimes = null, rawTimes = emptyList()))
    }

    /** A copy of a frame takes 25 MB of the app's own memory, so 15 of them for Night could end the app. */
    @Test fun aLongBurstIsReadWhereItLiesAndAShortOneIsCopied() {
        for (frames in listOf(1, 3, 5, 6, 7, 10, 15)) {
            var copies = 0
            val given = handedOver(List(frames) { it }, copy = { copies++; "copy $it" }, read = { "frame $it" })
            assertEquals("$frames frames", if (frames <= 6) frames else 0, copies)
            assertEquals("$frames frames, in order", List(frames) { if (frames <= 6) "copy $it" else "frame $it" }, given)
        }
    }
}
