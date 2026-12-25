package com.xlab.core.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AimTest {
    private val none: Aim? = null

    @Test fun aTapEndsByItselfAndAHoldDoesNot() {
        val tapped = none.after(AimEvent.Tap(0.2f, 0.3f))
        assertEquals(Aim(0.2f, 0.3f, false), tapped)
        assertNull(tapped.after(AimEvent.Timeout))
        val held = none.after(AimEvent.Hold(0.2f, 0.3f))
        assertEquals(Aim(0.2f, 0.3f, true), held)
        assertEquals(held, held.after(AimEvent.Timeout))
    }

    @Test fun nothingStaysLockedByAccident() {
        val held = Aim(0.5f, 0.5f, true)
        assertNull(held.after(AimEvent.ModeChange))
        assertNull(held.after(AimEvent.Leave))
        assertEquals(Aim(0.1f, 0.1f, false), held.after(AimEvent.Tap(0.1f, 0.1f)))
        assertEquals(Aim(0.1f, 0.1f, true), held.after(AimEvent.Hold(0.1f, 0.1f)))
    }
}
