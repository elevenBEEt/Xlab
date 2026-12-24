package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneTiltTest {
    private fun at(x: Float, y: Float, z: Float) = PhoneTilt().apply { repeat(60) { update(x, y, z) } }

    @Test fun uprightIsStraight() = at(0f, 9.8f, 0f).let { assertEquals(0, it.degrees); assertEquals(0f, it.lean!!, 0.01f) }
    // left edge up: turned a quarter clockwise... the x axis points up when the phone lies on its left side
    @Test fun turnedLeft() = assertEquals(270, at(9.8f, 0f, 0f).degrees)
    @Test fun turnedRight() = assertEquals(90, at(-9.8f, 0f, 0f).degrees)
    @Test fun upsideDown() = assertEquals(180, at(0f, -9.8f, 0f).degrees)
    @Test fun smallLeanClockwiseIsPositive() = assertEquals(5f, at(-0.854f, 9.76f, 0f).lean!!, 0.1f)
    @Test fun flatHasNoLevelAndKeepsTheLastDirection() {
        val t = at(-9.8f, 0f, 0f)
        repeat(60) { t.update(0f, 0.2f, 9.8f) }
        assertNull(t.lean); assertEquals(90, t.degrees)
    }
}
