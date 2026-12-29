package com.xlab.core.raw

import com.xlab.core.NativeImage.toFloatArray
import com.xlab.core.NativeImage.toIntArray
import com.xlab.core.camera.Crop
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Which color each pixel of the sensor sees, listed left to right, top to bottom. */
enum class Cfa(private val order: IntArray) {
    RGGB(intArrayOf(0, 1, 1, 2)),
    GRBG(intArrayOf(1, 0, 2, 1)),
    GBRG(intArrayOf(1, 2, 0, 1)),
    BGGR(intArrayOf(2, 1, 1, 0));

    /** 0 red, 1 green, 2 blue. */
    fun channel(x: Int, y: Int): Int = order[(y and 1) * 2 + (x and 1)]

    /** 0 red, 1 green beside red, 2 green beside blue, 3 blue: the order Android uses. */
    fun plane(x: Int, y: Int): Int = when (channel(x, y)) {
        0 -> 0
        2 -> 3
        else -> if (channel(x xor 1, y) == 0) 1 else 2
    }
}

interface RawSource {
    val width: Int
    val height: Int
    fun row(y: Int, out: ShortArray, offset: Int)
}

/** A frame whose memory C++ can read directly. */
interface DirectRaw : RawSource {
    val buffer: ByteBuffer
    val stride: Int
}

class ArrayRaw(override val width: Int, override val height: Int, val data: ShortArray) : RawSource {
    override fun row(y: Int, out: ShortArray, offset: Int) {
        data.copyInto(out, offset, y * width, (y + 1) * width)
    }
}

/** A RAW frame copied out of camera memory, so the camera can take the next burst while this one is merged. */
class CopiedRaw(
    override val width: Int,
    override val height: Int,
    override val stride: Int,
    override val buffer: ByteBuffer,
) : DirectRaw {
    override fun row(y: Int, out: ShortArray, offset: Int) {
        buffer.duplicate().order(ByteOrder.nativeOrder()).apply { position(y * stride) }.asShortBuffer().get(out, offset, width)
    }
}

/** Copies [frame] into a direct buffer. The bytes stay the same, including the padding of each row. */
fun DirectRaw.copied(): CopiedRaw {
    val need = stride * (height - 1) + width * 2
    val src = buffer.duplicate()
    val out = ByteBuffer.allocateDirect(need).order(ByteOrder.nativeOrder())
    if (src.capacity() >= need) {
        src.position(0)
        src.limit(need)
        out.put(src)
    } else {
        val row = ByteArray(width * 2)
        for (y in 0 until height) {
            src.position(y * stride)
            src.get(row)
            out.position(y * stride)
            out.put(row)
        }
    }
    out.clear()
    return CopiedRaw(width, height, stride, out)
}

/** Only the [crop] of a frame, read from the same memory. */
fun RawSource.part(crop: Crop): RawSource {
    if (crop == Crop(0, 0, width, height)) return this
    require((crop.x or crop.y or crop.width or crop.height) and 1 == 0) { "A cut must not shift the colors" }
    require(crop.x + crop.width <= width && crop.y + crop.height <= height) { "The cut reaches outside the frame" }
    return if (this is DirectRaw) DirectPart(this, crop) else Part(this, crop)
}

private class Part(private val whole: RawSource, private val crop: Crop) : RawSource {
    override val width = crop.width
    override val height = crop.height
    override fun row(y: Int, out: ShortArray, offset: Int) {
        val line = ShortArray(whole.width)
        whole.row(crop.y + y, line, 0)
        line.copyInto(out, offset, crop.x, crop.x + width)
    }
}

private class DirectPart(whole: DirectRaw, crop: Crop) : DirectRaw {
    override val width = crop.width
    override val height = crop.height
    override val stride = whole.stride
    override val buffer: ByteBuffer = whole.buffer.duplicate().apply { position(crop.y * whole.stride + crop.x * 2) }.slice()
    override fun row(y: Int, out: ShortArray, offset: Int) {
        buffer.duplicate().order(ByteOrder.nativeOrder()).apply { position(y * stride) }.asShortBuffer().get(out, offset, width)
    }
}

