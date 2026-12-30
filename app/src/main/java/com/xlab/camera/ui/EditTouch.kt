package com.xlab.camera.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke as Line
import androidx.compose.ui.unit.dp
import com.xlab.core.edit.Mask
import com.xlab.core.edit.Patch
import com.xlab.core.edit.PatchKind
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Piece
import com.xlab.core.edit.PieceKind
import com.xlab.core.edit.Spot
import com.xlab.core.edit.Stroke
import com.xlab.core.edit.balanceFor
import com.xlab.core.edit.sourceFor
import com.xlab.core.edit.thinned
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Guide
import com.xlab.core.render.Placing
import com.xlab.core.render.Upright
import com.xlab.core.render.straightened
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class CropTouch { FRAME, LINE, GUIDES }

/** What someone chose in the tools. It is no part of the edit, so undo leaves it alone. */
class EditTools {
    var channel by mutableStateOf("All")
    /** The slider of each tool that a swipe over the photo moves. */
    val active = mutableStateMapOf<String, String>()
    /** The slider a finger rests on. */
    var held by mutableStateOf<String?>(null)
    var pickGrey by mutableStateOf(false)
    var dragMix by mutableStateOf(false)
    var mixPart by mutableIntStateOf(1)
    var wheel by mutableIntStateOf(0)

    var crop by mutableStateOf(CropTouch.FRAME)
    var guides by mutableStateOf(emptyList<Guide>())

    var mask by mutableStateOf<Int?>(null)
    var piece by mutableIntStateOf(0)
    var page by mutableStateOf("Shape")
    var cover by mutableStateOf(true)
    var coverColor by mutableIntStateOf(0)
    var coverMost by mutableFloatStateOf(0.5f)
    var size by mutableFloatStateOf(0.06f)
    var feather by mutableFloatStateOf(0.5f)
    var flow by mutableFloatStateOf(1f)
    var density by mutableFloatStateOf(1f)
    var erase by mutableStateOf(false)
    var auto by mutableStateOf(false)

    var kind by mutableStateOf(PatchKind.HEAL)
    var patch by mutableStateOf<Int?>(null)
    var patchSize by mutableFloatStateOf(0.025f)
    var patchFeather by mutableFloatStateOf(0.4f)

    /** Keep sharp or blur more by hand, or neither. */
    var focusBrush by mutableStateOf<String?>(null)
    var focusCover by mutableStateOf(false)

    /** Where the finger that draws has been, on the screen's photo from 0 to 1. */
    var path by mutableStateOf(emptyList<Offset>())
    /** What a finger holds on to: which handle, where it began, and what was there. */
    var grab: Grab? = null
    fun tool() { path = emptyList(); grab = null }
}

class Grab(val what: String, val at: Offset, val v: List<Float> = emptyList(), val number: Int = 0)

/**
 * What one finger on the photo does while a tool is open. Places are parts of the shown photo from 0 to 1. Two fingers still look closer.
 *
 * @param down gets how close the photo is looked at and how far a finger can be off, and says whether the tool wants this touch
 */
class PhotoTool(
    val down: (at: Offset, zoom: Float, near: Float) -> Boolean, val move: (Offset) -> Unit = {}, val up: () -> Unit = {},
    /** A second finger came: it was no touch of this tool. */
    val cancel: () -> Unit = {},
    /** On top of the photo. [Seen] turns places of the photo into places on the screen. */
    val draw: DrawScope.(Seen) -> Unit = {},
)

/** Where the photo lies on the screen. */
class Seen(val width: Float, val height: Float, val zoom: Float, val offset: Offset) {
    fun at(p: Offset) = Offset(width / 2 + (p.x - 0.5f) * width * zoom + offset.x, height / 2 + (p.y - 0.5f) * height * zoom + offset.y)
    val long get() = maxOf(width, height) * zoom
}

/** The color at a place of the original, averaged over a few pixels. */
internal fun PackedImage.sampleAt(p: Spot): FloatArray {
    val sum = FloatArray(3)
    val cx = (p.x * width).toInt()
    val cy = (p.y * height).toInt()
    for (dy in -2..2) for (dx in -2..2) {
        val v = data[(cy + dy).coerceIn(0, height - 1) * width + (cx + dx).coerceIn(0, width - 1)]
        for (c in 0..2) sum[c] += (v shr (20 - 10 * c) and 1023) / 1023f / 25f
    }
    return sum
}

