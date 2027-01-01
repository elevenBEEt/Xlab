package com.xlab.camera.ui.edit

import androidx.compose.ui.unit.Dp
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.xlab.camera.ui.steady
import com.xlab.core.edit.Adjust
import com.xlab.core.edit.Slider
import com.xlab.core.look.Look
import com.xlab.core.render.Part
import kotlin.math.abs
import kotlinx.coroutines.delay

/** How the photo lies on the screen: [scale] times as large as it fits, and [offset] from the middle. */
private data class Closer(val scale: Float = 1f, val offset: Offset = Offset.Zero) {
    /** After fingers around [at], from the middle, moved by [pan] and spread by [factor]. What is between them stays there. */
    fun moved(pan: Offset, factor: Float, at: Offset, photo: Size, area: Size, far: Far? = null): Closer {
        // one that is smaller already, as the mask was larger before, does not jump
        val least = minOf(LEAST_CLOSE, scale, far?.fit(photo, area) ?: 1f)
        val to = (scale * factor).coerceIn(least, MOST_CLOSE)
        return Closer(to, at + pan - (at - offset) * (to / scale)).held(photo, area, far)
    }

    /**
     * Close up no further than the edges of the photo, or than what lies [far] outside of it needs to be seen. A smaller photo can be
     * laid anywhere as long as all of it is seen, and what is far outside comes closer to the middle.
     */
    fun held(photo: Size, area: Size, far: Far?): Closer {
        val half = Offset(photo.width, photo.height) * (scale / 2)
        val box = far?.box(photo, scale) ?: Rect(-half.x, -half.y, half.x, half.y)
        val fit = far?.fit(photo, area) ?: 1f
        val out = if (scale >= 1f) 0f else if (scale <= fit) 1f else (1f - scale) / (1f - fit)
        return copy(offset = Offset(limited(offset.x, photo.width, area.width, box.left, box.right, out), limited(offset.y, photo.height, area.height, box.top, box.bottom, out)))
    }

    private fun limited(at: Float, photo: Float, area: Float, from: Float, to: Float, out: Float): Float {
        val x = maxOf(0f, (photo * scale - area) / 2)
        // with these the last on the right and the first on the left are just seen
        val right = area / 2 - to
        val left = -area / 2 - from
        val fits = left <= right
        val best = if (fits) 0f.coerceIn(left, right) else (left + right) / 2
        // it begins with none at the usual size, so nothing jumps there
        val free = if (fits) ((1f - scale) * 4).coerceIn(0f, 1f) else 1f
        val least = if (fits && left < 0f) best + (left - best) * free else right
        val most = if (fits && right > 0f) best + (right - best) * free else left
        return at.coerceIn(minOf(-x + (best + x) * out, least), maxOf(x + (best - x) * out, most))
    }

    /** A place of the area, from the middle, as parts of the photo's width and height. */
    fun place(at: Offset, photo: Size) = ((at - offset) / scale).let { Offset(it.x / photo.width + 0.5f, it.y / photo.height + 0.5f) }

    /** The same on the screen, whatever the last digits say. */
    fun like(other: Closer) = abs(scale - other.scale) < 0.0001f && (offset - other.offset).getDistance() < 0.5f

    fun part(photo: Size, area: Size): Part? {
        if (scale <= 1f) return null
        val from = place(Offset(-area.width / 2, -area.height / 2), photo)
        val to = place(Offset(area.width / 2, area.height / 2), photo)
        return Part(from.x.coerceIn(0f, 1f), from.y.coerceIn(0f, 1f), to.x.coerceIn(0f, 1f), to.y.coerceIn(0f, 1f))
    }
}

private const val MOST_CLOSE = 8f
/** How small the photo can become. For a mask that needs more, it becomes smaller still. */
private const val LEAST_CLOSE = 0.25f

