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

class MainActivity : ComponentActivity(), SensorEventListener {
    private val model by viewModels<CameraModel>()
    private val tilt = PhoneTilt()
    private var lean by mutableStateOf<Float?>(null)
    private val input = PhoneInput({ tilt.degrees })

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent {
            XlabTheme {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding()) { XlabApp(model, input, lean) }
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
        // whole tenths, so the screen is not redrawn for nothing
        lean = tilt.lean?.let { Math.round(it * 5f) / 5f }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val up = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP
        val handler = input.onVolumeKey
        if ((up || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) && handler != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (handler(up)) return true
            } else if (model.settings.value.text(com.xlab.core.settings.Keys.VOLUME) != "volume") {
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
