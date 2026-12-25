package com.xlab.camera.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.xlab.core.night.SmallPicture
import com.xlab.core.night.Stillness
import com.xlab.core.night.movement
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** How fast the phone turned lately, in radians per second. */
class Shake {
    private val seen = ArrayDeque<Pair<Long, Float>>()

    @Synchronized fun add(timeNs: Long, x: Float, y: Float, z: Float) {
        seen += timeNs to x * x + y * y + z * z
        while (timeNs - seen.first().first > WINDOW_NS) seen.removeFirst()
    }

    /** Null until there is enough to go by. */
    @Synchronized fun now(): Float? = if (seen.size < 4) null else sqrt(seen.map { it.second }.average().toFloat())

    private companion object {
        const val WINDOW_NS = 90_000_000L
    }
}

/** Two tiny live pictures are taken this far apart, about as long as a frame for things that hold still. */
private const val APART_MS = 80L

/**
 * Looks whether phone and scene are still, up to [waitMs] for the hand to calm down after pressing the button. [peek] gives a tiny copy
 * of the next live picture, or null. [seen] hears about every look.
 */
suspend fun stillness(waitMs: Long, shake: () -> Float?, seen: (Stillness) -> Unit = {}, peek: suspend () -> SmallPicture?): Stillness {
    var last = Stillness(null, null)
    withTimeoutOrNull(waitMs) {
        var before = peek() ?: return@withTimeoutOrNull
        while (true) {
            delay(APART_MS)
            val after = peek() ?: return@withTimeoutOrNull
            val turning = shake()
            last = Stillness(turning, movement(before, after, turning ?: 0f))
            seen(last)
            if (last.still) return@withTimeoutOrNull
            before = after
        }
    }
    return last
}

/** The sensor for turning, which only runs while [block] does. */
suspend fun <T> withGyroscope(context: Context, block: suspend (() -> Float?) -> T): T {
    val sensors = context.getSystemService(SensorManager::class.java)
    val shake = Shake()
    val listener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) = shake.add(e.timestamp, e.values[0], e.values[1], e.values[2])
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
    try {
        return block(shake::now)
    } finally {
        sensors.unregisterListener(listener)
    }
}
