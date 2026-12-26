package com.xlab.camera

import com.xlab.camera.camera.watchLight
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A camera that has just been opened: its first pictures come late and its brightness is still moving. */
class LightTest {
    /** One picture after the other, each measuring the next of [lights]; then no more. */
    private fun watch(vararg lights: Double?, limitMs: Long = 2_000, calm: (Int) -> Boolean = { true }) = runBlocking {
        var at = -1
        val pictures = flow { repeat(lights.size) { delay(2); at = it; emit(it) }; awaitCancellation() }
        watchLight(pictures, limitMs, { lights.getOrNull(at) }) { calm(at) }
    }

    @Test fun theFirstPictureIsWaitedFor() {
        val seen = watch(null, null, *Array(40) { 100.0 })
        assertTrue(seen.settled)
        assertEquals(100.0, seen.light.first(), 0.0)
    }

    @Test fun brightnessThatStillMovesIsWaitedFor() {
        val seen = watch(*Array(40) { 100.0 * (1 shl minOf(it / 2, 4)) })
        assertTrue(seen.settled)
        assertEquals(1600.0, seen.light.last(), 0.0)
    }

    @Test fun aLensThatStillMovesIsWaitedFor() {
        val seen = watch(*Array(40) { 100.0 }, calm = { it >= 34 })
        assertTrue(seen.settled)
        assertEquals(35, seen.light.size)
    }

    @Test fun aCameraWithoutPicturesIsGivenUp() {
        val seen = watch(limitMs = 100)
        assertFalse(seen.settled)
        assertEquals(emptyList<Double>(), seen.light)
    }
}
