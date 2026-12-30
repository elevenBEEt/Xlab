package com.xlab.camera

import com.xlab.camera.camera.farWhenSharper
import com.xlab.camera.camera.foundOrLeft
import com.xlab.core.camera.Compared
import com.xlab.core.camera.FAR
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** A pretend lens, and frames that remember where it stood. */
class FarWhenSharperTest {
    private var lens = 2.1f
    private val open = mutableListOf<Float>()

    private inner class Frame(val at: Float) : AutoCloseable {
        init { open += at }
        override fun close() { open -= at }
    }

    private fun look(far: Boolean, stuck: Boolean = false) = runBlocking {
        farWhenSharper(2.13f, { if (stuck && it == FAR) error("the lens did not get there"); lens = it }, { Frame(lens) }) { a, b ->
            assertEquals("the first frame", 2.13f, a.at)
            assertEquals("the second frame", FAR, b.at)
            Compared(9, 9, 0, 0, far)
        }
    }

    @Test fun staysFarWhereThatIsSharper() {
        look(true)
        assertEquals(FAR, lens)
        assertEquals("frames left open", emptyList<Float>(), open)
    }

    @Test fun goesBackToExactlyWhereItWas() {
        look(false)
        assertEquals(2.13f, lens)
        assertEquals("frames left open", emptyList<Float>(), open)
    }

    @Test fun aLensThatDoesNotMoveCostsNoFrame() {
        assertThrows(IllegalStateException::class.java) { look(true, stuck = true) }
        assertEquals("frames left open", emptyList<Float>(), open)
    }

    @Test fun theLensIsFreeAgainOnlyWhenNothingWasFound() = runBlocking {
        var left = 0
        assertEquals("far", foundOrLeft({ left++ }) { "far" })
        assertEquals(0, left)
        assertEquals(null, foundOrLeft({ left++ }) { null })
        assertEquals(1, left)
        assertThrows(IllegalStateException::class.java) { runBlocking { foundOrLeft<String>({ left++ }) { error("no picture came") } } }
        assertEquals(2, left)
    }
}
