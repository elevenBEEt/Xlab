package com.xlab.camera.ui.edit

import com.xlab.core.edit.Join
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Preset
import com.xlab.camera.ui.Bright
import com.xlab.core.edit.Mask
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Spot
import com.xlab.core.edit.follow
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Guide
import com.xlab.core.render.Placing
import com.xlab.core.render.turnedSize
import kotlin.math.hypot

/** What someone chose in the tools. It is no part of the edit, so undo leaves it alone. */
class EditTools {
    var crop by mutableStateOf(CropTouch.FRAME)
    var guides by mutableStateOf(emptyList<Guide>())
    /** Shape or perspective. */
    var cropPage by mutableIntStateOf(0)

    /** The preset that was put on last. */
    var laid by mutableStateOf<Preset?>(null)
    /** How strong a preset is that left these parts in a photo, so the amount is found again after other changes and after undo. */
    val amounts = HashMap<Pair<Preset, PhotoEdit>, Float>()
    /** The slider of each tool that a swipe over the photo moves. */
    val active = mutableStateMapOf<String, String>()
    /** The page that is open in each part of Edit. */
    val pages = mutableStateMapOf<String, Int>()
    /** The slider a finger rests on. */
    var held by mutableStateOf<String?>(null)

    /** The mask that is chosen, and which of its parts. */
    var mask by mutableStateOf<Int?>(null)
    var piece by mutableIntStateOf(0)
    /** The masks that [mask] was chosen from. */
    private var masks = emptyList<Mask>()

    /** Undo, paste and the cross change the masks too. The choice stays with the mask it was made for, and ends when that is gone. */
    fun follow(now: List<Mask>) {
        if (now == masks) return
        val old = mask?.let(masks::getOrNull)
        val at = mask?.let { masks.follow(it, now) }
        piece = if (old == null || at == null) 0 else old.pieces.follow(piece, now[at].pieces) ?: 0
        mask = at
        masks = now
    }

    /** Chooses the mask [at] of [now], which are about to be the masks of the photo. */
    fun choose(at: Int?, part: Int, now: List<Mask>) { masks = now; mask = at; piece = part }

    /** What is open for it, one of [maskSections]. */
    var maskSection by mutableStateOf(SHAPE)
    /** The slider of the shape that stands beside the strip at the left. */
    var knob by mutableStateOf<String?>(null)
    /** What the next kind that is chosen from the list becomes: a new mask, or a part of the chosen one. */
    var asks by mutableStateOf<Asks?>(null)
    /** The red stays, and does not only come while a finger shapes a mask. */
    var cover by mutableStateOf(false)
    /** A finger shapes a mask. */
    var finger by mutableStateOf(false)
    /** The size of the brush is being changed, and shown on the photo. */
    var sizing by mutableStateOf(false)
    /** No more strokes fit into the notes of the photo. */
    var full by mutableStateOf(false)
    var size by mutableFloatStateOf(0.06f)
    var feather by mutableFloatStateOf(0.5f)
    var flow by mutableFloatStateOf(1f)
    var density by mutableFloatStateOf(1f)
    var erase by mutableStateOf(false)
    var auto by mutableStateOf(false)

    /** The next tap says what is grey. */
    var pickGrey by mutableStateOf(false)
    var dragMix by mutableStateOf(false)
    /** Which of [mixParts] a drag on the photo changes. */
    var mixPart by mutableIntStateOf(1)
    var wheel by mutableIntStateOf(0)

    /** How the photo was cut before a finger took hold of the frame. */
    var framed: Edit? = null

    /** Two fingers on something that lies over the photo, as the curve does, make the photo larger or smaller. Null once they are lifted. */
    var pinch: (PointerEvent?) -> Unit = {}

    /** What a finger holds on to. */
    var grab: Grab? = null

    /** Where the finger that draws has been, on the screen's photo from 0 to 1. */
    var path by mutableStateOf(emptyList<Offset>())

    /** Another tool was opened. */
    fun leave() {
        path = emptyList()
        grab = null
        pickGrey = false
        held = null
        finger = false
        sizing = false
        full = false
        knob = null
        asks = null
        crop = CropTouch.FRAME
    }
}

