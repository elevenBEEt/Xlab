package com.xlab.camera.ui.edit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.geometrySliders
import com.xlab.core.edit.shapes
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Edit
import com.xlab.core.render.Guide
import com.xlab.core.render.Upright
import com.xlab.core.render.guidesIn
import com.xlab.core.render.straightened
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a finger on the photo does while it is cut: frame it, or draw lines that should be level or upright. */
enum class CropTouch { FRAME, LINE, GUIDES }

@Composable
internal fun CropPanel(edit: PhotoEdit, taken: String, t: EditTools, source: PackedImage?, act: EditActions) = Column {
    val cut = edit.cut
    val scope = rememberCoroutineScope()
    var nothing by remember { mutableStateOf(false) }
    // finding lines takes a moment, and what was changed meanwhile must stay
    val latest by rememberUpdatedState(edit)
    val does by rememberUpdatedState(act)
    val flat = geometrySliders.values.fold(cut) { c, s -> s.set(c, s.usual) }.copy(fill = true)
    val names = listOf("Shape", "Perspective")
    Pages(names, names[t.cropPage], listOfNotNull(names[0].takeIf { flat != Edit(shape = taken) }, names[1].takeIf { flat != cut })) {
        t.crop = CropTouch.FRAME
        t.cropPage = it
    }
    Panel {
        if (t.cropPage == 0) {
            PanelRow {
                TextAction("Turn", glyph = Glyph.TURN) { act.once(edit.copy(cut = cut.copy(quarter = (cut.quarter + 1) % 4))) }
                for ((shape, label) in shapes) ChoicePill(label, cut.shape == shape) { act.once(edit.copy(cut = cut.copy(shape = shape))) }
            }
            AdjustRow("Straighten", cut.angle, -15f..15f, String.format(Locale.US, "%.1f°", cut.angle), onDone = act.done, unit = 1f) { act.change(edit.copy(cut = cut.copy(angle = it)), "angle") }
            PanelRow {
                ChoicePill("Draw a line", t.crop == CropTouch.LINE) { t.crop = if (t.crop == CropTouch.LINE) CropTouch.FRAME else CropTouch.LINE }
                TextAction("Reset", enabled = cut != Edit(shape = cut.shape)) { t.guides = emptyList(); act.once(edit.copy(cut = Edit(shape = cut.shape))) }
            }
        } else {
            PanelRow {
                for (how in Upright.entries) TextAction(how.label, enabled = source != null) {
                    t.crop = CropTouch.FRAME
                    scope.launch {
                        val lines = withContext(Dispatchers.Default) { guidesIn(source!!) }
                        nothing = lines.isEmpty()
                        if (!nothing) {
                            val made = withContext(Dispatchers.Default) { straightened(latest.cut, lines, how, source!!.width, source.height) }
                            does.once(latest.copy(cut = made))
                        }
                    }
                }
                ChoicePill("Guided", t.crop == CropTouch.GUIDES) {
                    t.guides = emptyList()
                    t.crop = if (t.crop == CropTouch.GUIDES) CropTouch.FRAME else CropTouch.GUIDES
                }
                TextAction("Reset", enabled = cut != Edit(shape = cut.shape)) { t.guides = emptyList(); act.once(edit.copy(cut = Edit(shape = cut.shape))) }
            }
        }
        Hint(when {
            nothing -> "There is no straight line to go by. Draw one instead."
            t.crop == CropTouch.LINE -> "Draw along something that should be level or upright."
            t.crop == CropTouch.GUIDES -> "Draw 2 to 4 lines along walls or the horizon."
            else -> "Drag or pinch the photo to frame it."
        })
        if (t.cropPage == 1) {
            Dials(geometrySliders, cut, { c, key -> act.change(edit.copy(cut = c), key) }, act.done)
            PanelRow { ChoicePill("Cut empty corners", cut.fill) { act.once(edit.copy(cut = cut.copy(fill = !cut.fill))) } }
        }
    }
}

internal fun Touching.cropTouch(): PhotoTool? = when (t.crop) {
    CropTouch.FRAME -> null
    CropTouch.LINE -> line { a, b ->
        val turn = Math.toDegrees(atan2((b.y - a.y) / shape, b.x - a.x).toDouble()).toFloat()
        // the nearest of level and upright is what was meant
        val off = ((turn + 45f + 360f) % 90f) - 45f
        t.crop = CropTouch.FRAME
        act.once(edit.copy(cut = edit.cut.copy(angle = (edit.cut.angle - off).coerceIn(-15f, 15f))))
    }
    CropTouch.GUIDES -> line({ seen -> for (g in t.guides) edged(seen.at(view(g.from)), seen.at(view(g.to)), Accent) }) { a, b ->
        val upright = abs(b.y - a.y) / shape > abs(b.x - a.x)
        // said for the original, where a quarter turn makes level lines upright
        t.guides = (t.guides + Guide(original(a), original(b), if (edit.cut.quarter % 2 == 0) upright else !upright)).takeLast(4)
        if (t.guides.size > 1) act.once(edit.copy(cut = straightened(edit.cut, t.guides, Upright.FULL, w, h)))
    }
}
