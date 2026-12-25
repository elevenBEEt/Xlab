package com.xlab.camera

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.xlab.camera.ui.CameraModel
import com.xlab.camera.ui.PhoneInput
import com.xlab.camera.ui.XlabApp
import com.xlab.camera.ui.XlabTheme
import com.xlab.core.camera.PhoneTilt
import com.xlab.core.settings.Keys

class MainActivity : ComponentActivity(), SensorEventListener {
    private val model by viewModels<CameraModel>()
    private val tilt = PhoneTilt()
    private var lean by mutableStateOf<Float?>(null)
    private val input = PhoneInput({ tilt.degrees }, { lean })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent {
            XlabTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) { XlabApp(model, input) }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val sensors = getSystemService(SensorManager::class.java)
        sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    override fun onPause() {
        getSystemService(SensorManager::class.java).unregisterListener(this)
        super.onPause()
    }

    override fun onSensorChanged(event: SensorEvent) {
        tilt.update(event.values[0], event.values[1], event.values[2])
        // in steps too small to see, so the line is not redrawn for nothing
        lean = tilt.lean?.let { Math.round(it * 3f) / 3f }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val handler = input.onVolumeKey
        if (isVolume(keyCode) && handler != null && takesVolume()) {
            if (event.repeatCount == 0) handler(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        if (isVolume(keyCode) && input.onVolumeKey != null && takesVolume()) true else super.onKeyUp(keyCode, event)

    private fun isVolume(keyCode: Int) = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    private fun takesVolume() = model.settings.value.text(Keys.VOLUME) != "volume"
}
