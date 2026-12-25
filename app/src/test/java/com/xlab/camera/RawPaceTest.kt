package com.xlab.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import com.xlab.camera.camera.quickly
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowCameraCharacteristics
import org.robolectric.shadow.api.Shadow

@RunWith(RobolectricTestRunner::class)
class RawPaceTest {
    private fun phone(edges: IntArray?, noises: IntArray?, tones: IntArray?, colors: IntArray?): CameraCharacteristics =
        ShadowCameraCharacteristics.newCameraCharacteristics().also {
            val s = Shadow.extract<ShadowCameraCharacteristics>(it)
            if (edges != null) s.set(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES, edges)
            if (noises != null) s.set(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES, noises)
            if (tones != null) s.set(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES, tones)
            if (colors != null) s.set(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES, colors)
        }

    /** The best polish may slow the camera down, the fast one may not. Off could change the sensor frames themselves. */
    @Test fun sensorFramesDoNotWaitForPolish() {
        val all = intArrayOf(0, 1, 2)
        assertEquals(
            mapOf(
                CaptureRequest.EDGE_MODE to CaptureRequest.EDGE_MODE_FAST,
                CaptureRequest.NOISE_REDUCTION_MODE to CaptureRequest.NOISE_REDUCTION_MODE_FAST,
                CaptureRequest.TONEMAP_MODE to CaptureRequest.TONEMAP_MODE_FAST,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE to CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_FAST,
            ),
            quickly(phone(all, all, all, all)),
        )
    }

    @Test fun nothingIsAskedThatTheCameraDoesNotOffer() {
        assertEquals(mapOf(CaptureRequest.TONEMAP_MODE to CaptureRequest.TONEMAP_MODE_FAST), quickly(phone(intArrayOf(0, 2), null, intArrayOf(1, 2), intArrayOf(0))))
    }
}