/** Where a kind of mask is asked for. [join] says what the new part does, and null makes a mask of its own. */
enum class Asks(val title: String, val join: Join?) {
    NEW("New mask", null), ADD("Add to it", Join.ADD), TAKE("Take away from it", Join.SUBTRACT), ONLY("Keep only where it is also", Join.INTERSECT)
}

class Grab(val what: String, val at: Offset, val v: List<Float> = emptyList(), val number: Int = 0, /** How far a finger may shake before it moves something. */ val rest: Float = 0f)

/**
 * What one finger on the photo does while a tool is open. Places are parts of the shown photo from 0 to 1. Two fingers still look closer.
 *
 * @param down gets how close the photo is looked at and how far a finger can be off, and says whether the tool wants this touch
 */
class PhotoTool(
    val down: (at: Offset, zoom: Float, near: Float) -> Boolean, val move: (Offset) -> Unit = {}, val up: () -> Unit = {},
    /** A second finger came: it was no touch of this tool. */
    val cancel: () -> Unit = {},
    /** The same for whoever cannot see the photo. */
    val steps: List<Pair<String, () -> Unit>> = emptyList(),
    /** It has something to hold on to at the very edge, where a finger lands beside the photo. */
    val beside: Boolean = false,
    /** Every place it can be held at, for how close the photo is looked at. They can lie far outside of the photo, which becomes small enough to see them. */
    val holds: ((zoom: Float) -> List<Offset>)? = null,
    /** On top of the photo. [Seen] turns places of the photo into places on the screen. */
    val draw: DrawScope.(Seen) -> Unit = {},
)

/** Where the photo lies on the screen. */
class Seen(val width: Float, val height: Float, val zoom: Float, val offset: Offset) {
    fun at(p: Offset) = Offset(width / 2 + (p.x - 0.5f) * width * zoom + offset.x, height / 2 + (p.y - 0.5f) * height * zoom + offset.y)
    val long get() = maxOf(width, height) * zoom
}

private const val WIDTH = 2f

internal fun DrawScope.edged(from: Offset, to: Offset, color: Color = Bright, dashed: Boolean = false) {
    val dash = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())) else null
    drawLine(Color.Black.copy(alpha = 0.45f), from, to, (WIDTH + 2).dp.toPx(), StrokeCap.Round, dash)
    drawLine(color, from, to, WIDTH.dp.toPx(), StrokeCap.Round, dash)
}

internal fun DrawScope.knob(at: Offset, color: Color = Bright, size: Float = 8f) {
    drawCircle(Color.Black.copy(alpha = 0.45f), (size + 1.5f).dp.toPx(), at)
    drawCircle(color, size.dp.toPx(), at)
}

/** Everything a tool on the photo needs to know. What each of them does with it stands beside its panel. */
class Touching(val edit: PhotoEdit, val act: EditActions, val t: EditTools, val source: PackedImage, /** All of the photo is shown, as while it is cut. */ whole: Boolean = false) {
    val w = source.width
    val h = source.height
    private val shown = if (whole) edit.uncut() else edit
    val placing = Placing(shown.cut, w, h, shown.extras.border)
    fun view(p: Spot) = placing.fromOriginal(p).let { Offset(it.x, it.y) }
    fun original(p: Offset) = placing.toOriginal(p.x, p.y)
    /** Width to height of what is shown, without a border. */
    val shape: Float = turnedSize(w, h, shown.cut).let { (a, b) -> shown.cut.frame(a, b).let { it.width / it.height.toFloat() } }

    fun forTab(tab: String): PhotoTool? = when (tab) {
        "Color" -> colorTouch()
        "Mixer" -> mixerTouch()
        "Crop" -> cropTouch()
        "Masks" -> maskTouch()
        else -> null
    }

    /** A straight line someone draws, on top of what is there [before] it. */
    fun line(before: DrawScope.(Seen) -> Unit = {}, finish: (Offset, Offset) -> Unit) = PhotoTool(
        { at, _, _ -> t.path = listOf(at, at); true }, { t.path = listOf(t.path.first(), it) },
        { val (a, b) = t.path; t.path = emptyList(); if (hypot(a.x - b.x, a.y - b.y) > 0.08f) finish(a, b) }, { t.path = emptyList() },
    ) { seen ->
        before(seen)
        if (t.path.size == 2) {
            edged(seen.at(t.path[0]), seen.at(t.path[1]))
            t.path.forEach { knob(seen.at(it), size = 5f) }
        }
    }
}
