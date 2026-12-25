package com.xlab.core.night

import java.util.Random
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillnessTest {
    /** A dim room with a lamp, a shelf and someone in it, 64 by 48. [hand] and [person] say how far these have moved, in points of it. */
    private fun room(hand: Float = 0f, person: Float = 0f, light: Float = 1f, seed: Long = 1, grain: Float = 0.004f): SmallPicture {
        val r = Random(seed)
        fun at(x0: Float, y0: Float): Float {
            val x = x0 - hand
            val y = y0 - 0.6f * hand
            val inPerson = x - person in 24f..38f && y > 14f
            return when {
                inPerson -> if (y < 26f && x - person in 27f..35f) 0.55f else 0.08f + 0.02f * sin(x - person)
                (x - 52) * (x - 52) + (y - 8) * (y - 8) < 9 -> 1f
                x < 16 -> if ((y / 5).toInt() % 2 == 0) 0.3f else 0.18f
                else -> 0.4f - 0.004f * y
            }
        }
        // each point is the average of a small area, as edges are never sharp there
        return SmallPicture(64, 48, FloatArray(64 * 48) { i ->
            var s = 0f
            for (k in 0 until 400) s += at(i % 64 + (k % 20) / 20f, i / 64 + (k / 20) / 20f)
            minOf(1f, light * s / 400) + grain * r.nextGaussian().toFloat()
        })
    }

    @Test fun aRoomWhereNothingMovesIsStillInAShakingHand() {
        for (hand in listOf(0f, 0.05f, 0.15f, 0.2f)) for (grain in listOf(0.001f, 0.002f, 0.005f)) {
            val m = movement(room(grain = grain), room(hand, grain = grain, seed = 2))
            println("STILL hand $hand grain $grain: $m")
            assertTrue("hand $hand grain $grain: $m", Stillness(0.01f, m).still)
        }
        assertEquals("the camera changes its exposure", 0f, movement(room(), room(light = 0.85f, seed = 2)), 0.004f)
    }

    @Test fun someoneWhoMovesIsNoticed() {
        for (person in listOf(0.4f, 1f, 3f)) for (hand in listOf(0f, 0.15f)) for (grain in listOf(0.001f, 0.002f, 0.005f)) {
            val m = movement(room(grain = grain), room(hand, person, grain = grain, seed = 2))
            println("MOVES person $person hand $hand grain $grain: $m")
            assertFalse("person $person hand $hand grain $grain: $m", Stillness(0.01f, m).still)
        }
    }

    @Test fun onlyWhatIsKnownToBeStillCounts() {
        assertFalse(Stillness(null, 0f).still)
        assertFalse(Stillness(0.01f, null).still)
        assertFalse(Stillness(0.05f, 0f).still)
        assertFalse("a hand is never that calm", Stillness(0.012f, 0f).propped)
        assertTrue(Stillness(0.002f, 0f).propped)
        assertFalse(Stillness(0.002f, 0.1f).propped)
    }
}