/** Lens shading gains, four per point in Android's red, green, green, blue order. */
class ShadingMap(val columns: Int, val rows: Int, val gains: FloatArray) {
    fun gain(plane: Int, u: Float, v: Float): Float {
        val x = u.coerceIn(0f, 1f) * (columns - 1)
        val y = v.coerceIn(0f, 1f) * (rows - 1)
        val x0 = minOf(x.toInt(), maxOf(columns - 2, 0))
        val y0 = minOf(y.toInt(), maxOf(rows - 2, 0))
        val x1 = minOf(x0 + 1, columns - 1)
        val y1 = minOf(y0 + 1, rows - 1)
        fun at(i: Int, j: Int) = gains[(j * columns + i) * 4 + plane]
        val top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * (x - x0)
        val bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * (x - x0)
        return top + (bottom - top) * (y - y0)
    }

    /** The map for a [crop] of a picture of [width] by [height]. */
    fun part(crop: Crop, width: Int, height: Int): ShadingMap {
        if (crop == Crop(0, 0, width, height)) return this
        return ShadingMap(columns, rows, FloatArray(gains.size) {
            val x = crop.x + (it / 4 % columns) * (crop.width - 1f) / maxOf(columns - 1, 1)
            val y = crop.y + (it / 4 / columns) * (crop.height - 1f) / maxOf(rows - 1, 1)
            gain(it % 4, x / (width - 1f), y / (height - 1f))
        })
    }
}

class RawMeta(
    val cfa: Cfa,
    /** By position in the 2x2 pattern. */
    val black: FloatArray,
    val white: Float,
    val wbGains: FloatArray,
    /** Row by row, from white-balanced camera color to linear sRGB. */
    val colorMatrix: FloatArray,
    val shading: ShadingMap?,
    /** Noise variance of a pixel with signal v is noiseS * v + noiseO. */
    val noiseS: Float,
    val noiseO: Float,
) {
    fun copy(shading: ShadingMap? = this.shading, noiseS: Float = this.noiseS, noiseO: Float = this.noiseO, wbGains: FloatArray = this.wbGains) =
        RawMeta(cfa, black, white, wbGains, colorMatrix, shading, noiseS, noiseO)
}

/** Sensor values scaled so black is 0 and full is 1. [direct] is the same picture off the Java heap, when C++ wrote it. */
class BayerImage(val width: Int, val height: Int, pixels: FloatArray? = null, direct: ByteBuffer? = null) {
    @Volatile private var held = pixels
    private var offheap = direct

    init {
        require(held != null || offheap != null) { "The picture has no pixels" }
    }

    /** The Java array. Made from the direct buffer the first time a caller asks for it. */
    val data: FloatArray
        get() = held ?: synchronized(this) { held ?: offheap!!.toFloatArray(width * height).also { held = it } }

    val direct: ByteBuffer? get() = offheap

    /** True once a caller has asked for [data], so the Java array exists. */
    val arrayHeld: Boolean get() = held != null

    /** Lets go of the off-heap copy once develop has read it. The array is made first if a caller may still need it. */
    fun releaseDirect(keepPixels: Boolean) {
        if (keepPixels && held == null && offheap != null) held = data
        offheap = null
    }
}

/**
 * @param frames how many frames were averaged, for the noise estimate
 * @param weights the same per 2x2 block, when it varies because something moved
 */
class MergedRaw(val image: BayerImage, val frames: Float, weights: FloatArray? = null, weightDirect: ByteBuffer? = null) {
    @Volatile private var heldWeights = weights
    private var heldWeightDirect = weightDirect

    val weights: FloatArray?
        get() = heldWeights ?: synchronized(this) { heldWeights ?: heldWeightDirect?.toFloatArray((image.width / 2) * (image.height / 2))?.also { heldWeights = it } }

    val weightDirect: ByteBuffer? get() = heldWeightDirect

