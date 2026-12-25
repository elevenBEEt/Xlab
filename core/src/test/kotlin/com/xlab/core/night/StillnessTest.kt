package com.xlab.core.night

import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StillnessTest {
    /** Head and shoulders, in points of a picture 48 wide. */
    private class Someone(val middle: Float, val head: Float, val top: Float, val shirt: Float)

    private val people = mapOf(
        "dark shirt" to Someone(24f, 6f, 16f, 0.06f), "shirt like the wall" to Someone(24f, 6f, 16f, 0.32f),
        "far away" to Someone(30f, 3f, 28f, 0.06f), "close up" to Someone(24f, 14f, 10f, 0.1f), "nobody" to null,
    )

    /** [moved] is how far [who] and [hand] how far everything has moved, in points of about 64 pixels of a photo. */
    private fun room(who: Someone?, moved: Float, hand: Float, grain: Float, seed: Long, light: Float = 1f): SmallPicture {
        val r = Random(seed)
        fun at(x0: Float, y0: Float): Float {
            val x = x0 - hand
            val y = y0 - 0.6f * hand
            if (who != null) {
                val px = x - moved - who.middle
                val py = y - who.top - who.head
                if (hypot(px / (who.head * 0.8f), py / who.head) < 1) return when {
                    py < -who.head * 0.5f -> 0.06f
                    hypot(abs(px) - who.head * 0.3f, py) < who.head * 0.12f -> 0.15f
                    else -> 0.5f - 0.08f * px / who.head
                }
                if (py > who.head && abs(px) < min(who.head * 2.2f, who.head + (py - who.head) * 1.5f)) return who.shirt + 0.01f * sin(px * 2)
            }
            return if (x < 10 && (y / 6).toInt() % 2 == 0) 0.3f else 0.38f - 0.002f * y
        }
        return SmallPicture(48, 64, FloatArray(48 * 64) { i ->
            var s = 0f
            for (q in 0 until 64) s += at(i % 48 + (q % 8 + 0.5f) / 8, i / 48 + (q / 8 + 0.5f) / 8)
            light * s / 64 + grain * r.nextGaussian().toFloat()
        }, seed * 100_000_000)
    }

    /** In how many of 16 pairs of pictures, a tenth of a second apart, everything counts as still. */
    private fun still(who: Someone?, moved: Float, hand: Float, light: Float = 1f): Int = listOf(0.002f, 0.005f).sumOf { grain ->
        (0L until 8L).count {
            val shake = if (hand == 0f) 0.003f else 0.018f
            Stillness(shake, movement(room(who, 0f, 0f, grain, 2 * it), room(who, moved, hand, grain, 2 * it + 1, light), shake)).still
        }
    }

    @Test fun whoHoldsStillIsStillInACalmHand() {
        for ((name, who) in people) for (hand in listOf(0f, 0.07f)) {
            val n = still(who, 0f, hand)
            println("STILL $name hand $hand: $n of 16")
            assertTrue("$name hand $hand: $n of 16", n >= 14)
        }
        assertTrue("the camera changes its exposure", still(people["dark shirt"], 0f, 0f, light = 0.85f) >= 14)
    }

    /** 19 pixels in the time a long frame takes: turning the head, or shifting one's weight. */
    @Test fun someoneWhoMovesSlowlyIsNoticed() {
        for ((name, who) in people) if (who != null) for (hand in listOf(0f, 0.07f)) {
            println("MOVES $name hand $hand: 13 px still in ${still(who, 0.2f, hand)} of 16")
            for (moved in listOf(0.3f, 0.5f, 1f, 3f)) assertTrue("$name moved $moved hand $hand", still(who, moved, hand) == 0)
        }
    }

    @Test fun onlyWhatIsKnownToBeStillCounts() {
        assertFalse(Stillness(null, 0f).still)
        assertFalse(Stillness(0.01f, null).still)
        assertFalse(Stillness(0.05f, 0f).still)
        assertFalse("a hand is never that calm", Stillness(0.012f, 0f).propped)
        assertTrue(Stillness(0.002f, 0f).propped)
        // the longer the shutter, the slower things have to be
        assertTrue(Stillness(0.002f, 60f).still)
        assertFalse(Stillness(0.002f, 60f).propped)
        assertFalse(Stillness(0.002f, 100f).still)
    }
}
