package com.xlab.core.camera

import com.xlab.core.face.Area

/** So many pixels of a photo, 4080 long, a radian is wide. */
private const val RADIAN = 2900f / 4080f

/** A face from cheek to cheek, in meters. */
private const val FACE = 0.15f

/** The skin in the middle of a [face] the camera reports, without hair and what is behind. */
fun skinOf(face: Area): Area {
    val x = (face.right - face.left) * 0.2f
    val y = (face.bottom - face.top) * 0.2f
    return Area(face.left + x, face.top + y, face.right - x, face.bottom - y)
}

/** How near a [face] is, in diopters, going by its size. [aspect] is the long side of the picture divided by the short one. */
fun nearnessOf(face: Area, zoom: Float, aspect: Float = 4f / 3f): Float =
    // a face is higher than wide, however the phone is held
    minOf(face.right - face.left, (face.bottom - face.top) / aspect) / (RADIAN * zoom * FACE)

/**
 * Whether a lens focused at [lens] diopters misses a face that is [near] by its size. That is only a guess, as heads differ, so the two
 * have to be far apart. In 37 photos that were sharp enough the lens stood at 0.43 to 1.71 times the guess, and at 3.2 in a blurred one.
 */
fun misses(lens: Float?, near: Float): Boolean = lens != null && kotlin.math.abs(lens - near) > 1f && (lens > 2 * near || lens < near / 3)
