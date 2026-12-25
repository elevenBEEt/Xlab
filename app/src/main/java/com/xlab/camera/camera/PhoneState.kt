package com.xlab.camera.camera

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.xlab.core.NativeImage
import com.xlab.core.camera.Heat
import com.xlab.core.camera.heatFor
import kotlinx.coroutines.flow.MutableStateFlow

/** How the phone is doing right now. */
data class Condition(val heat: Heat, val batteryC: Float, val lowMemory: Boolean, val facts: String)

/** Watches heat and memory. A phone that is really hot works on its photos more slowly, but never makes them smaller or worse. */
class PhoneState(private val context: Context) {
    private val power = context.getSystemService(PowerManager::class.java)
    private val activities = context.getSystemService(ActivityManager::class.java)
    private var headroom = Float.NaN
    private var asked = -HEADROOM_EVERY_MS

    /** The latest reading. */
    val condition = MutableStateFlow(Condition(Heat.FINE, Float.NaN, false, "not read yet"))

    /** Reads everything anew and sets the pace of the work that is running and of all that follows. */
    @Synchronized
    fun read(): Condition {
        val status = runCatching { power.currentThermalStatus }.getOrDefault(0)
        // Android answers this only every ten seconds and gives no number when asked more often
        if (Build.VERSION.SDK_INT >= 30 && SystemClock.elapsedRealtime() - asked >= HEADROOM_EVERY_MS) {
            asked = SystemClock.elapsedRealtime()
            headroom = runCatching { power.getThermalHeadroom(0) }.getOrDefault(Float.NaN)
        }
        val battery = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
        }.getOrNull()?.takeIf { it > 0 }?.let { it / 10f } ?: Float.NaN
        val memory = ActivityManager.MemoryInfo().also { activities.getMemoryInfo(it) }
        val heat = heatFor(status, headroom, battery, condition.value.heat)
        if (NativeImage.available) NativeImage.pace(heat.threads, heat.gentle)
        return Condition(heat, battery, memory.lowMemory, "$heat, heat status $status, heat used $headroom, battery $battery C, free memory ${memory.availMem shr 20} MB${if (memory.lowMemory) " (low)" else ""}").also { condition.value = it }
    }

    companion object {
        const val HEADROOM_EVERY_MS = 10_500L
    }
}
