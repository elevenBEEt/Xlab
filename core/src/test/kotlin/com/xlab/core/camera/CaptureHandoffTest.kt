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
}
