package com.xlab.camera

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import com.xlab.camera.camera.PhoneState
import com.xlab.core.camera.Effort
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

    @Test fun aWarmBatteryMeansLessWork() {
        battery(352)
        assertEquals(Effort.FULL, PhoneState(app).read().effort)
        battery(423)
        val warm = PhoneState(app).read()
        assertEquals(Effort.LESS, warm.effort)
        assertTrue(warm.facts, "battery 42.3 C" in warm.facts)
    }

    @Test fun aHotPhoneMeansTheLeast() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setCurrentThermalStatus(PowerManager.THERMAL_STATUS_SEVERE)
        val hot = PhoneState(app).read()
        assertEquals(Effort.LEAST, hot.effort)
        // Photo mode stays at 12 MP however hot the phone is, so heat must not look like a lack of memory
        assertFalse(hot.lowMemory)
    }

    @Test fun shortMemoryIsReportedOnItsOwn() {
        shadowOf(app.getSystemService(ActivityManager::class.java)).setMemoryInfo(ActivityManager.MemoryInfo().apply { lowMemory = true })
        assertTrue(PhoneState(app).read().lowMemory)
    }
}