    /** Drops the merge buffers after develop. [keepPixels] copies them into arrays first, for a test file. */
    fun releaseDirect(keepPixels: Boolean) {
        if (keepPixels && heldWeights == null && heldWeightDirect != null) heldWeights = weights
        heldWeightDirect = null
        image.releaseDirect(keepPixels)
    }
}

/** Finished display colors, 10 bits per channel. [direct] is the same picture off the Java heap, when C++ wrote it. */
class PackedImage(val width: Int, val height: Int, pixels: IntArray? = null, direct: ByteBuffer? = null) {
    @Volatile private var held = pixels ?: if (direct == null) IntArray(width * height) else null
    private var offheap = direct

    /** The Java array. Made from the direct buffer the first time a caller asks for it. */
    val data: IntArray
        get() = held ?: synchronized(this) { held ?: offheap!!.toIntArray(width * height).also { held = it } }

    /**
     * Off-heap pixels for native encode. If the array already exists, it is written back first, so a stamp or any other
     * change to [data] cannot be missed.
     */
    val direct: ByteBuffer?
        get() {
            val buf = offheap ?: return null
            held?.let { buf.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer().put(it) }
            return buf
        }

    /** True once a caller has asked for [data], so the Java array exists. */
    val arrayHeld: Boolean get() = held != null

    operator fun get(i: Int) = held?.get(i) ?: offheap!!.getInt(i * 4)

    operator fun set(i: Int, value: Int) {
        held?.set(i, value)
        offheap?.putInt(i * 4, value)
    }

    fun rgb(x: Int, y: Int): FloatArray {
        val v = this[y * width + x]
        return floatArrayOf((v ushr 20) / 1023f, (v shr 10 and 1023) / 1023f, (v and 1023) / 1023f)
    }

    companion object {
        fun pack(r: Float, g: Float, b: Float): Int =
            (level(r) shl 20) or (level(g) shl 10) or level(b)

        private fun level(v: Float) = (v * 1023f + 0.5f).toInt().coerceIn(0, 1023)
    }
}

/**
 * The noise model [s] and [o] to use: variance = s * signal + o for one frame.
 * This phone reports no noise at all in the dark (o = 0) and up to sixty times too much in daylight, so night photos kept
 * their speckle and HDR photos lost their texture. The numbers here were measured on its own frames from ISO 50 to 6400.
 */
fun noiseFor(iso: Int, s: Float, o: Float): Pair<Float, Float> =
    if (o > 0f) s to o else 2.5e-7f * iso to 5e-7f + 5e-13f * iso * iso

private const val SMALL_BLACK = 1024f
private const val SMALL_WHITE = 65535f

/** A sixteenth of the pixels, still laid out like the sensor and in 16 bits: small enough to share, exact enough to develop again. */
fun smallCopy(merged: MergedRaw, m: RawMeta): Pair<ArrayRaw, RawMeta> {
    val from = merged.image
    val w = from.width / 8 * 2
    val h = from.height / 8 * 2
    val out = ShortArray(w * h)
    // read where it lies, as an array of the whole picture takes 50 MB
    val lies = if (from.arrayHeld) null else from.direct
    val pixels = lies?.duplicate()?.order(java.nio.ByteOrder.nativeOrder())?.asFloatBuffer() ?: java.nio.FloatBuffer.wrap(from.data)
    com.xlab.core.parallelChunks(h, 16) { start, until ->
        for (y in start until until) for (x in 0 until w) {
            // the 16 nearest sensor pixels of the same color
            val top = (y / 2) * 8 + (y and 1)
            val left = (x / 2) * 8 + (x and 1)
            var sum = 0f
            for (j in 0..3) for (i in 0..3) sum += pixels.get((top + 2 * j) * from.width + left + 2 * i)
            out[y * w + x] = (SMALL_BLACK + sum / 16f * (SMALL_WHITE - SMALL_BLACK) + 0.5f).toInt().coerceIn(0, 65535).toShort()
        }
    }
    return ArrayRaw(w, h, out) to RawMeta(m.cfa, FloatArray(4) { SMALL_BLACK }, SMALL_WHITE, m.wbGains, m.colorMatrix, m.shading, m.noiseS, m.noiseO)
}
