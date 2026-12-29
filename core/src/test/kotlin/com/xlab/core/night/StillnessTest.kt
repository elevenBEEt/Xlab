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

    /** A plain wall with a [lamp] so many times as bright as white, [wide] points across, and a [size] points wide thing at [at]. */
    private fun wall(lamp: Float, seed: Long, light: Float = 1f, at: Int? = null, size: Int = 2, wide: Float = 10f): SmallPicture {
        val r = Random(seed)
        return SmallPicture(48, 64, FloatArray(48 * 64) { i ->
            val x = i % 48
            val y = i / 48
            // a point of the small picture is the average of many of the live one, each of which can only be white
            val lit = (0 until 64).count { hypot(x + it % 8 / 8f - 36.5f, y + it / 8 / 8f - 16.5f) < wide / 2 } / 64f
            val there = when {
                at != null && x in at until at + size && y in 40 until 40 + size -> 0.1f
                x < 12 -> 0.2f
                else -> 0.4f
            }
            lit * min(1f, light * lamp) + (1 - lit) * light * there + 0.002f * r.nextGaussian().toFloat()
        }, seed * 100_000_000)
    }

    @Test fun aLampInThePictureIsNoMovementWhenTheCameraChangesItsExposure() {
        for (lamp in listOf(0.9f, 1.2f, 4f)) for (light in listOf(0.95f, 1.05f, 0.9f, 0.8f, 0.7f)) for (wide in listOf(4.5f, 10f, 17f, 30f)) {
            // one that is only just white gets darker as well
            if (light < 0.9f && lamp < 4f) continue
            val n = (0L until 8L).count { Stillness(0.01f, movement(wall(lamp, 2 * it, wide = wide), wall(lamp, 2 * it + 1, light, wide = wide), 0.01f)).still }
            assertTrue("lamp $lamp light $light wide $wide: still in $n of 8", n >= 7) // was 0 for lamps that are as white as can be
        }
    }

    @Test fun aLampThatGoesOutIsNoticed() {
        for (wide in listOf(4.5f, 10f, 17f)) assertTrue("$wide wide", (0L until 8L).none { Stillness(0.01f, movement(wall(4f, 2 * it, wide = wide), wall(0.3f, 2 * it + 1, wide = wide), 0.01f)).still })
    }

    /** Also while the exposure changes. What appears all at once fits no shift. */
    @Test fun whatAppearsOrMovesIsNoticed() {
        for ((lamp, wide) in listOf(0.4f to 10f, 4f to 10f, 4f to 30f)) for (light in listOf(1f, 0.95f, 0.85f)) for (size in listOf(3, 5, 8, 14)) {
            val comes = (0L until 8L).count { Stillness(0.01f, movement(wall(lamp, 2 * it, wide = wide), wall(lamp, 2 * it + 1, light, 14, size, wide), 0.01f)).still }
            val moves = (0L until 8L).count { Stillness(0.01f, movement(wall(lamp, 2 * it, 1f, 14, size, wide), wall(lamp, 2 * it + 1, light, 15, size, wide), 0.01f)).still }
            assertTrue("lamp $lamp, $wide wide, light $light size $size: still in $comes and $moves of 8", comes == 0 && moves == 0)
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

    private fun night(lit: (Int, Int) -> Float) = SmallPicture(48, 64, FloatArray(48 * 64) { lit(it % 48, it / 48) })

    @Test fun aStreetLampIsALamp() = assertTrue(lampIn(night { x, y -> if (hypot(x - 30f, y - 12f) < 2f) 1f else 0.05f }))

    @Test fun aLampOfTwoPointsIsALamp() = assertTrue(lampIn(night { x, y -> if (y == 20 && (x == 10 || x == 11)) 0.96f else 0.1f }))

    @Test fun oneBrightPointIsNoLamp() = assertFalse(lampIn(night { x, y -> if (x == 10 && y == 20) 1f else 0.1f }))

    /** A lit sign or a pale shirt is bright, but far from white. */
    @Test fun aLitSignIsNoLamp() = assertFalse(lampIn(night { x, y -> if (x in 20..24 && y in 10..14) 0.85f else 0.05f }))

    @Test fun aDarkStreetIsNoLamp() = assertFalse(lampIn(night { x, _ -> 0.05f + 0.8f * x / 48f }))

    @Test fun aWhiteWallOrABrightSkyIsNoLamp() = assertFalse(lampIn(night { _, y -> if (y < 24) 1f else 0.3f }))
}
