package com.xlab.camera.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.xlab.core.camera.Heat
import kotlin.math.roundToInt

private fun degrees(batteryC: Float) = if (batteryC.isNaN()) "" else ", ${batteryC.roundToInt()} °C"

/** The small sign that stays on the camera screen while the phone is hot. */
fun heatSign(heat: Heat, batteryC: Float): String? = when (heat) {
    Heat.FINE -> null
    Heat.HOT -> "Phone is hot${degrees(batteryC)}"
    Heat.VERY_HOT -> "Phone is very hot${degrees(batteryC)}"
}

/** Pops up once each time the phone gets too hot. */
@Composable
fun HeatWarning(heat: Heat, batteryC: Float, close: () -> Unit) = AlertDialog(
    onDismissRequest = close, containerColor = Raised,
    title = { Text(heatSign(heat, batteryC).orEmpty()) },
    text = {
        Text(
            if (heat == Heat.VERY_HOT) "Let it rest for a few minutes, out of the sun and out of its case. You can keep taking photos at full quality, but finishing them now takes much longer."
            else "Your photos keep their full size and quality. Finishing them takes a bit longer until the phone has cooled down.",
            color = Quiet,
        )
    },
    confirmButton = { TextAction("Got it", onClick = close) },
)
