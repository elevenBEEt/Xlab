package com.xlab.camera

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.camera.PhoneState
import com.xlab.core.camera.Heat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class PhoneStateTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Suppress("DEPRECATION")
    private fun battery(tenths: Int) = app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_TEMPERATURE, tenths))

    @Test fun onlyRealHeatCounts() {
        battery(412)
        assertEquals(Heat.FINE, PhoneState(app).read().heat)
        battery(456)
        val phone = PhoneState(app)
        val hot = phone.read()
        assertEquals(Heat.HOT, hot.heat)
        assertTrue(hot.facts, "battery 45.6 C" in hot.facts)
        assertEquals(hot, phone.condition.value)
        battery(446)
        assertEquals("a little cooler is not cool", Heat.HOT, phone.read().heat)
        battery(420)
        assertEquals(Heat.FINE, phone.read().heat)
    }

    @Test fun heatDoesNotLookLikeALackOfMemory() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        val hot = PhoneState(app).read()
        assertEquals(Heat.HOT, hot.heat)
        // a lack of memory is the only reason left to take a smaller photo
        assertFalse(hot.lowMemory)
    }

    @Test fun shortMemoryIsReportedOnItsOwn() {
        shadowOf(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(ActivityManager.MemoryInfo().apply { lowMemory = true })
        assertTrue(PhoneState(app).read().lowMemory)
    }
}
