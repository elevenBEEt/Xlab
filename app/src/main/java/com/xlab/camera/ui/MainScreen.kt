package com.xlab.camera.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xlab.camera.Diagnostics
import com.xlab.camera.camera.BurstCapture
import com.xlab.camera.camera.CameraController
import com.xlab.camera.camera.CameraState
import com.xlab.camera.camera.StillCapture
import com.xlab.camera.camera.buildDeviceReport
import com.xlab.camera.shareText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

@Composable
fun MainScreen(deviceDegrees: () -> Int) {
    val context = LocalContext.current
    val camera = remember { CameraController(context.applicationContext) }
    val stills = remember { StillCapture(context.applicationContext, camera) }
    val bursts = remember { BurstCapture(context.applicationContext, camera) }
    val state by camera.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var surface by remember { mutableStateOf<Surface?>(null) }
    var granted by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var showReport by rememberSaveable { mutableStateOf(false) }
    // Asking on every resume would loop: the permission dialog itself pauses and resumes the screen
    var asked by rememberSaveable { mutableStateOf(false) }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it
        if (!it) camera.state.value = CameraState.Denied
    }

    // Also picks up a permission granted in system settings
    LifecycleResumeEffect(surface, granted, showReport) {
        granted = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val target = surface
        if (!showReport) {
            if (granted) {
                if (target != null) camera.open(target)
            } else if (!asked) {
                asked = true
                ask.launch(Manifest.permission.CAMERA)
            } else {
                camera.state.value = CameraState.Denied
            }
        }
        onPauseOrDispose { camera.close() }
    }

    if (showReport) {
        BackHandler { showReport = false }
        DeviceScreen(remember { buildDeviceReport(camera.characteristics) }) { showReport = false }
        return
    }

    fun run(name: String, block: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                block()
            } catch (e: TimeoutCancellationException) {
                Diagnostics.log("$name timed out", e)
                message = "$name failed: the camera did not answer"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Diagnostics.log("$name failed", e)
                message = "$name failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f), contentAlignment = Alignment.Center) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { viewContext ->
                    TextureView(viewContext).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                                val size = camera.previewSize
                                t.setDefaultBufferSize(size.width, size.height)
                                surface = Surface(t)
                            }

                            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {
                                val size = camera.previewSize
                                t.setDefaultBufferSize(size.width, size.height)
                            }

                            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                                camera.close()
                                surface = null
                                return true
                            }

                            override fun onSurfaceTextureUpdated(t: SurfaceTexture) = Unit
                        }
                    }
                },
            )
            val problem = when (val s = state) {
                CameraState.Denied -> "Xlab needs the camera permission. Allow it in the phone's app settings, or try again."
                is CameraState.Error -> s.message
                else -> null
            }
            if (problem != null) {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(problem)
                    Button(onClick = {
                        if (!granted) ask.launch(Manifest.permission.CAMERA) else surface?.let(camera::open)
                    }) { Text("Try again") }
                }
            }
        }
        Text(message, Modifier.padding(12.dp))
        val ready = state == CameraState.Ready && !busy
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(enabled = ready, onClick = {
                run("Compare") { stills.compare(deviceDegrees()) { message = it } }
            }) { Text("Compare") }
            Button(enabled = ready, onClick = {
                run("Record burst") { bursts.record(deviceDegrees()) { message = it } }
            }) { Text("Record burst") }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(enabled = !busy, onClick = { showReport = true }) { Text("My phone") }
            TextButton(onClick = { context.shareText("Xlab log", Diagnostics.read()) }) { Text("Share log") }
        }
    }
}
