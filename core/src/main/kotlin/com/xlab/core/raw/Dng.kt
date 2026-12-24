package com.xlab.core.raw

import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val ASCII = 2
private const val BYTE = 1
private const val SHORT = 3
private const val LONG = 4
private const val RATIONAL = 5
private const val SIGNED_RATIONAL = 10

private class Tag(val id: Int, val type: Int, val count: Int, val bytes: ByteArray)

private fun bytes(size: Int, fill: ByteBuffer.() -> Unit) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
private fun shorts(id: Int, vararg v: Int) = Tag(id, SHORT, v.size, bytes(2 * v.size) { v.forEach { putShort(it.toShort()) } })
private fun long(id: Int, v: Int) = Tag(id, LONG, 1, bytes(4) { putInt(v) })
private fun raw(id: Int, vararg v: Int) = Tag(id, BYTE, v.size, ByteArray(v.size) { v[it].toByte() })
private fun text(id: Int, v: String) = (v.toByteArray(Charsets.US_ASCII) + 0).let { Tag(id, ASCII, it.size, it) }
private fun fractions(id: Int, type: Int, v: FloatArray) =
    Tag(id, type, v.size, bytes(8 * v.size) { v.forEach { putInt(Math.round(it * 10_000f)); putInt(10_000) } })

private fun times(a: FloatArray, b: FloatArray) = FloatArray(9) { i -> (0..2).sumOf { k -> (a[i / 3 * 3 + k] * b[k * 3 + i % 3]).toDouble() }.toFloat() }

private fun inverse(m: FloatArray): FloatArray? {
    fun minor(a: Int, b: Int, c: Int, d: Int) = m[a] * m[d] - m[b] * m[c]
    val det = m[0] * minor(4, 5, 7, 8) - m[1] * minor(3, 5, 6, 8) + m[2] * minor(3, 4, 6, 7)
    if (kotlin.math.abs(det) < 1e-4f) return null
    return floatArrayOf(
        minor(4, 5, 7, 8), -minor(1, 2, 7, 8), minor(1, 2, 4, 5),
        -minor(3, 5, 6, 8), minor(0, 2, 6, 8), -minor(0, 2, 3, 5),
        minor(3, 4, 6, 7), -minor(0, 1, 6, 7), minor(0, 1, 3, 4),
    ).also { for (i in it.indices) it[i] /= det }
}

private val xyzToSrgb = floatArrayOf(3.2406f, -1.5372f, -0.4986f, -0.9689f, 1.8758f, 0.0415f, 0.0557f, -0.2040f, 1.0570f)
private val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)

/**
 * Writes a DNG. Android's own writer refuses phones that leave out their factory color calibration,
 * so the color description is worked out from what the camera reported for this shot.
 */
fun writeDng(out: OutputStream, frame: RawSource, meta: RawMeta, orientation: Int, make: String, model: String, dateTime: String) {
    val green = (meta.wbGains[1] + meta.wbGains[2]) / 2f
    val neutral = floatArrayOf(green / meta.wbGains[0], 1f, green / meta.wbGains[3])
    val toCamera = times(inverse(meta.colorMatrix) ?: identity, xyzToSrgb)
    val colorMatrix = FloatArray(9) { toCamera[it] * neutral[it / 3] }
    val size = frame.width * frame.height * 2
    val offsetTag = 273
    val tags = listOf(
        long(254, 0), long(256, frame.width), long(257, frame.height), shorts(258, 16), shorts(259, 1), shorts(262, 32803),
        text(271, make), text(272, model), long(offsetTag, 0), shorts(274, orientation), shorts(277, 1), long(278, frame.height), long(279, size),
        shorts(284, 1), text(305, "Xlab"), text(306, dateTime),
        shorts(33421, 2, 2), raw(33422, *IntArray(4) { meta.cfa.channel(it % 2, it / 2) }),
        raw(50706, 1, 4, 0, 0), raw(50707, 1, 1, 0, 0), text(50708, "$make $model"),
        shorts(50713, 2, 2), fractions(50714, RATIONAL, meta.black), long(50717, meta.white.toInt()),
        fractions(50721, SIGNED_RATIONAL, colorMatrix), fractions(50728, RATIONAL, neutral), shorts(50778, 21),
    )
    val directory = 2 + 12 * tags.size + 4
    var extra = 8 + directory
    val places = tags.map { t -> if (t.bytes.size <= 4) 0 else extra.also { extra += (t.bytes.size + 1) and 1.inv() } }
    val pixels = (extra + 15) and 15.inv()

    val head = ByteBuffer.allocate(pixels).order(ByteOrder.LITTLE_ENDIAN)
    head.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8).putShort(tags.size.toShort())
    tags.forEachIndexed { i, t ->
        head.putShort(t.id.toShort()).putShort(t.type.toShort()).putInt(t.count)
        if (t.id == offsetTag) head.putInt(pixels)
        else if (t.bytes.size <= 4) head.put(t.bytes.copyOf(4))
        else head.putInt(places[i])
    }
    tags.forEachIndexed { i, t -> if (t.bytes.size > 4) { head.position(places[i]); head.put(t.bytes) } }
    out.write(head.array())

    val line = ShortArray(frame.width)
    val packed = ByteBuffer.allocate(frame.width * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (y in 0 until frame.height) {
        frame.row(y, line, 0)
        packed.clear()
        packed.asShortBuffer().put(line)
        out.write(packed.array())
    }
}
