package com.xlab.core.render

import kotlin.math.ceil
import kotlin.math.floor

/** A part of a finished picture, each side from 0 to 1. */
data class Part(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    /** With [by] of its size more on each side, so a small move shows nothing missing. */
    fun wider(by: Float): Part {
        val w = (right - left) * by
        val h = (bottom - top) * by
        return Part(maxOf(0f, left - w), maxOf(0f, top - h), minOf(1f, right + w), minOf(1f, bottom + h))
    }

    /** The pixels of a [frame] with this [border] that lie in it, counted from the corner of the frame. Null when only border does. */
    fun pixels(frame: Frame, border: Int): Frame? {
        val w = frame.width + 2 * border
        val h = frame.height + 2 * border
        val x0 = (floor(left * w).toInt() - border).coerceIn(0, frame.width)
        val y0 = (floor(top * h).toInt() - border).coerceIn(0, frame.height)
        val x1 = (ceil(right * w).toInt() - border).coerceIn(0, frame.width)
        val y1 = (ceil(bottom * h).toInt() - border).coerceIn(0, frame.height)
        return if (x1 > x0 && y1 > y0) Frame(x0, y0, x1 - x0, y1 - y0) else null
    }

    companion object {
        /** Where [pixels] of a [frame] with this [border] lie in the finished picture. */
        fun of(pixels: Frame, frame: Frame, border: Int): Part {
            val w = frame.width + 2f * border
            val h = frame.height + 2f * border
            return Part((pixels.x + border) / w, (pixels.y + border) / h, (pixels.x + pixels.width + border) / w, (pixels.y + pixels.height + border) / h)
        }
    }
}
