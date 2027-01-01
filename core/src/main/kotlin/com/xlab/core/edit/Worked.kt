package com.xlab.core.edit

import com.xlab.core.look.LUT_SIZE
import com.xlab.core.parallelChunks
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Everything about a photo that no color table can do and that comes before it is turned and cut, in this order: highlights and
 * shadows, detail, masks. It keeps what each step made, as most changes leave the earlier ones alone. Not for two threads at once, and
 * what [of] gives is only good until it is asked for the next.
 *
 * @param lean keeps only the end of it, for a photo with all its pixels. Each step would take 48 MB more.
 */
class Worked(val picture: PackedImage, private val lean: Boolean = false) {
    private class Step { var asked: Any? = null; var made: PackedImage? = null }

    private val steps = List(4) { Step() }
    private val covers = Covers()
    /** The masks of the last time, and what the photo was like before them. */
    private var last: Pair<Any, List<Mask>>? = null
    private val around by lazy { surroundingsOf(picture) }
    /** What lies around each place once the light was changed, and the haze there. They stay the same while a slider of Detail or Effects moves. */
    private val litAround = Kept<Surroundings>()
    private val litVeil = Kept<Surroundings>()

    private class Kept<T : Any> {
        private var asked: Any? = null
        private var made: T? = null
        fun of(asked: Any, make: () -> T): T = made?.takeIf { this.asked == asked } ?: make().also { this.asked = asked; made = it }
    }

    private fun detailedFrom(lit: PackedImage, light: Any?, p: DetailParams, out: PackedImage): PackedImage {
        val key = light ?: "as it was"
        val near = if (p.clarity == 0f) null else if (light == null) around else litAround.of(key) { surroundingsOf(lit) }
        val veil = if (p.haze == 0f) null else litVeil.of(key) { veilOf(lit) }
        return detailed(lit, p, around = near, veil = veil, out = out)
    }

    /** What step [k] makes, or what it made before. [asked] has to hold everything it depends on, also of the steps before it. */
    private fun step(k: Int, asked: Any, make: (into: PackedImage) -> Unit): PackedImage {
        val s = steps[k]
        s.made?.let { if (s.asked == asked) return it }
        s.asked = null
        return (s.made ?: PackedImage(picture.width, picture.height).also { s.made = it }).also {
            make(it)
            s.asked = asked
        }
    }

    fun of(e: PhotoEdit): PackedImage {
        val a = e.adjust
        // what a mask is called changes nothing
        val masks = e.masks.filter { it.works }.map { it.copy(name = "") }
        val light = if (a.highlights == 0f && a.shadows == 0f) null else listOf(a.highlights, a.shadows, a.exposure)
        fun lit() = if (light == null) picture else step(if (lean) 1 else 0, light) { locallyLit(picture, a, around, it) }
        if (masks.isNotEmpty()) {
            val asked = listOf(light, a.detail, masks)
            if (lean) return steps[1].let { s ->
                if (s.asked != asked) {
                    // first let go of the old one
                    s.made = null
                    s.asked = null
                    s.made = finished(PackedImage(picture.width, picture.height, picture.data.copyOf()), a, masks, picture, covers = covers)
                    covers.tidy()
                    s.asked = asked
                }
                s.made!!
            }
            steps[2].let { s -> if (s.asked == asked) return s.made!! }
            val base = listOf(light, a.detail)
            val before = of(e.copy(masks = emptyList()))
            val spare by lazy { PackedImage(picture.width, picture.height) }
            // a slider moves in one mask, and what those before it make stays the same
            val same = last?.takeIf { it.first == base }?.second.orEmpty().zip(masks).takeWhile { (old, new) -> old == new }.size
            last = base to masks
            val start = if (same == 0) before else step(3, listOf(base, masks.take(same))) { out ->
                before.data.copyInto(out.data)
                applyMasks(out, picture, masks.take(same), covers = covers) { spare }
            }
            return step(2, asked) { out ->
                start.data.copyInto(out.data)
                applyMasks(out, picture, masks.drop(same), covers = covers) { spare }
                covers.tidy()
            }
        }
        if (a.detail.nothing) return lit()
        if (!lean) return lit().let { lit -> step(1, listOf(light, a.detail)) { detailedFrom(lit, light, a.detail, it) } }
        // the light is worked out anew each time, and its copy is gone right after
        return step(1, listOf(light, a.detail)) { detailedFrom(locallyLit(picture, a, around), light, a.detail, it) }
    }

    /** The edges that are sharpened, white on black. */
    fun edges(e: PhotoEdit) = detailed(picture, e.adjust.detail.copy(showMasking = true))
}

/** The same once and for all, with as little memory as it takes. [picture] is used up. The table of each mask has [size] steps. */
fun workedOnce(picture: PackedImage, e: PhotoEdit, size: Int = EDIT_TABLE): PackedImage {
    val a = e.adjust
    val masks = e.masks.filter { it.works }
    // some masks look for colors and brightness in the photo as it was
    val looks = masks.any { m -> m.pieces.any { p -> p.kind == PieceKind.LIGHT || p.kind == PieceKind.COLOR || p.strokes.any { it.auto } } }
    val changed = a.highlights != 0f || a.shadows != 0f || !a.detail.nothing || masks.size > 1
    return finished(picture, a, masks, if (looks && changed) PackedImage(picture.width, picture.height, picture.data.copyOf()) else picture, size)
}

/** All steps in [picture] itself where that is possible. [clean] is the photo before them. */
private fun finished(picture: PackedImage, a: Adjust, masks: List<Mask>, clean: PackedImage, size: Int = LUT_SIZE, covers: Covers = Covers()): PackedImage {
    val lit = locallyLit(picture, a, into = picture)
    var spare: PackedImage? = null
    val now = if (a.detail.nothing) lit else detailed(lit, a.detail).also { spare = lit }
    applyMasks(now, clean, masks, size, covers) { spare ?: PackedImage(now.width, now.height).also { spare = it } }
    return now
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
