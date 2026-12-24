package com.xlab.core.save

/** Clockwise degrees a back-camera photo must be turned to stand upright. */
fun uprightRotation(sensorOrientation: Int, deviceDegrees: Int): Int =
    (sensorOrientation + deviceDegrees + 360) % 360
