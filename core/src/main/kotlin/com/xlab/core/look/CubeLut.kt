package com.xlab.core.look

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** A 3D color table. Red changes fastest, as in .cube files and GL textures. */
class CubeLut(val size: Int, val data: FloatArray) {
    init {
        require(size in 2..128) { "Unsupported table size $size" }
        require(data.size == size * size * size * 3) { "Table has ${data.size / 3} colors, expected ${size * size * size}" }
    }

    fun sample(r: Float, g: Float, b: Float, out: FloatArray) {
        val top = size - 1
        val x = r.coerceIn(0f, 1f) * top
        val y = g.coerceIn(0f, 1f) * top
        val z = b.coerceIn(0f, 1f) * top
        val x0 = minOf(x.toInt(), top - 1)
        val y0 = minOf(y.toInt(), top - 1)
        val z0 = minOf(z.toInt(), top - 1)
        val fx = x - x0
        val fy = y - y0
        val fz = z - z0
        val dy = size * 3
        val dz = size * size * 3
        val at = z0 * dz + y0 * dy + x0 * 3
        for (c in 0..2) {
            val i = at + c
            val a = data[i] + (data[i + 3] - data[i]) * fx
            val b1 = data[i + dy] + (data[i + dy + 3] - data[i + dy]) * fx
            val c1 = data[i + dz] + (data[i + dz + 3] - data[i + dz]) * fx
            val d = data[i + dz + dy] + (data[i + dz + dy + 3] - data[i + dz + dy]) * fx
            val near = a + (b1 - a) * fy
            val far = c1 + (d - c1) * fy
            out[c] = near + (far - near) * fz
        }
    }

    companion object {
        fun build(size: Int, color: (FloatArray) -> Unit): CubeLut {
            val data = FloatArray(size * size * size * 3)
            val p = FloatArray(3)
            var at = 0
            for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
                p[0] = r / (size - 1f)
                p[1] = g / (size - 1f)
                p[2] = b / (size - 1f)
                color(p)
                for (c in 0..2) data[at++] = p[c]
            }
            return CubeLut(size, data)
        }

        fun identity(size: Int) = build(size) { }

        /** The compact form made by tools/make_fuji_looks.py: size, then every color, as 16-bit numbers. */
        fun parse(bytes: ByteArray): CubeLut {
            require(bytes.size >= 2) { "Color table is cut short: ${bytes.size} bytes, expected at least a 2-byte size header" }
            val size = (bytes[0].toInt() and 0xff) or ((bytes[1].toInt() and 0xff) shl 8)
            require(size in 2..128) { "Color table has a bad header: size $size, expected 2..128" }
            val expected = 2 + size * size * size * 3 * 2
            require(bytes.size == expected) { "Color table is the wrong size: ${bytes.size} bytes, expected $expected for size $size" }
            val numbers = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return CubeLut(size, FloatArray(numbers.limit() - 1) { (numbers.get(it + 1).toInt() and 0xffff) / 65535f })
        }

        fun parse(text: String): CubeLut {
            var size = 0
            val values = ArrayList<Float>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val words = line.split(Regex("\\s+"))
                if (words[0] == "LUT_3D_SIZE") size = words.getOrNull(1)?.toIntOrNull() ?: 0
                else if (words[0].first().let { it.isDigit() || it == '-' || it == '.' }) {
                    require(words.size == 3) { "Bad line in color table: $line" }
                    words.forEach { values += requireNotNull(it.toFloatOrNull()) { "Bad number in color table: $it" } }
                }
            }
            return CubeLut(size, values.toFloatArray())
        }
    }
}
