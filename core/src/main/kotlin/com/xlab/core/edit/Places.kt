package com.xlab.core.edit

import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A place of the original from 0 to 1, before it is turned or cut. */
data class Spot(val x: Float, val y: Float)

/** Where a finger went. Sizes are parts of the longer side of the photo. */
data class Stroke(
    val points: List<Spot>,
    /** From the middle to the edge. */
    val size: Float = 0.05f,
    /** How much of it is soft, from 0 to 1. */
    val feather: Float = 0.5f,
    /** How much one stroke adds, and the most any number of them adds. */
    val flow: Float = 1f,
    val density: Float = 1f,
    val erase: Boolean = false,
    /** Stays on what has the color under the middle of the brush. */
    val auto: Boolean = false,
)

enum class PieceKind(val label: String) { BRUSH("Brush"), LINEAR("Gradient"), RADIAL("Circle"), LIGHT("Brightness"), COLOR("Color") }
enum class Join(val label: String) { ADD("Add"), SUBTRACT("Subtract"), INTERSECT("Intersect") }

/**
 * One part of a mask. What [v] means:
 * LINEAR: x and y where it is full, x and y where it ends.
 * RADIAL: x and y of the middle, half its width and height as parts of the longer side, degrees it is turned, feather.
 * LIGHT: brightness where it begins, is full, is no longer full, and ends.
 * COLOR: how far a color may be off, then red, green and blue of each color that was picked.
 */
data class Piece(val kind: PieceKind, val v: List<Float> = emptyList(), val strokes: List<Stroke> = emptyList(), val join: Join = Join.ADD, val inverted: Boolean = false)

/** Changes for a part of the photo. */
data class Mask(
    val name: String, val pieces: List<Piece> = emptyList(), val adjust: Adjust = Adjust(), val shown: Boolean = true, val inverted: Boolean = false, val amount: Float = 1f,
) {
    /** Whether the photo looks any different with it. */
    val works get() = shown && amount > 0f && pieces.isNotEmpty() && adjust != Adjust()
}

/**
 * Where the one at [at] is in [new], when somebody else changed the list, as a step back does. Null when it is no longer there. One that
 * was only changed itself is still the same one, as long as the others are.
 */
fun <T> List<T>.follow(at: Int, new: List<T>): Int? {
    val one = getOrNull(at) ?: return null
    if (new.getOrNull(at) == one) return at
    new.indexOf(one).let { if (it >= 0) return it }
    return at.takeIf { new.size == size && indices.all { i -> i == at || this[i] == new[i] } }
}

/** What a mask can change, in the order it is offered. */
val maskSliders: Map<String, Slider> = lightSliders + colorSliders + hueSlider + effectSliders + listOf("sharpness", "noise").associateWith { (sharpSliders + noiseSliders).getValue(it) }

/**
 * The stroke as it is kept: it ends where it leaves the photo, and follows the edge until it comes back, as places beyond it cannot
 * be written down. So a new one looks the same right away as in the saved copy.
 */
fun Stroke.onPhoto(): Stroke {
    fun inside(p: Spot) = p.x in 0f..1f && p.y in 0f..1f
    if (points.all(::inside)) return this
    val kept = ArrayList<Spot>()
    points.forEachIndexed { i, p ->
        if (i > 0) {
            // the part of the way from the last place that lies on the photo
            val a = points[i - 1]
            var from = 0f
            var to = 1f
            for ((at, way) in listOf(a.x to p.x - a.x, a.y to p.y - a.y)) {
                if (way == 0f) { if (at !in 0f..1f) to = -1f } else {
                    val ends = listOf(-at / way, (1f - at) / way)
                    from = maxOf(from, ends.min())
                    to = minOf(to, ends.max())
                }
            }
            fun place(t: Float) = Spot((a.x + (p.x - a.x) * t).coerceIn(0f, 1f), (a.y + (p.y - a.y) * t).coerceIn(0f, 1f))
            if (from <= to) { if (from > 0f) kept += place(from); if (to < 1f) kept += place(to) }
        }
        kept += Spot(p.x.coerceIn(0f, 1f), p.y.coerceIn(0f, 1f))
    }
    return copy(points = kept)
}

