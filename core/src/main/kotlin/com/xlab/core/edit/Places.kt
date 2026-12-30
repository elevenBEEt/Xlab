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

enum class PatchKind(val label: String) { HEAL("Heal"), CLONE("Clone"), REMOVE("Remove") }

/** A place that is covered with another one, which lies [dx] and [dy] away. [PatchKind.REMOVE] finds what fits by itself. */
data class Patch(val kind: PatchKind, val stroke: Stroke, val dx: Float = 0f, val dy: Float = 0f, val opacity: Float = 1f)

enum class PieceKind(val label: String) { BRUSH("Brush"), LINEAR("Linear"), RADIAL("Radial"), LIGHT("Brightness"), COLOR("Color") }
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
)

/** What a mask can change, in the order it is offered. */
val maskSliders: Map<String, Slider> = lightSliders + colorSliders + hueSlider + effectSliders + listOf("sharpness", "noise").associateWith { (sharpSliders + noiseSliders).getValue(it) }

enum class Bokeh(val label: String) { CIRCLE("Circle"), BUBBLE("Bubble"), BLADES("5 blades"), RING("Ring"), CAT("Cat eye") }

/** Blur as a lens makes it. What is near and far is drawn by hand. */
data class Blur(
    val amount: Float = 0f, val bokeh: Bokeh = Bokeh.CIRCLE,
    /** How much bright spots stand out. */
    val lights: Float = 0.5f,
    /** A round place that is sharp, or a plane that goes from near to far. */
    val round: Boolean = true,
    /** Like those of [PieceKind.RADIAL] without its feather, or of [PieceKind.LINEAR]. */
    val v: List<Float> = ROUND,
    /** From full blur to sharp, and from sharp to full blur again, along what is near and far. */
    val ramp: List<Float> = RAMP,
    /** Keep sharp by hand, and blur more. */
    val sharp: List<Stroke> = emptyList(), val more: List<Stroke> = emptyList(),
) {
    companion object {
        val ROUND = listOf(0.5f, 0.5f, 0.25f, 0.25f, 0f)
        val LINE = listOf(0.5f, 1f, 0.5f, 0f)
        val RAMP = listOf(0f, 0f, 0.1f, 0.5f)
    }
}

/** Fewer points for the same line, so a long stroke is short to keep. [step] is a part of its size. */
fun Stroke.thinned(step: Float = 0.2f): Stroke {
    if (points.size < 3) return this
    val kept = arrayListOf(points.first())
    for (p in points.drop(1).dropLast(1)) if (hypot(p.x - kept.last().x, p.y - kept.last().y) > step * size) kept += p
    return copy(points = kept + points.last())
}

private fun PhotoEdit.thinned(step: Float): PhotoEdit {
    fun List<Stroke>.fewer() = map { it.thinned(step) }
    return copy(
        patches = patches.map { it.copy(stroke = it.stroke.thinned(step)) },
        masks = masks.map { m -> m.copy(pieces = m.pieces.map { it.copy(strokes = it.strokes.fewer()) }) },
        blur = blur.copy(sharp = blur.sharp.fewer(), more = blur.more.fewer()),
    )
}

/** The text of this edit in no more than [most] letters. Its strokes get coarser for that, up to most of the brush, and null says that it is still too long. */
fun PhotoEdit.textWithin(most: Int): String? =
    sequenceOf(0f, 0.3f, 0.5f, 0.8f).map { (if (it == 0f) this else thinned(it)).toText() }.firstOrNull { it.length <= most }

private const val LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

/** Two letters for each number: finer than a pixel of the preview, and 4 letters for each point. */
private fun Stroke.toText() = "$size,$feather,$flow,$density,${if (erase) 1 else 0},${if (auto) 1 else 0}:" +
    points.joinToString("") { p -> listOf(p.x, p.y).joinToString("") { v -> ((v.coerceIn(0f, 1f) * 4095f).roundToInt()).let { "${LETTERS[it shr 6]}${LETTERS[it and 63]}" } } }

private fun strokeOf(text: String): Stroke? {
    val n = text.substringBefore(":").split(",").mapNotNull { it.toFloatOrNull()?.takeIf { v -> v in 0f..1f } }
    val at = text.substringAfter(":", "").map { LETTERS.indexOf(it) }
    if (n.size != 6 || at.isEmpty() || at.size % 4 != 0 || at.any { it < 0 }) return null
    return Stroke(at.chunked(4).map { Spot((it[0] * 64 + it[1]) / 4095f, (it[2] * 64 + it[3]) / 4095f) }, maxOf(n[0], 0.001f), n[1], n[2], n[3], n[4] > 0.5f, n[5] > 0.5f)
}

private fun List<Stroke>.toText() = joinToString("/") { it.toText() }
private fun strokesOf(text: String?) = text.orEmpty().split("/").mapNotNull(::strokeOf)

internal fun placesToParts(e: PhotoEdit): List<String> = buildList {
    e.patches.forEachIndexed { i, p -> add("patch.$i=${p.kind}|${p.dx}|${p.dy}|${p.opacity}|${p.stroke.toText()}") }
    e.masks.forEachIndexed { i, m ->
        add("mask.$i=${m.shown}|${m.inverted}|${m.amount}|${URLEncoder.encode(m.name, "UTF-8")}")
        m.pieces.forEachIndexed { k, p -> add("mask.$i.piece.$k=${p.kind}|${p.join}|${p.inverted}|${p.v.joinToString(",")}|${p.strokes.toText()}") }
        addAll(m.adjust.toParts("mask.$i."))
    }
    val b = e.blur
    if (b != Blur()) add("blur=${b.amount}|${b.bokeh}|${b.lights}|${b.round}|${b.v.joinToString(",")}|${b.ramp.joinToString(",")}|${b.sharp.toText()}|${b.more.toText()}")
}

private fun <T> tryTo(what: () -> T?): T? = runCatching(what).getOrNull()
private fun floats(text: String) = if (text.isEmpty()) emptyList() else text.split(",").map { it.toFloat().also { v -> require(v.isFinite() && v in -720f..720f) } }

internal fun Parts.patches(): List<Patch> = generateSequence(0) { it + 1 }.map { values["patch.$it"] }.takeWhile { it != null }.mapNotNull { text ->
    tryTo { text!!.split("|").let { Patch(PatchKind.valueOf(it[0]), strokeOf(it[4])!!, it[1].toFloat().coerceIn(-1f, 1f), it[2].toFloat().coerceIn(-1f, 1f), it[3].toFloat().coerceIn(0f, 1f)) } }
}.toList()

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

internal fun Parts.blur(): Blur = values["blur"]?.let { text ->
    tryTo {
        text.split("|").let {
            val round = it[3] == "true"
            Blur(it[0].toFloat().coerceIn(0f, 1f), Bokeh.valueOf(it[1]), it[2].toFloat().coerceIn(0f, 1f), round, floats(it[4]).also { v -> require(v.size == if (round) 5 else 4) },
                floats(it[5]).also { r -> require(r.size == 4 && r == r.sorted()) }, strokesOf(it[6]), strokesOf(it[7]))
        }
    }
} ?: Blur()