private fun Offset.away(b: Offset, shape: Float) = hypot(x - b.x, (y - b.y) / shape)

private const val WIDTH = 2f

private fun DrawScope.edged(from: Offset, to: Offset, color: Color = Bright, dashed: Boolean = false) {
    val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())) else null
    drawLine(Color.Black.copy(alpha = 0.45f), from, to, (WIDTH + 2).dp.toPx(), StrokeCap.Round, dash)
    drawLine(color, from, to, WIDTH.dp.toPx(), StrokeCap.Round, dash)
}

private fun DrawScope.knob(at: Offset, color: Color = Bright, size: Float = 8f) {
    drawCircle(Color.Black.copy(alpha = 0.45f), (size + 1.5f).dp.toPx(), at)
    drawCircle(color, size.dp.toPx(), at)
}

private fun DrawScope.outline(points: List<Offset>, color: Color, wide: Float, alpha: Float) {
    if (points.isEmpty()) return
    val path = Path().apply { points.forEachIndexed { i, p -> if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }; if (points.size == 1) lineTo(points[0].x + 0.1f, points[0].y) }
    drawPath(path, color.copy(alpha = alpha), style = Line(wide, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Everything a tool on the photo needs to know. */
class Touching(val edit: PhotoEdit, val act: EditActions, val t: EditTools, val source: PackedImage?, val family: Int) {
    private val w = source?.width ?: 4
    private val h = source?.height ?: 3
    val placing = Placing(edit.cut, w, h, edit.extras.border)
    private fun view(p: Spot) = placing.fromOriginal(p).let { Offset(it.x, it.y) }
    private fun original(p: Offset) = placing.toOriginal(p.x, p.y)
    private val long = maxOf(w, h).toFloat()
    /** Width to height of what is shown. */
    private val shape: Float = run {
        val (a, b) = com.xlab.core.render.turnedSize(w, h, edit.cut)
        val f = edit.cut.frame(a, b)
        f.width / f.height.toFloat()
    }
    private fun change(e: PhotoEdit, key: String) = act.change(e, key)

    fun forTab(tab: String): PhotoTool? = when {
        source == null -> null
        tab == "Crop" && t.crop == CropTouch.LINE -> line { a, b ->
            val turn = Math.toDegrees(atan2((b.y - a.y) / shape, b.x - a.x).toDouble()).toFloat()
            // the nearest of level and upright is what was meant
            val off = ((turn + 45f + 360f) % 90f) - 45f
            t.crop = CropTouch.FRAME
            act.once(edit.copy(cut = edit.cut.copy(angle = (edit.cut.angle - off).coerceIn(-15f, 15f))), "Straighten")
        }
        tab == "Crop" && t.crop == CropTouch.GUIDES -> line { a, b ->
            val upright = kotlin.math.abs(b.y - a.y) / shape > kotlin.math.abs(b.x - a.x)
            // said for the original, where a quarter turn makes level lines upright
            t.guides = (t.guides + Guide(original(a), original(b), if (edit.cut.quarter % 2 == 0) upright else !upright)).takeLast(4)
            if (t.guides.size > 1) act.once(edit.copy(cut = straightened(edit.cut, t.guides, Upright.FULL, w, h)), "Guides")
        }
        tab == "Color" && t.pickGrey -> PhotoTool({ at, _, _ ->
            val c = source.sampleAt(original(at))
            val (warmth, tint) = balanceFor(c[0], c[1], c[2])
            t.pickGrey = false
            act.once(edit.copy(adjust = edit.adjust.copy(temperature = warmth, tint = tint)), "White balance")
            true
        })
        tab == "Mixer" && t.dragMix -> mixing()
        tab == "Masks" -> t.mask?.let { edit.masks.getOrNull(it) }?.let { m -> if (t.page == "Shape") m.pieces.getOrNull(t.piece)?.let { masking(m, it) } else null }
        tab == "Retouch" -> retouching()
        tab == "Blur" && edit.blur.amount > 0f -> blurring()
        else -> null
    }

    /** A straight line someone draws, and the ones drawn before. */
    private fun line(finish: (Offset, Offset) -> Unit) = PhotoTool(
        { at, _, _ -> t.path = listOf(at, at); true }, { t.path = listOf(t.path.first(), it) },
        { val (a, b) = t.path; t.path = emptyList(); if (hypot(a.x - b.x, a.y - b.y) > 0.08f) finish(a, b) }, { t.path = emptyList() },
    ) { seen ->
        if (t.crop == CropTouch.GUIDES) for (g in t.guides) edged(seen.at(view(g.from)), seen.at(view(g.to)), Accent)
        if (t.path.size == 2) {
            edged(seen.at(t.path[0]), seen.at(t.path[1]))
            t.path.forEach { knob(seen.at(it), size = 5f) }
        }
    }

    private fun mixing() = PhotoTool(
        { at, _, _ -> act.pick(at); t.grab = Grab("mix", at, number = -1); true },
        { at ->
            val grab = t.grab
            if (grab != null) {
                val a = edit.adjust
                fun now() = if (a.grey) a.greys[family] else a.mixer[family].part(t.mixPart)
                // the color under the finger is known a moment after it came down
                if (grab.number != family) t.grab = Grab("mix", at, listOf(now()), family) else {
                    val to = (grab.v[0] + (grab.at.y - at.y) * 2.2f).coerceIn(-1f, 1f)
                    change(edit.copy(adjust = if (a.grey) a.copy(greys = a.greys.mapIndexed { i, v -> if (i == family) to else v }) else a.copy(mixer = a.mixer.mapIndexed { i, m -> if (i == family) m.withPart(t.mixPart, to) else m })), "mixer.drag.$family")
                }
            }
        },
        { t.grab = null; act.done() }, { t.grab = null; act.done() },
    )

    /** Draws a stroke: [size] is how large the brush is when the whole photo fits on the screen. */
    private fun brush(size: () -> Float, color: () -> Color, finish: (points: List<Spot>, size: Float) -> Unit, under: DrawScope.(Seen) -> Unit = {}) = PhotoTool(
        { at, zoom, _ -> t.grab = Grab("brush", at, listOf(size() / zoom)); t.path = listOf(at); true },
        { at -> if (t.grab?.what == "brush") t.path += at },
        {
            val real = t.grab?.v?.firstOrNull()
            if (real != null && t.path.isNotEmpty()) finish(t.path.map { original(it).let { s -> Spot(s.x.coerceIn(0f, 1f), s.y.coerceIn(0f, 1f)) } }, real)
            t.tool()
        },
        { t.tool() },
    ) { seen ->
        under(seen)
        t.grab?.v?.firstOrNull()?.let { outline(t.path.map(seen::at), color(), maxOf(2f, 2 * it * placing.scale * seen.long), 0.45f) }
    }

    private fun with(m: Mask) = edit.copy(masks = edit.masks.mapIndexed { i, old -> if (i == t.mask) m else old })
    private fun with(m: Mask, p: Piece) = with(m.copy(pieces = m.pieces.mapIndexed { i, old -> if (i == t.piece) p else old }))

    private fun masking(m: Mask, p: Piece): PhotoTool = when (p.kind) {
        PieceKind.BRUSH -> brush({ t.size }, { if (t.erase) Color.Black else coverColors[t.coverColor] }, { points, size ->
            act.once(with(m, p.copy(strokes = p.strokes + Stroke(points, size, t.feather, t.flow, t.density, t.erase, t.auto).thinned())), if (t.erase) "Erase" else "Brush")
        })
        PieceKind.LINEAR -> shaped(p.v, false, false) { change(with(m, p.copy(v = it)), "piece") }
        PieceKind.RADIAL -> shaped(p.v, true, false) { change(with(m, p.copy(v = it)), "piece") }
        PieceKind.LIGHT -> PhotoTool({ at, _, _ ->
            val c = source!!.sampleAt(original(at))
            val l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
            act.once(with(m, p.copy(v = listOf(l - 0.2f, l - 0.08f, l + 0.08f, l + 0.2f).map { it.coerceIn(0f, 1f) })), "Brightness")
            true
        })
        PieceKind.COLOR -> PhotoTool({ at, _, _ ->
            val c = source!!.sampleAt(original(at)).toList()
            // the first number says how far a color may be off
            val old = p.v.drop(1).chunked(3).takeLast(4)
            act.once(with(m, p.copy(v = p.v.take(1) + (old + listOf(c)).flatten())), "Color")
            true
        })
    }

    /** Handles of a gradient or an ellipse. */
    private fun shaped(v: List<Float>, round: Boolean, focus: Boolean, set: (List<Float>) -> Unit): PhotoTool {
        // the numbers of both begin the same way for masks and for the focus
        val turn = if (round) Math.toRadians(v[4].toDouble()) else 0.0
        fun edge(a: Double, r: Float) = Spot(v[0] + (cos(a) * r * long / w).toFloat(), v[1] + (sin(a) * r * long / h).toFloat())
        val handles: List<Pair<String, Spot>> = if (round) listOf("wide" to edge(turn, v[2]), "high" to edge(turn + PI / 2, v[3]), "all" to Spot(v[0], v[1]))
        else listOf("from" to Spot(v[0], v[1]), "to" to Spot(v[2], v[3]), "all" to Spot((v[0] + v[2]) / 2, (v[1] + v[3]) / 2))
        return PhotoTool(
            { at, _, near ->
                val (what, place) = handles.minBy { view(it.second).away(at, shape) }
                // anywhere else on the photo takes hold of the whole shape
                val far = view(place).away(at, shape) > near
                t.grab = Grab(if (far) "all" else what, at, v)
                true
            },
            { at ->
                t.grab?.let { g ->
                    val from = original(g.at)
                    val to = original(at)
                    val dx = to.x - from.x
                    val dy = to.y - from.y
                    val o = g.v.toMutableList()
                    when (g.what) {
                        "all" -> { o[0] += dx; o[1] += dy; if (!round) { o[2] += dx; o[3] += dy } }
                        "from" -> { o[0] += dx; o[1] += dy }
                        "to" -> { o[2] += dx; o[3] += dy }
                        else -> {
                            val x = (to.x - g.v[0]) * w / long
                            val y = (to.y - g.v[1]) * h / long
                            val r = hypot(x, y).coerceIn(0.01f, 2f)
                            if (g.what == "wide") { o[2] = r; o[4] = Math.toDegrees(atan2(y, x).toDouble()).toFloat() } else o[3] = r
                        }
                    }
                    if (!round && hypot(o[2] - o[0], o[3] - o[1]) < 0.02f) return@let
                    for (i in if (round) 0..1 else 0..3) o[i] = o[i].coerceIn(-1f, 2f)
                    set(o)
                }
            },
            { t.grab = null; act.done() }, { t.grab = null; act.done() },
        ) { seen ->
            fun at(s: Spot) = seen.at(view(s))
            if (round) for (r in listOf(1f, if (focus) 1f else 1f - v[5])) {
                val ring = Path().apply { for (k in 0..72) {
                    val a = k * 2 * PI / 72
                    val x = cos(a) * v[2] * r
                    val y = sin(a) * v[3] * r
                    at(Spot(v[0] + ((x * cos(turn) - y * sin(turn)) * long / w).toFloat(), v[1] + ((x * sin(turn) + y * cos(turn)) * long / h).toFloat())).let { if (k == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) }
                } }
                val dash = if (r < 1f) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())) else null
                drawPath(ring, Color.Black.copy(alpha = 0.45f), style = Line((WIDTH + 2).dp.toPx(), pathEffect = dash))
                drawPath(ring, Bright, style = Line(WIDTH.dp.toPx(), pathEffect = dash))
            } else {
                val a = at(handles[0].second)
                val b = at(handles[1].second)
                val d = (b - a).let { val l = maxOf(1f, it.getDistance()); Offset(-it.y / l, it.x / l) } * seen.long
                edged(a - d, a + d)
                edged((a + b) / 2f - d, (a + b) / 2f + d, dashed = true)
                edged(b - d, b + d)
                edged(a, b)
            }
            for ((what, s) in handles) knob(at(s), if (what == "all") Accent else Bright)
        }
    }

    private fun middle(p: Patch) = Spot(p.stroke.points.map { it.x }.average().toFloat(), p.stroke.points.map { it.y }.average().toFloat())

    private fun retouching(): PhotoTool {
        val chosen = t.patch?.let { edit.patches.getOrNull(it) }
        fun with(p: Patch) = edit.copy(patches = edit.patches.mapIndexed { i, old -> if (i == t.patch) p else old })
        val paint = brush({ t.patchSize }, { Bright }, { points, size ->
            val stroke = Stroke(points, size, t.patchFeather).thinned()
            val (dx, dy) = if (t.kind == PatchKind.REMOVE) 0f to 0f else sourceFor(stroke, source!!, t.kind)
            t.patch = edit.patches.size
            act.once(edit.copy(patches = edit.patches + Patch(t.kind, stroke, dx, dy)), t.kind.label)
        }, { seen ->
            edit.patches.forEachIndexed { i, p ->
                val a = seen.at(view(middle(p)))
                if (i != t.patch) return@forEachIndexed knob(a, Bright.copy(alpha = 0.85f), 5f)
                val wide = maxOf(4f, 2 * p.stroke.size * placing.scale * seen.long)
                outline(p.stroke.points.map { seen.at(view(it)) }, Accent, wide, 0.35f)
                if (p.kind != PatchKind.REMOVE) {
                    val b = seen.at(view(middle(p).let { Spot(it.x + p.dx, it.y + p.dy) }))
                    outline(p.stroke.points.map { seen.at(view(Spot(it.x + p.dx, it.y + p.dy))) }, Bright, wide, 0.3f)
                    edged(a, b, dashed = true)
                    knob(b)
                }
                knob(a, Accent)
            }
        })
        return PhotoTool(
            { at, zoom, near ->
                val source = chosen?.takeIf { it.kind != PatchKind.REMOVE }?.let { p -> middle(p).let { view(Spot(it.x + p.dx, it.y + p.dy)) } }
                val hit = edit.patches.indices.minByOrNull { view(middle(edit.patches[it])).away(at, shape) }?.takeIf { view(middle(edit.patches[it])).away(at, shape) < near * 0.6f }
                when {
                    source != null && source.away(at, shape) < near -> { t.grab = Grab("source", at, listOf(chosen.dx, chosen.dy)); true }
                    hit != null -> { t.patch = hit; t.grab = Grab("chosen", at); true }
                    else -> paint.down(at, zoom, near)
                }
            },
            { at ->
                val g = t.grab
                if (g?.what == "source" && chosen != null) {
                    val a = original(g.at)
                    val b = original(at)
                    change(with(chosen.copy(dx = (g.v[0] + b.x - a.x).coerceIn(-1f, 1f), dy = (g.v[1] + b.y - a.y).coerceIn(-1f, 1f))), "source")
                } else if (g?.what == "brush") paint.move(at)
            },
            { if (t.grab?.what == "brush") paint.up() else { t.tool(); act.done() } }, { t.tool(); act.done() }, paint.draw,
        )
    }

    private fun blurring(): PhotoTool {
        val b = edit.blur
        return when (t.focusBrush) {
            null -> shaped(b.v, b.round, true) { change(edit.copy(blur = b.copy(v = it)), "focus") }
            else -> brush({ t.size }, { if (t.focusBrush == "sharp") Color(0xFF4FC36B) else Color(0xFFFF5A4E) }, { points, size ->
                val s = Stroke(points, size, t.feather).thinned()
                act.once(edit.copy(blur = if (t.focusBrush == "sharp") b.copy(sharp = b.sharp + s) else b.copy(more = b.more + s)), if (t.focusBrush == "sharp") "Keep sharp" else "Blur more")
            })
        }
    }
}

/** What covers a masked place on the screen. */
internal val coverColors = listOf(Color(0xFFFF3B30), Color(0xFF3DDC64), Color(0xFF3F8CFF), Color.White)
