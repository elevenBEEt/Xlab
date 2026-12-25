package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Test

class EffortTest {
    private val unknown = Float.NaN

    @Test fun aCoolPhoneWorksFully() = assertEquals(Effort.FULL, effortFor(0, 0.5f, 35f, false))

    @Test fun missingReadingsDoNotSlowThePhone() = assertEquals(Effort.FULL, effortFor(0, unknown, unknown, false))

    @Test fun anySignOfWarmthMeansLess() {
        assertEquals(Effort.LESS, effortFor(2, unknown, unknown, false))
        assertEquals(Effort.LESS, effortFor(0, 0.9f, 35f, false))
        assertEquals(Effort.LESS, effortFor(0, unknown, 42f, false))
        assertEquals(Effort.LESS, effortFor(0, 0.5f, 35f, true))
    }

    @Test fun aHotPhoneDoesTheLeast() {
        assertEquals(Effort.LEAST, effortFor(3, unknown, unknown, false))
        assertEquals(Effort.LEAST, effortFor(0, unknown, 46f, false))
    }
}
