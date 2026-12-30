package com.xlab.core.render

import com.xlab.core.NativeImage
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** How a photo is cut and turned. */
data class Edit(
    /** Quarter turns clockwise. */
    val quarter: Int = 0,
    /** Degrees clockwise, up to 15 either way. */
    val angle: Float = 0f,
    /** Width to height, as in the settings, "full" for that of the original, or "free" for any. */
    val shape: String = "4:3",
    val zoom: Float = 1f,
    /** The middle of the cut, 0 to 1. */
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    /** What [Warp] does, each from -1 to 1 but [scale]. */
    val vertical: Float = 0f,
    val horizontal: Float = 0f,
    val distortion: Float = 0f,
    val aspect: Float = 0f,
    val scale: Float = 1f,
    val shiftX: Float = 0f,
    val shiftY: Float = 0f,
    /** Cuts away corners that would be empty. */
    val fill: Boolean = true,
    /** How much of the turned picture is kept where [shape] is "free". [zoom] is 1 then. */
    val wide: Float = 1f,
    val high: Float = 1f,
) {
    /** More than turning. */
    val warped get() = vertical != 0f || horizontal != 0f || distortion != 0f || aspect != 0f || scale != 1f || shiftX != 0f || shiftY != 0f || !fill && angle != 0f

    fun straight() = copy(angle = 0f, vertical = 0f, horizontal = 0f, distortion = 0f, aspect = 0f, scale = 1f, shiftX = 0f, shiftY = 0f, fill = true)

    /** All of the turned picture. */
    fun whole() = copy(shape = "full", zoom = 1f, x = 0.5f, y = 0.5f, wide = 1f, high = 1f)

    /** The part to keep of the turned picture, which has this [width] and [height]. */
    fun frame(width: Int, height: Int): Frame {
        val most = most(width, height)
        val z = zoom.coerceIn(1f, MOST_ZOOM)
        val w = ((if (free) wide * width else most.width / z).toInt() and 1.inv()).coerceAtLeast(2)
        val h = ((if (free) high * height else most.height / z).toInt() and 1.inv()).coerceAtLeast(2)
        return Frame((x * width - w / 2f).toInt().coerceIn(0, width - w), (y * height - h / 2f).toInt().coerceIn(0, height - h), w, h)
    }

    private val free get() = shape == "free"

    /** The largest frame of this shape. */
    private fun most(width: Int, height: Int) = if (shape == "full" || free) Frame(0, 0, width and 1.inv(), height and 1.inv()) else frameFor(width, height, shape)

    /** The same as [frame] in parts of the picture, before it is rounded to pixels. */
    fun box(width: Int, height: Int): Box {
        val most = most(width, height)
        val z = zoom.coerceIn(1f, MOST_ZOOM)
        val w = if (free) wide else most.width / z / width
        val h = if (free) high else most.height / z / height
        val cx = x.coerceIn(w / 2, 1f - w / 2)
        val cy = y.coerceIn(h / 2, 1f - h / 2)
        return Box(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
    }

    /** The same frame, but from now on of any shape. */
    fun freed(width: Int, height: Int) = if (free) this else box(width, height).let { copy(shape = "free", zoom = 1f, x = it.x, y = it.y, wide = it.width, high = it.height) }

    /** Another [shape]. After a free one it is as large as fits into that, in the same place. */
    fun shaped(shape: String, width: Int, height: Int): Edit {
        if (shape == "free") return freed(width, height)
        if (!free) return copy(shape = shape)
        val next = copy(shape = shape, zoom = 1f, wide = 1f, high = 1f)
        val most = next.box(width, height)
        return next.copy(zoom = maxOf(most.width / wide, most.height / high).coerceIn(1f, MOST_ZOOM))
    }

    /** With the middle of the frame at [x] and [y], or as close as it can be. */
    fun placed(x: Float, y: Float, width: Int, height: Int) = box(width, height).let { copy(x = x.coerceIn(it.width / 2, 1f - it.width / 2), y = y.coerceIn(it.height / 2, 1f - it.height / 2)) }

    /**
     * After a corner or a side of the frame was pulled to [px] and [py]. [right] and [down] say which: -1 is left or top, 1 is right or
     * bottom, 0 neither. What lies opposite stays where it is. A corner keeps the shape unless it is free, and a side makes it free.
     */
    fun pulled(right: Int, down: Int, px: Float, py: Float, width: Int, height: Int): Edit {
        val b = box(width, height)
        val least = 1f / MOST_ZOOM
        if (free || right == 0 || down == 0) {
            // closest in, another shape than that of the photo is narrower than a sixth of it already
            val across = minOf(least, b.width)
            val along = minOf(least, b.height)
            val left = if (right < 0) px.coerceIn(0f, maxOf(0f, b.right - across)) else b.left
            val top = if (down < 0) py.coerceIn(0f, maxOf(0f, b.bottom - along)) else b.top
            val end = if (right > 0) px.coerceIn(minOf(1f, b.left + across), 1f) else b.right
            val bottom = if (down > 0) py.coerceIn(minOf(1f, b.top + along), 1f) else b.bottom
            return copy(shape = "free", zoom = 1f, x = (left + end) / 2, y = (top + bottom) / 2, wide = end - left, high = bottom - top)
        }
        val most = most(width, height)
        val w = most.width / width.toFloat()
        val h = most.height / height.toFloat()
        val ax = if (right > 0) b.left else b.right
        val ay = if (down > 0) b.top else b.bottom
        // no further than the edge of the picture, on the side that ends first
        val room = minOf(1f, (if (right > 0) 1f - ax else ax) / w, (if (down > 0) 1f - ay else ay) / h)
        val size = maxOf((px - ax) * right / w, (py - ay) * down / h).coerceIn(minOf(least, room), room)
        return copy(zoom = (1f / size).coerceIn(1f, MOST_ZOOM), x = ax + right * size * w / 2, y = ay + down * size * h / 2)
    }

    /** One more quarter turn clockwise. The frame stays around the same things. */
    fun quarterTurned() = copy(quarter = (quarter + 1) % 4, x = 1f - y, y = x, wide = high, high = wide)

    companion object {
        const val MOST_ZOOM = 6f

        /** The narrowest free frame that is read again: less than any shape has at [MOST_ZOOM], also in a very long photo. */
        const val LEAST = 0.001f
    }
}

/** A frame in parts of the picture it lies in. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val x get() = (left + right) / 2
    val y get() = (top + bottom) / 2
}

/** How large [turned] makes a picture. */
fun turnedSize(width: Int, height: Int, quarter: Int, angle: Float): Pair<Int, Int> {
    val w = if (quarter % 2 == 0) width else height
    val h = if (quarter % 2 == 0) height else width
    if (angle == 0f) return w to h
    val a = Math.toRadians(angle.toDouble())
    val less = (cos(a) + abs(sin(a)) * maxOf(w / h.toDouble(), h / w.toDouble()))
    return ((w / less).toInt() and 1.inv()) to ((h / less).toInt() and 1.inv())
}

/** Turned by [quarter] quarters and [angle] degrees, clockwise. After a slant the largest part of the same shape without empty corners is left. */
fun turned(src: PackedImage, quarter: Int, angle: Float, native: Boolean = NativeImage.available): PackedImage = slanted(quarters(src, quarter and 3), angle, native)

/** How large a picture is after all of [cut] but its frame. */
fun turnedSize(width: Int, height: Int, cut: Edit): Pair<Int, Int> =
    if (cut.warped) Warp(cut, width, height).size else turnedSize(width, height, cut.quarter, cut.angle)

/** Turned, straightened and bent as in [cut]. */
fun turned(src: PackedImage, cut: Edit, native: Boolean = NativeImage.available): PackedImage {
    if (!cut.warped) return turned(src, cut.quarter, cut.angle, native)
    val upright = quarters(src, cut.quarter and 3)
    val warp = Warp(cut, src.width, src.height)
    val (w, h) = warp.size
    val out = PackedImage(w, h)
    if (native) {
        NativeImage.warp(upright.data, upright.width, upright.height, warp.m, warp.bend, if (cut.fill) 1 else 0, out.data, w, h)
        return out
    }
    parallelChunks(h, 16) { from, until ->
        val k = FloatArray(8)
        val at = FloatArray(2)
        for (y in from until until) for (x in 0 until w) {
            warp.back((x + 0.5f - w / 2f) / warp.half, (y + 0.5f - h / 2f) / warp.half, at)
            val sx = at[0] * warp.half + upright.width / 2f - 0.5f
            val sy = at[1] * warp.half + upright.height / 2f - 0.5f
            val outside = !(sx >= -0.5f && sy >= -0.5f && sx <= upright.width - 0.5f && sy <= upright.height - 0.5f)
            out.data[y * w + x] = if (outside && !cut.fill) 0 else sampled(upright, sx.coerceIn(-1f, upright.width.toFloat()), sy.coerceIn(-1f, upright.height.toFloat()), k)
        }
    }
    return out
}

/** Between four by four pixels. */
private fun sampled(p: PackedImage, sx: Float, sy: Float, k: FloatArray): Int {
    val x0 = floor(sx).toInt()
    val y0 = floor(sy).toInt()
    weights(sx - x0, k, 0)
    weights(sy - y0, k, 4)
    var r = 0f
    var g = 0f
    var b = 0f
    for (j in 0..3) {
        val line = (y0 - 1 + j).coerceIn(0, p.height - 1) * p.width
        for (i in 0..3) {
            val v = p.data[line + (x0 - 1 + i).coerceIn(0, p.width - 1)]
            val f = k[i] * k[4 + j]
            r += f * (v ushr 20)
            g += f * (v shr 10 and 1023)
            b += f * (v and 1023)
        }
    }
    fun level(v: Float) = (v + 0.5f).toInt().coerceIn(0, 1023)
    return level(r) shl 20 or (level(g) shl 10) or level(b)
}

private fun quarters(p: PackedImage, quarter: Int): PackedImage {
    if (quarter == 0) return p
    val w = if (quarter == 2) p.width else p.height
    val h = if (quarter == 2) p.height else p.width
    val out = PackedImage(w, h)
    parallelChunks(h, 32) { from, until ->
        // in small squares, as reading a whole column at once would fetch every row of the picture from memory for each line
        for (left in 0 until w step 32) for (y in from until until) {
            val start = when (quarter) { 1 -> (p.height - 1) * p.width + y; 2 -> (p.height - 1 - y) * p.width + p.width - 1; else -> p.width - 1 - y }
            val step = when (quarter) { 1 -> -p.width; 2 -> -1; else -> p.width }
            for (x in left until minOf(left + 32, w)) out.data[y * w + x] = p.data[start + x * step]
        }
    }
    return out
}

/** Weights of four pixels in a row for a place [t] of the way from the second to the third (Catmull and Rom). */
private fun weights(t: Float, o: FloatArray, at: Int) {
    o[at] = ((-0.5f * t + 1f) * t - 0.5f) * t
    o[at + 1] = (1.5f * t - 2.5f) * t * t + 1f
    o[at + 2] = ((-1.5f * t + 2f) * t + 0.5f) * t
    o[at + 3] = (0.5f * t - 0.5f) * t * t
}

private fun slanted(p: PackedImage, angle: Float, native: Boolean): PackedImage {
    if (angle == 0f) return p
    val a = Math.toRadians(angle.toDouble())
    val c = cos(a).toFloat()
    val s = sin(a).toFloat()
    val (w, h) = turnedSize(p.width, p.height, 0, angle)
    val out = PackedImage(w, h)
    if (native) {
        NativeImage.slant(p.data, p.width, p.height, c, s, out.data, w, h)
        return out
    }
    parallelChunks(h, 16) { from, until ->
        val k = FloatArray(8)
        for (y in from until until) for (x in 0 until w) {
            val dx = x + 0.5f - w / 2f
            val dy = y + 0.5f - h / 2f
            val sx = dx * c + dy * s + p.width / 2f - 0.5f
            val sy = dy * c - dx * s + p.height / 2f - 0.5f
            out.data[y * w + x] = sampled(p, sx, sy, k)
        }
    }
    return out
}

/** Half as wide and high, each pixel the average of four. */
fun PackedImage.half(): PackedImage {
    val out = PackedImage(width / 2, height / 2)
    for (y in 0 until out.height) for (x in 0 until out.width) {
        val at = 2 * y * width + 2 * x
        // all three colors at once: what both have, and half of where they differ
        fun mean(a: Int, b: Int) = (a and b) + ((a xor b) shr 1 and 0x1ff7fdff)
        out.data[y * out.width + x] = mean(mean(data[at], data[at + 1]), mean(data[at + width], data[at + width + 1]))
    }
    return out
}

/** The color at [x] and [y] of a picture that is cut and turned like [cut], as parts of its width and height. Noise is averaged out. */
fun colorAt(picture: PackedImage, cut: Edit, x: Float, y: Float): Int {
    val whole = turned(picture, cut)
    val frame = cut.frame(whole.width, whole.height)
    val cx = frame.x + (x * frame.width).toInt()
    val cy = frame.y + (y * frame.height).toInt()
    val sum = IntArray(3)
    for (dy in -2..2) for (dx in -2..2) {
        val v = whole.data[(cy + dy).coerceIn(0, whole.height - 1) * whole.width + (cx + dx).coerceIn(0, whole.width - 1)]
        for (c in 0..2) sum[c] += v shr (20 - 10 * c) and 1023
    }
    return sum[0] / 25 shl 20 or (sum[1] / 25 shl 10) or sum[2] / 25
}
