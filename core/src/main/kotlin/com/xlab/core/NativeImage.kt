package com.xlab.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The heavy image math in C++ (core/src/main/cpp/xlab.cpp), many times faster than Kotlin.
 * Without the library everything still works, only slowly.
 */
object NativeImage {
    var problem: Throwable? = null
        private set

    val available: Boolean = try {
        val path = System.getProperty("xlab.native")
        if (path != null) System.load(path) else System.loadLibrary("xlab")
        true
    } catch (e: Throwable) {
        problem = e
        false
    }

    /** Off-heap memory C++ can read and write without copying a Java array across JNI. */
    fun directBytes(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

    fun FloatArray.toDirect(): ByteBuffer = directBytes(size * 4).also { it.asFloatBuffer().put(this) }

    fun IntArray.toDirect(): ByteBuffer = directBytes(size * 4).also { it.asIntBuffer().put(this) }

    fun ByteBuffer.toFloatArray(n: Int) = FloatArray(n).also { duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer().get(it) }

    fun ByteBuffer.toIntArray(n: Int) = IntArray(n).also { duplicate().order(ByteOrder.nativeOrder()).asIntBuffer().get(it) }

    @JvmStatic external fun merge(
        frames: Array<ByteBuffer>, stride: Int, width: Int, height: Int, black: FloatArray, white: Float, noiseS: Float, noiseO: Float,
        reference: Int, sum: ByteBuffer, weight: ByteBuffer, light: FloatArray?, whiteLight: FloatArray,
        pattern: ByteBuffer?, patternStride: Int, amounts: IntArray?,
    ): Float

    @JvmStatic external fun develop(
        image: ByteBuffer, width: Int, height: Int, frames: Float, weights: ByteBuffer?, cfa: IntArray, plane: IntArray, wb: FloatArray,
        matrix: FloatArray, noiseS: Float, noiseO: Float, mapColumns: Int, mapRows: Int, map: FloatArray?, params: FloatArray, out: ByteBuffer,
    )

    @JvmStatic external fun renderRows(
        source: IntArray, srcW: Int, srcH: Int, table: FloatArray, tableSize: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int,
        amount: Float, cell: Float, vignette: Float, grain: Float, rough: Float, seed: Int, light: FloatArray?, lightW: Int, lightH: Int, cellSize: Int,
        from: Int, until: Int, target: IntArray,
    )

    /** As [renderRows], with the packed picture already in a direct buffer. */
    @JvmStatic external fun renderRowsDirect(
        source: ByteBuffer, srcW: Int, srcH: Int, table: FloatArray, tableSize: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int,
        amount: Float, cell: Float, vignette: Float, grain: Float, rough: Float, seed: Int, light: FloatArray?, lightW: Int, lightH: Int, cellSize: Int,
        from: Int, until: Int, target: IntArray,
    )

    /**
     * Glow and leak map of [source], as [com.xlab.core.render.lightFor]. Null when there is nothing to add.
     * Reads the packed frame in place; the map is three planes of the small cell grid.
     */
    @JvmStatic external fun lightFor(
        source: IntArray, srcW: Int, srcH: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int, glow: Float, leak: Float, seed: Int,
    ): FloatArray?

    /** As [lightFor], with the packed picture already in a direct buffer. */
    @JvmStatic external fun lightForDirect(
        source: ByteBuffer, srcW: Int, srcH: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int, glow: Float, leak: Float, seed: Int,
    ): FloatArray?

    /** Applies the look and writes the JPEG file in one go. */
    @JvmStatic external fun encode(
        source: IntArray, srcW: Int, srcH: Int, table: FloatArray, tableSize: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int,
        amount: Float, cell: Float, vignette: Float, grain: Float, rough: Float, seed: Int, light: FloatArray?, lightW: Int, lightH: Int, cellSize: Int,
        border: Int, borderLevel: Int, quality: Int,
    ): ByteArray

    /** As [encode], with the packed picture already in a direct buffer. */
    @JvmStatic external fun encodeDirect(
        source: ByteBuffer, srcW: Int, srcH: Int, table: FloatArray, tableSize: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int,
        amount: Float, cell: Float, vignette: Float, grain: Float, rough: Float, seed: Int, light: FloatArray?, lightW: Int, lightH: Int, cellSize: Int,
        border: Int, borderLevel: Int, quality: Int,
    ): ByteArray

    /** Fills [target] with the middle of a picture turned clockwise by the angle with this cosine and sine. */
    @JvmStatic external fun slant(source: IntArray, srcW: Int, srcH: Int, cosine: Float, sine: Float, target: IntArray, width: Int, height: Int)

    /** One step of [com.xlab.core.edit.blurred]. [near] says how much each place is out of focus, on a grid of its own. */
    @JvmStatic external fun lensBlur(
        source: IntArray, width: Int, height: Int, near: FloatArray, nearW: Int, nearH: Int, most: Float, shape: Int, lights: Float, ways: FloatArray, target: IntArray,
    )

    /** As [com.xlab.core.render.turned] with a [com.xlab.core.render.Warp]. */
    @JvmStatic external fun warp(source: IntArray, srcW: Int, srcH: Int, matrix: FloatArray, bend: Float, fill: Int, target: IntArray, width: Int, height: Int)

    /** Noise, sharpness, texture, clarity and haze, as [com.xlab.core.edit.detailed]. [target] must not be [source]. */
    @JvmStatic external fun detail(
        source: IntArray, width: Int, height: Int, left: Int, top: Int, right: Int, bottom: Int, numbers: FloatArray,
        slope: FloatArray?, level: FloatArray?, veilSlope: FloatArray?, veilLevel: FloatArray?, mapW: Int, mapH: Int, cell: Int, target: IntArray,
    )

    /** Lights each place by how bright it is around there, as [com.xlab.core.edit.locallyLit]. [target] may be [source]. */
    @JvmStatic external fun localLight(
        source: IntArray, width: Int, height: Int, slope: FloatArray, level: FloatArray, mapW: Int, mapH: Int, cell: Int, gains: FloatArray, target: IntArray,
    )

    /** How many threads the work may use (0 for all) and whether it stays on the economical cores. Never changes the result. */
    @JvmStatic external fun pace(threads: Int, gentle: Boolean)

    /** How long the steps of the last merge or develop took, in milliseconds, and how many cores were busy during the long ones. */
    @JvmStatic external fun timing(): String

    @JvmStatic external fun yuvRows(
        y: ByteBuffer, yStride: Int, u: ByteBuffer, v: ByteBuffer, cStride: Int, cStep: Int, width: Int, height: Int, from: Int, until: Int, target: IntArray,
    )

    /** As [yuvRows], writing the packed picture into a direct buffer. */
    @JvmStatic external fun yuvRowsDirect(
        y: ByteBuffer, yStride: Int, u: ByteBuffer, v: ByteBuffer, cStride: Int, cStep: Int, width: Int, height: Int, from: Int, until: Int, target: ByteBuffer,
    )
}