/** What a tool can be held at, which may lie outside of the photo. It comes [rim] away from the edges of the screen, and is seen well enough at [near]. */
private class Far(private val holds: (Float) -> List<Offset>, private val rim: Size, private val near: Size) {
    private fun places(photo: Size, scale: Float) = holds(scale).map { Offset((it.x - 0.5f) * photo.width, (it.y - 0.5f) * photo.height) * scale }

    /** Around the photo and all of that with its [rim], from the middle of the photo, when it is shown at [scale]. The photo itself needs no rim, so it stays larger. */
    fun box(photo: Size, scale: Float): Rect {
        val all = places(photo, scale)
        val half = Offset(photo.width, photo.height) * (scale / 2)
        return Rect(minOf(-half.x, all.minOfOrNull { it.x - rim.width } ?: 0f), minOf(-half.y, all.minOfOrNull { it.y - rim.height } ?: 0f), maxOf(half.x, all.maxOfOrNull { it.x + rim.width } ?: 0f), maxOf(half.y, all.maxOfOrNull { it.y + rim.height } ?: 0f))
    }

    /** How close the photo is when all of it is seen, and never closer than as it fits. */
    fun fit(photo: Size, area: Size): Float {
        var to = 1f
        // some of them stay as far from the others on the screen, so it takes a few rounds
        repeat(12) { box(photo, to).let { b -> to = minOf(1f, to * minOf(area.width / b.width, area.height / b.height).coerceAtLeast(0.01f)) } }
        return to
    }

    /** All of it can be seen where the photo lies now. */
    fun seen(at: Closer, photo: Size, area: Size) = places(photo, at.scale).all { abs(it.x + at.offset.x) <= area.width / 2 - near.width && abs(it.y + at.offset.y) <= area.height / 2 - near.height }

    /** All of it, or the photo as always when nothing is hidden there. */
    fun shown(photo: Size, area: Size): Closer {
        if (seen(Closer(), photo, area)) return Closer()
        val to = fit(photo, area)
        return Closer(to, -box(photo, to).center).held(photo, area, this)
    }
}

private fun IntSize.middle() = Offset(width / 2f, height / 2f)

/** The largest of this shape that fits into the area, with a [rim] around it. */
private fun IntSize.fitted(shape: Float, rim: Size) = (width - 2 * rim.width to height - 2 * rim.height).let { (w, h) -> if (w > h * shape) Size(h * shape, h) else Size(w, w / shape) }

/** What lies over the photo while a finger rests on a slider: the edges that are sharpened, or the light that is lost. */
internal class Cover(val picture: Bitmap, val onBlack: Boolean = false, val part: Part = Part(0f, 0f, 1f, 1f))

/** Draws a [bitmap] that is this [part] of the photo. In its own size, as whole pixels of the screen would be a step too coarse close up. */
private fun DrawScope.lay(bitmap: Bitmap, part: Part) = withTransform({
    translate(part.left * size.width, part.top * size.height)
    scale((part.right - part.left) * size.width / bitmap.width, (part.bottom - part.top) * size.height / bitmap.height, Offset.Zero)
}) { drawImage(bitmap.asImageBitmap(), filterQuality = FilterQuality.Medium, dstSize = IntSize(bitmap.width, bitmap.height)) }

