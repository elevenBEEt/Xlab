package com.xlab.core

import java.nio.ByteBuffer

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

    @JvmStatic external fun merge(
        frames: Array<ByteBuffer>, stride: Int, width: Int, height: Int, black: FloatArray, white: Float, noiseS: Float, noiseO: Float,
        reference: Int, sum: FloatArray, weight: FloatArray, light: FloatArray?, whiteLight: FloatArray,
        pattern: ByteBuffer?, patternStride: Int, amounts: IntArray?,
    )

    @JvmStatic external fun develop(
        image: FloatArray, width: Int, height: Int, frames: Float, weights: FloatArray?, cfa: IntArray, plane: IntArray, wb: FloatArray,
        matrix: FloatArray, noiseS: Float, noiseO: Float, mapColumns: Int, mapRows: Int, map: FloatArray?, params: FloatArray, out: IntArray,
    )

    @JvmStatic external fun renderRows(
        source: IntArray, srcW: Int, srcH: Int, table: FloatArray, tableSize: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int,
        amount: Float, cell: Float, vignette: Float, grain: Float, seed: Int, light: FloatArray?, lightW: Int, lightH: Int, cellSize: Int,
        from: Int, until: Int, target: IntArray,
    )

    /**
     * Glow and leak map of [source], as [com.xlab.core.render.lightFor]. Null when there is nothing to add.
     * Reads the packed frame in place; the map is three planes of the small cell grid.
     */
    @JvmStatic external fun lightFor(
        source: IntArray, srcW: Int, srcH: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int, glow: Float, leak: Float, seed: Int,
    ): FloatArray?

    /** Applies the look and writes the JPEG file in one go. */
    @JvmStatic external fun encode(
        source: IntArray, srcW: Int, srcH: Int, table: FloatArray, tableSize: Int, frameX: Int, frameY: Int, frameW: Int, frameH: Int,
        amount: Float, cell: Float, vignette: Float, grain: Float, seed: Int, light: FloatArray?, lightW: Int, lightH: Int, cellSize: Int,
        border: Int, borderLevel: Int, quality: Int,
    ): ByteArray

    /** Fills [target] with the middle of a picture turned clockwise by the angle with this cosine and sine. */
    @JvmStatic external fun slant(source: IntArray, srcW: Int, srcH: Int, cosine: Float, sine: Float, target: IntArray, width: Int, height: Int)

    /** How many threads the work may use (0 for all) and whether it stays on the economical cores. Never changes the result. */
    @JvmStatic external fun pace(threads: Int, gentle: Boolean)

    /** How long the steps of the last merge or develop took, in milliseconds, and how many cores were busy during the long ones. */
    @JvmStatic external fun timing(): String

    @JvmStatic external fun yuvRows(
        y: ByteBuffer, yStride: Int, u: ByteBuffer, v: ByteBuffer, cStride: Int, cStep: Int, width: Int, height: Int, from: Int, until: Int, target: IntArray,
    )
}