/** Fewer points for the same line, so a long stroke is short to keep. [step] is a part of its size. */
fun Stroke.thinned(step: Float = 0.2f): Stroke {
    if (points.size < 3) return this
    val kept = arrayListOf(points.first())
    for (p in points.drop(1).dropLast(1)) if (hypot(p.x - kept.last().x, p.y - kept.last().y) > step * size) kept += p
    return copy(points = kept + points.last())
}

private fun PhotoEdit.thinned(step: Float) =
    copy(masks = masks.map { m -> m.copy(pieces = m.pieces.map { p -> p.copy(strokes = p.strokes.map { it.thinned(step) }) }) })

/** The text of this edit in no more than [most] letters. Its strokes get coarser for that, up to most of the brush, and null says that it is still too long. */
fun PhotoEdit.textWithin(most: Int): String? =
    sequenceOf(0f, 0.3f, 0.5f, 0.8f).map { (if (it == 0f) this else thinned(it)).toText() }.firstOrNull { it.length <= most }

private const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

/** Two letters for each number: finer than a pixel of the preview, and 4 letters for each point. */
private fun Stroke.toText() = "$size,$feather,$flow,$density,${if (erase) 1 else 0},${if (auto) 1 else 0}:" +
    onPhoto().points.joinToString("") { p -> listOf(p.x, p.y).joinToString("") { v -> ((v * 4095f).roundToInt()).let { "${LETTERS[it shr 6]}${LETTERS[it and 63]}" } } }

private fun strokeOf(text: String): Stroke? {
    val n = text.substringBefore(":").split(",").mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in 0f..1f } }
    val at = text.substringAfter(":", "").map { LETTERS.indexOf(it) }
    if (n.size != 6 || at.isEmpty() || at.size % 4 != 0 || at.any { it < 0 }) return null
    return Stroke(at.chunked(4).map { Spot((it[0] * 64 + it[1]) / 4095f, (it[2] * 64 + it[3]) / 4095f) }, maxOf(n[0], 0.001f), n[1], n[2], n[3], n[4] > 0.5f, n[5] > 0.5f)
}

private fun List<Stroke>.toText() = joinToString("/") { it.toText() }
private fun strokesOf(text: String?) = text.orEmpty().split("/").mapNotNull(::strokeOf)

internal fun masksToParts(masks: List<Mask>): List<String> = buildList {
    masks.forEachIndexed { i, m ->
        add("mask.$i=${m.shown}|${m.inverted}|${m.amount}|${URLEncoder.encode(m.name, "UTF-8")}")
        m.pieces.forEachIndexed { k, p -> add("mask.$i.piece.$k=${p.kind}|${p.join}|${p.inverted}|${p.v.joinToString(",")}|${p.strokes.toText()}") }
        addAll(m.adjust.toParts("mask.$i."))
    }
}

private fun <T> tryTo(what: () -> T?): T? = runCatching(what).getOrNull()
private fun floats(text: String) = if (text.isEmpty()) emptyList() else text.split(",").map { it.toFloat().also { v -> require(v.isFinite() && v in -720f..720f) } }

/** How many numbers each kind of piece needs at least. */
private fun PieceKind.numbers() = when (this) { PieceKind.BRUSH -> 0; PieceKind.LINEAR, PieceKind.LIGHT -> 4; PieceKind.RADIAL -> 6; PieceKind.COLOR -> 1 }

internal fun Parts.masks(): List<Mask> = generateSequence(0) { it + 1 }.map { i -> values["mask.$i"]?.let { i to it } }.takeWhile { it != null }.mapNotNull { m ->
    val (i, text) = m!!
    tryTo {
        val p = text.split("|")
        val pieces = generateSequence(0) { it + 1 }.map { values["mask.$i.piece.$it"] }.takeWhile { it != null }.mapNotNull { piece ->
            tryTo { piece!!.split("|").let { Piece(PieceKind.valueOf(it[0]), floats(it[3]), strokesOf(it[4]), Join.valueOf(it[1]), it[2] == "true") }.takeIf { it.v.size >= it.kind.numbers() } }
        }.toList()
        Mask(URLDecoder.decode(p[3], "UTF-8"), pieces, adjust("mask.$i."), p[0] == "true", p[1] == "true", p[2].toFloat().coerceIn(0f, 1f))
    }
}.toList()
