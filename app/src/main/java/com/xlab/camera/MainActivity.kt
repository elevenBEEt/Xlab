package com.xlab.camera

import android.os.Bundle
import android.view.OrientationEventListener
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import com.xlab.camera.ui.MainScreen

class MainActivity : ComponentActivity() {
    /** How far the phone is turned from upright, in steps of 90 degrees. */
    private var deviceDegrees = 0
    private lateinit var orientation: OrientationEventListener

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        orientation = object : OrientationEventListener(this) {
            override fun onOrientationChanged(degrees: Int) {
                if (degrees != ORIENTATION_UNKNOWN) deviceDegrees = (degrees + 45) / 90 * 90 % 360
            }
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    androidx.compose.foundation.layout.Box(Modifier.safeDrawingPadding()) {
                        MainScreen { deviceDegrees }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        orientation.enable()
    }

    override fun onPause() {
        orientation.disable()
        super.onPause()
    }
}
