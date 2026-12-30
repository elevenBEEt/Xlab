package com.xlab.core.edit

import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Everything about a photo that no color table can do and that comes before it is turned and cut, in this order: retouching, highlights
 * and shadows, detail, masks, lens blur. It keeps what each step made, as most changes leave the earlier ones alone. Not for two threads
 * at once, and what [of] gives is only good until it is asked for the next.
 *
 * @param fillings from a small copy of the same photo, so a gap is filled alike in every size
 * @param lean keeps only the end of it, for a photo with all its pixels. Each step would take 48 MB more.
 */
class Worked(val picture: PackedImage, private val fillings: Fillings = Fillings(picture), private val lean: Boolean = false) {
    private class Step { var asked: Any? = null; var made: PackedImage? = null }

    private val steps = List(4) { Step() }
    private var around: Pair<PackedImage, Surroundings>? = null

    /** What step [k] makes of [src], or what it made of it before. */
    private fun step(k: Int, asked: Any, make: (into: PackedImage) -> Unit): PackedImage {
        val s = steps[k]
        s.made?.let { if (s.asked == asked) return it }
        s.asked = null
        return (s.made ?: PackedImage(picture.width, picture.height).also { s.made = it }).also {
            make(it)
            s.asked = asked
            // what came later was made from the old one
            for (later in k + 1..3) steps[later].asked = null
        }
    }

    private fun light(src: PackedImage): Surroundings {
        around?.let { if (it.first === src && src === picture) return it.second }
        return surroundingsOf(src).also { around = src to it }
    }

    private fun once(e: PhotoEdit): PackedImage {
        val a = e.adjust
        val lit = a.highlights != 0f || a.shadows != 0f
        val masks = e.masks.filter { it.shown }
        if (e.patches.isEmpty() && !lit && a.detail.nothing && masks.isEmpty() && e.blur.amount == 0f) return picture
        val s = steps[3]
        val asked = listOf(e.patches, if (lit) listOf(a.highlights, a.shadows, a.exposure) else null, a.detail, masks, e.blur)
        s.made?.let { if (s.asked == asked) return it }
        // first let go of the old one
        s.made = null
        return workedOnce(PackedImage(picture.width, picture.height, picture.data.copyOf()), e, fillings).also {
            s.made = it
            s.asked = asked
        }
    }

    fun of(e: PhotoEdit): PackedImage {
        if (lean) return once(e)
        val a = e.adjust
        val clean = if (e.patches.isEmpty()) picture else step(0, e.patches) {
            picture.data.copyInto(it.data)
            applyPatches(it, e.patches, fillings)
        }
        val before = e.patches
        val lit = a.highlights != 0f || a.shadows != 0f
        val bright = if (!lit) clean else step(1, listOf(before, a.highlights, a.shadows, a.exposure)) { locallyLit(clean, a, light(clean), it) }
        val light = listOf(before, if (lit) listOf(a.highlights, a.shadows, a.exposure) else null)
        val sharp = if (a.detail.nothing) bright else step(2, listOf(light, a.detail)) { detailed(bright, a.detail, out = it) }
        val masks = e.masks.filter { it.shown }
        if (masks.isEmpty() && e.blur.amount == 0f) return sharp
        return step(3, listOf(light, a.detail, masks, e.blur)) { out ->
            if (masks.isEmpty()) blurred(sharp, e.blur, out) else {
                var spare: PackedImage? = null
                fun more() = spare ?: PackedImage(picture.width, picture.height).also { spare = it }
                sharp.data.copyInto(out.data)
                applyMasks(out, clean, masks, ::more)
                if (e.blur.amount > 0f) {
                    val copy = more()
                    out.data.copyInto(copy.data)
                    blurred(copy, e.blur, out)
                }
            }
        }
    }

    /** The edges that are sharpened, white on black. */
    fun edges(e: PhotoEdit) = detailed(picture, e.adjust.detail.copy(showMasking = true))
}

/** The same once and for all, with as little memory as it takes. [picture] is used up. */
fun workedOnce(picture: PackedImage, e: PhotoEdit, fillings: Fillings): PackedImage {
    val a = e.adjust
    applyPatches(picture, e.patches, fillings)
    val masks = e.masks.filter { it.shown }
    // the masks look at the photo before its light was changed
    val clean = if (masks.any { m -> m.pieces.any { it.kind == PieceKind.LIGHT || it.kind == PieceKind.COLOR || it.strokes.any { s -> s.auto } } } && (a.highlights != 0f || a.shadows != 0f || !a.detail.nothing || masks.size > 1)) PackedImage(picture.width, picture.height, picture.data.copyOf()) else picture
    var now = locallyLit(picture, a, into = picture)
    var spare: PackedImage? = null
    fun more() = spare ?: PackedImage(picture.width, picture.height).also { spare = it }
    if (!a.detail.nothing) {
        val out = more()
        detailed(now, a.detail, out = out)
        spare = now
        now = out
    }
    applyMasks(now, clean, masks, ::more)
    if (e.blur.amount == 0f) return now
    return blurred(now, e.blur, more())
}

/** Darker or brighter toward the edges of the [frame] that is kept. [into] may be [src] itself. */
fun vignetted(src: PackedImage, frame: Frame, a: Adjust, into: PackedImage = PackedImage(src.width, src.height)): PackedImage {
    if (a.vignette == 0f) return src
    if (into !== src) src.data.copyInto(into.data)
    // from an ellipse to a circle, or to a rectangle with round corners
    val short = minOf(frame.width, frame.height).toFloat()
    val round = maxOf(0f, a.vignetteRound)
    val wide = 1f + (frame.width / short - 1f) * round
    val high = 1f + (frame.height / short - 1f) * round
    val power = 2f + 6f * maxOf(0f, -a.vignetteRound)
    val most = (wide.pow(power) + high.pow(power)).pow(1f / power)
    val soft = 0.04f + 0.55f * a.vignetteFeather
    val middle = 0.3f + 0.65f * a.vignetteMiddle
    // worked out for a grid of distances once
    val gain = FloatArray(258) { i ->
        val t = ((i / 256f - middle + soft) / (2f * soft)).coerceIn(0f, 1f)
        2f.pow(1.3f * a.vignette * t * t * (3f - 2f * t))
    }
    parallelChunks(frame.height, 16) { from, until ->
        for (y in from until until) {
            val dy = abs((y + 0.5f) / frame.height * 2f - 1f) * high
            val yy = if (power == 2f) dy * dy else dy.pow(power)
            for (x in 0 until frame.width) {
                val dx = abs((x + 0.5f) / frame.width * 2f - 1f) * wide
                val d = if (power == 2f) sqrt(dx * dx + yy) else (dx.pow(power) + yy).pow(1f / power)
                val at = minOf(256f, d / most * 256f)
                val i = at.toInt()
                var g = gain[i] + (gain[i + 1] - gain[i]) * (at - i)
                if (g == 1f) continue
                val k = (y + frame.y) * src.width + x + frame.x
                val v = src.data[k]
                val r = (v ushr 20) / 1023f
                val gr = (v shr 10 and 1023) / 1023f
                val b = (v and 1023) / 1023f
                val light = maxOf(r, gr, b)
                // a lamp in the corner goes on shining
                if (g < 1f && a.vignetteLights > 0f) g += (1f - g) * a.vignetteLights * light * light
                // brighter never reaches past white
                val by = if (g < 1f) g else g / (1f + light * (g - 1f))
                into.data[k] = PackedImage.pack(r * by, gr * by, b * by)
            }
        }
    }
    return into
}
