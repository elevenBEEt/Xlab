package com.xlab.core.save

import org.junit.Assert.assertEquals
import org.junit.Test

class OrientationTest {
    @Test fun portrait() = assertEquals(90, uprightRotation(90, 0))
    @Test fun rotatedRight() = assertEquals(180, uprightRotation(90, 90))
    @Test fun rotatedLeft() = assertEquals(0, uprightRotation(90, 270))
    @Test fun theFrontCameraTurnsTheOtherWay() =
        assertEquals(listOf(270, 180, 90, 0), listOf(0, 90, 180, 270).map { uprightRotation(270, it, front = true) })
}
