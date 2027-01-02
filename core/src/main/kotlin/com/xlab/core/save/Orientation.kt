package com.xlab.core.save

/** Clockwise degrees a photo must be turned to stand upright. A [front] camera sees the phone turn the other way. */
fun uprightRotation(sensorOrientation: Int, deviceDegrees: Int, front: Boolean = false): Int =
    (sensorOrientation + (if (front) -deviceDegrees else deviceDegrees) + 360) % 360