@Composable
internal fun Shown(ui: EditUi, tab: String, act: EditActions, t: EditTools, cover: Cover?, tool: PhotoTool?, sliders: Map<String, Slider>, colors: Adjust, said: String?, top: Dp, adjust: (Adjust, String) -> Unit) {
    val picture = ui.picture ?: return
    val does by rememberUpdatedState(act)
    // room for a finger beside the corners, and away from where the phone takes a swipe for the way back
    val (beside, above) = if (ui.whole) 24.dp to 12.dp else 0.dp to 0.dp
    val rim = with(LocalDensity.current) { Size(beside.toPx(), above.toPx()) }
    val touches = tool != null
    val timer by rememberUpdatedState(ui.timer)
    val masks by rememberUpdatedState(ui.edit.masks.size)
    val now by rememberUpdatedState(tool)
    // of the whole photo, or of the chosen mask
    val a by rememberUpdatedState(colors)
    val change by rememberUpdatedState(adjust)
    // a finger moves the chosen slider
    var swiping by remember { mutableStateOf(false) }
    val picking = tab == "Mixer" && !ui.working
    // it changes a little while a finger is down, and that must not end the touch
    val shape by rememberUpdatedState(picture.width.toFloat() / picture.height)
    var hint by remember { mutableStateOf(true) }
    var closer by remember { mutableStateOf(Closer()) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    val comparing by rememberUpdatedState(ui.comparing)
    LaunchedEffect(Unit) {
        delay(3_000)
        hint = false
    }
    // the photo is another one while it is cut. After a line was drawn close up, the frame has to be seen again
    LaunchedEffect(ui.whole, t.crop) { closer = Closer() }
    // beside what lies at both sides of the photo
    val density = LocalDensity.current
    fun far() = now?.holds?.let { with(density) { Far(it, Size((STRIP + 16.dp).toPx(), 32.dp.toPx()), Size((STRIP + 10.dp).toPx(), 16.dp.toPx())) } }
    // a mask that reaches far outside is shown with everything it can be held at, as soon as it is opened
    var opened by remember { mutableStateOf(Closer()) }
    val shaping = if (tool?.holds == null) null else t.mask to t.piece
    var shaped by remember { mutableStateOf<Pair<Int?, Int>?>(null) }
    LaunchedEffect(shaping, area) {
        if (area == IntSize.Zero) return@LaunchedEffect
        // the room for the photo comes a moment later than the tool. Who has looked elsewhere since stays there
        val again = shaping == shaped
        shaped = shaping
        val chosen = !closer.like(opened)
        if (closer.scale > 1f || again && chosen) return@LaunchedEffect
        val far = far()
        // a size someone chose stays in every tool, but for a mask that would not be seen
        if (chosen && far?.seen(closer, area.fitted(shape, rim), area.toSize()) != false) return@LaunchedEffect
        opened = far?.shown(area.fitted(shape, rim), area.toSize()) ?: Closer()
        closer = opened
    }
    var small by remember { mutableStateOf(false) }
    LaunchedEffect(closer.scale < 1f) {
        small = closer.scale < 1f
        delay(3_000)
        small = false
    }
    LaunchedEffect(closer, area, shape, ui.working) {
        val photo = area.fitted(shape, rim)
        // the area can have become larger or smaller with another tool
        val fits = if (area == IntSize.Zero) closer else closer.moved(Offset.Zero, 1f, Offset.Zero, photo, area.toSize(), far())
        closer = fits
        // saving needs the memory for itself
        does.closer(if (area == IntSize.Zero || ui.working) null else fits.part(photo, area.toSize()))
    }
    /** Two fingers make it larger or smaller, whatever is open. */
    fun pinched(event: PointerEvent, area: IntSize) {
        closer = closer.moved(event.calculatePan(), event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it.isSpecified }?.minus(area.middle()) ?: Offset.Zero, area.fitted(shape, rim), area.toSize(), far())
    }
    /** They were lifted. Nearly the usual size is the usual size, as nobody hits it by hand. */
    fun lifted(area: IntSize) {
        if (closer.scale in 0.85f..1f && far()?.seen(Closer(), area.fitted(shape, rim), area.toSize()) != false) closer = Closer()
    }
    // what lies over the photo hands its two fingers on
    SideEffect { t.pinch = { event -> if (event == null) lifted(area) else pinched(event, area) } }
    // a brush would paint with the first tap already
    val taps by rememberUpdatedState(tool?.holds != null || tab == "Crop")
    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { area = it }
            .pointerInput(touches, rim) {
                if (!touches) return@pointerInput
                // one finger is for the tool, two look closer
                var tapped: PointerInputChange? = null
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val second = tapped?.let { down.uptimeMillis - it.uptimeMillis < viewConfiguration.doubleTapTimeoutMillis && (down.position - it.position).getDistance() < 40.dp.toPx() } == true
                    tapped = null
                    var still = true
                    val photo = size.fitted(shape, rim)
                    val near = 30.dp.toPx() / (photo.width * closer.scale)
                    fun place(at: Offset) = closer.place(at - size.middle(), photo)
                    val from = place(down.position)
                    val off = if (now?.beside == true) near * maxOf(1f, shape) else 0.02f
                    // a tool with something outside of the photo says itself whether it is held there
                    var mine = (now?.holds != null || from.x in -off..1f + off && from.y in -off..1f + off) && now?.down?.invoke(from, closer.scale, near) == true
                    var several = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) {
                            if (several) lifted(size)
                            if (still && !several && taps) event.changes.firstOrNull { it.id == down.id }?.let { tapped = it }
                            break
                        }
                        if (event.changes.count { it.pressed } > 1) several = true
                        if (several) {
                            if (mine) now?.cancel?.invoke()
                            mine = false
                            pinched(event, size)
                        } else if (mine) event.changes.firstOrNull { it.id == down.id }?.let { if (it.positionChanged()) {
                            now?.move?.invoke(place(it.position))
                            // a line that is drawn is no change of the photo yet
                            t.path.takeIf { p -> p.isNotEmpty() }?.let { p -> timer?.changed(p, "brush or line", masks, setOf(Layer.HANDLES)) }
                        } }
                        event.changes.forEach { it.consume() }
                        event.changes.firstOrNull { it.id == down.id }?.let { if ((it.position - down.position).getDistance() > viewConfiguration.touchSlop) still = false }
                    }
                    if (mine) now?.up?.invoke()
                    // two taps lead back to the photo as it fits, or to all of a mask that reaches further
                    if (second && tapped != null) {
                        tapped = null
                        closer = if (closer.scale != 1f) Closer() else far()?.shown(photo, size.toSize()) ?: closer
                    }
                }
            }
            .pointerInput(touches, rim, sliders.keys) {
                if (touches) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var moving = false
                    var swipe: Slider? = null
                    var at = 0f
                    var way = Offset.Zero
                    try {
                        do {
                            val event = awaitPointerEvent()
                            val several = event.changes.count { it.pressed } > 1
                            val pan = event.calculatePan()
                            way += pan
                            // a finger that rests to compare is never quite still
                            if (several || way.getDistance() > viewConfiguration.touchSlop && closer.scale > 1f && !comparing) moving = true
                            if (!moving && !comparing && sliders.isNotEmpty() && (swipe != null || way.getDistance() > 1.5f * viewConfiguration.touchSlop)) {
                                val there = sliders.filterValues { it.needed(a) }.keys.toList()
                                val key = t.active[tab]?.takeIf { it in there } ?: there.first()
                                if (swipe == null) {
                                    if (abs(way.x) >= abs(way.y)) {
                                        swipe = sliders.getValue(key)
                                        at = swipe.get(a)
                                        swiping = true
                                        t.active[tab] = key
                                    } else if (abs(way.y) > 34.dp.toPx()) {
                                        // up and down goes to another slider
                                        t.active[tab] = there[(there.indexOf(key) + if (way.y > 0) 1 else -1).coerceIn(there.indices)]
                                        swiping = true
                                        way = Offset.Zero
                                    }
                                } else {
                                    val span = swipe.range.endInclusive - swipe.range.start
                                    at = (at + pan.x / size.width * span * 0.7f).coerceIn(swipe.range)
                                    change(swipe.set(a, if (abs(at - swipe.usual) < span * 0.01f) swipe.usual else at), key)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            if (moving && event.changes.none { it.isConsumed }) {
                                pinched(event, size)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                        if (moving) lifted(size)
                    } finally {
                        // also when another tool is opened meanwhile
                        if (swiping) does.done()
                        swiping = false
                    }
                }
            }
            .pointerInput(touches, rim, picking) {
                if (touches) return@pointerInput
                // asked for with each touch, as another tool can leave the photo more room or less
                fun photo() = size.fitted(shape, rim)
                detectTapGestures(
                    onLongPress = { hint = false; does.compare(true) },
                    onPress = { tryAwaitRelease(); does.compare(false) },
                    onDoubleTap = { closer = if (closer.scale != 1f) Closer() else closer.moved(Offset.Zero, 3f, it - size.middle(), photo(), size.toSize()) },
                    onTap = { tap -> closer.place(tap - size.middle(), photo()).let { if (picking && it.x in 0f..1f && it.y in 0f..1f) does.pick(it) {} } },
                )
            },
        Alignment.Center,
    ) {
        Box(Modifier.padding(beside, above).aspectRatio(shape)) {
            Image(
                picture.asImageBitmap(), "The photo as it will be saved",
                Modifier.fillMaxSize().graphicsLayer { scaleX = closer.scale; scaleY = closer.scale; translationX = closer.offset.x; translationY = closer.offset.y }.drawWithContent {
                    drawContent()
                    val near = ui.close.takeIf { closer.scale > 1f }
                    if (near != null) lay(near.bitmap, near.part)
                    ui.timer?.drew(Layer.PHOTO, near?.bitmap ?: picture)
                    cover?.let {
                        if (it.onBlack) drawRect(Color.Black)
                        // it can reach a part of a pixel beyond the photo
                        clipRect { lay(it.picture, it.part) }
                        ui.timer?.drew(Layer.RED, it)
                    }
                    if (picking && !ui.comparing) ui.touched?.let {
                        val at = Offset(it.x * size.width, it.y * size.height)
                        // as large on the screen however close the photo is
                        drawCircle(familyColor(ui.family), 10.dp.toPx() / closer.scale, at)
                        drawCircle(Color.White, 14.dp.toPx() / closer.scale, at, style = Stroke(2.dp.toPx() / closer.scale))
                    }
                }.semantics {
                    customActions = listOf(CustomAccessibilityAction(if (ui.comparing) "Show it as it will be" else "Show it as it was") { does.compare(!ui.comparing); true }) +
                        listOf(CustomAccessibilityAction(if (closer.scale > 1f) "Show all of it" else if (closer.scale < 1f) "Show it in full size" else "Look closer") {
                            closer = if (closer.scale != 1f) Closer() else closer.moved(Offset.Zero, 3f, Offset.Zero, area.fitted(shape, rim), area.toSize())
                            true
                        }) + tool?.steps.orEmpty().map { (name, does) -> CustomAccessibilityAction(name) { does(); true } }
                },
            )
        }
        if (tool != null && !ui.comparing) Canvas(Modifier.padding(beside, above).aspectRatio(shape)) {
            tool.draw(this, Seen(size.width, size.height, closer.scale, closer.offset))
            ui.timer?.drew(Layer.HANDLES, t.path)
        }
        val swiped = if (swiping) sliders[t.active[tab]] else null
        val moving = swiped?.let { it.label to it.shown(it.get(colors)) }
        if (moving != null) Text(
            "${moving.first}  ${moving.second}",
            Modifier.align(Alignment.TopCenter).padding(top = top).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge.steady, maxLines = 1,
        )
        val word = if (ui.comparing) "As it was" else said ?: if (small) (if (!touches && tab != "Curve" || taps) "Tap twice for full size" else "Spread two fingers for full size") else if (hint && !touches && tab != "Curve" && closer.scale == 1f) "Hold to compare" else null
        if (word != null) Box(Modifier.padding(beside, above).aspectRatio(shape), if (tab == "Curve") Alignment.TopCenter else Alignment.BottomCenter) {
            Text(
                // may be wider than a narrow photo
                word, Modifier.then(if (word == said) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier).wrapContentWidth(unbounded = true).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 1,
            )
        }
    }
}
