package com.xlab.camera.ui.edit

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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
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
    fun moved(pan: Offset, factor: Float, at: Offset, photo: Size, area: Size): Closer {
        val to = (scale * factor).coerceIn(1f, MOST_CLOSE)
        val next = at + pan - (at - offset) * (to / scale)
        // no further than the edges of the photo
        val x = maxOf(0f, (photo.width * to - area.width) / 2)
        val y = maxOf(0f, (photo.height * to - area.height) / 2)
        return Closer(to, Offset(next.x.coerceIn(-x, x), next.y.coerceIn(-y, y)))
    }

    /** A place of the area, from the middle, as parts of the photo's width and height. */
    fun place(at: Offset, photo: Size) = ((at - offset) / scale).let { Offset(it.x / photo.width + 0.5f, it.y / photo.height + 0.5f) }

    fun part(photo: Size, area: Size): Part? {
        if (scale == 1f) return null
        val from = place(Offset(-area.width / 2, -area.height / 2), photo)
        val to = place(Offset(area.width / 2, area.height / 2), photo)
        return Part(from.x.coerceIn(0f, 1f), from.y.coerceIn(0f, 1f), to.x.coerceIn(0f, 1f), to.y.coerceIn(0f, 1f))
    }
}

private const val MOST_CLOSE = 8f

private fun IntSize.middle() = Offset(width / 2f, height / 2f)

/** The largest of this shape that fits into the area. */
private fun IntSize.fitted(shape: Float) = if (width > height * shape) Size(height * shape, height.toFloat()) else Size(width.toFloat(), width / shape)

/** What lies over the photo while a finger rests on a slider: the edges that are sharpened, or the light that is lost. */
internal class Cover(val picture: Bitmap, val onBlack: Boolean = false, val part: Part = Part(0f, 0f, 1f, 1f))

/** Draws a [bitmap] that is this [part] of the photo. In its own size, as whole pixels of the screen would be a step too coarse close up. */
private fun DrawScope.lay(bitmap: Bitmap, part: Part) = withTransform({
    translate(part.left * size.width, part.top * size.height)
    scale((part.right - part.left) * size.width / bitmap.width, (part.bottom - part.top) * size.height / bitmap.height, Offset.Zero)
}) { drawImage(bitmap.asImageBitmap(), filterQuality = FilterQuality.Medium, dstSize = IntSize(bitmap.width, bitmap.height)) }

@Composable
internal fun Shown(ui: EditUi, tab: String, act: EditActions, t: EditTools, cover: Cover?, tool: PhotoTool?, sliders: Map<String, Slider>, colors: Adjust, said: String?, adjust: (Adjust, String) -> Unit) {
    val picture = ui.picture ?: return
    val does by rememberUpdatedState(act)
    val cutting = tab == "Crop" && !ui.working && tool == null
    val touches = tool != null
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
    // whoever cuts has to see all of it, also after a line was drawn close up
    LaunchedEffect(cutting) { if (cutting) closer = Closer() }
    LaunchedEffect(closer, area, shape, ui.working) {
        val photo = area.fitted(shape)
        // the area can have become larger or smaller with another tool
        val fits = if (area == IntSize.Zero) closer else closer.moved(Offset.Zero, 1f, Offset.Zero, photo, area.toSize())
        closer = fits
        // saving needs the memory for itself
        does.closer(if (area == IntSize.Zero || ui.working) null else fits.part(photo, area.toSize()))
    }
    Box(
        Modifier.fillMaxSize().clipToBounds().onSizeChanged { area = it }
            .pointerInput(cutting, touches) {
                if (!touches) return@pointerInput
                // one finger is for the tool, two look closer
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val photo = size.fitted(shape)
                    val near = 30.dp.toPx() / (photo.width * closer.scale)
                    fun place(at: Offset) = closer.place(at - size.middle(), photo)
                    val from = place(down.position)
                    var mine = from.x in -0.02f..1.02f && from.y in -0.02f..1.02f && now?.down?.invoke(from, closer.scale, near) == true
                    var several = false
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.none { it.pressed }) break
                        if (event.changes.count { it.pressed } > 1) several = true
                        if (several) {
                            if (mine) now?.cancel?.invoke()
                            mine = false
                            closer = closer.moved(event.calculatePan(), event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it.isSpecified }?.minus(size.middle()) ?: Offset.Zero, photo, size.toSize())
                        } else if (mine) event.changes.firstOrNull { it.id == down.id }?.let { if (it.positionChanged()) now?.move?.invoke(place(it.position)) }
                        event.changes.forEach { it.consume() }
                    }
                    if (mine) now?.up?.invoke()
                }
            }
            .pointerInput(cutting, touches, sliders.keys) {
                if (cutting || touches) return@pointerInput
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
                                closer = closer.moved(pan, event.calculateZoom(), event.calculateCentroid(useCurrent = false).takeIf { it.isSpecified }?.minus(size.middle()) ?: Offset.Zero, size.fitted(shape), size.toSize())
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        // also when another tool is opened meanwhile
                        if (swiping) does.done()
                        swiping = false
                    }
                }
            }
            .pointerInput(cutting, touches, picking) {
                if (touches) return@pointerInput
                // asked for with each touch, as another tool can leave the photo more room or less
                fun photo() = size.fitted(shape)
                if (!cutting) {
                    detectTapGestures(
                        onLongPress = { hint = false; does.compare(true) },
                        onPress = { tryAwaitRelease(); does.compare(false) },
                        onDoubleTap = { closer = if (closer.scale > 1f) Closer() else closer.moved(Offset.Zero, 3f, it - size.middle(), photo(), size.toSize()) },
                        onTap = { tap -> closer.place(tap - size.middle(), photo()).let { if (picking && it.x in 0f..1f && it.y in 0f..1f) does.pick(it) {} } },
                    )
                    return@pointerInput
                }
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pan = event.calculatePan()
                        val spread = event.calculateZoom()
                        if (pan != Offset.Zero || spread != 1f) does.move(pan.x / photo().width, pan.y / photo().height, spread)
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } while (event.changes.any { it.pressed })
                    does.done()
                }
            },
        Alignment.Center,
    ) {
        Box(Modifier.aspectRatio(shape)) {
            Image(
                picture.asImageBitmap(), "The photo as it will be saved",
                Modifier.fillMaxSize().graphicsLayer { scaleX = closer.scale; scaleY = closer.scale; translationX = closer.offset.x; translationY = closer.offset.y }.drawWithContent {
                    drawContent()
                    if (closer.scale > 1f) ui.close?.let { lay(it.bitmap, it.part) }
                    cover?.let {
                        if (it.onBlack) drawRect(Color.Black)
                        lay(it.picture, it.part)
                    }
                    if (cutting) for (k in 1..2) {
                        val line = Color.White.copy(alpha = 0.5f)
                        drawLine(line, Offset(size.width * k / 3, 0f), Offset(size.width * k / 3, size.height), 1.dp.toPx())
                        drawLine(line, Offset(0f, size.height * k / 3), Offset(size.width, size.height * k / 3), 1.dp.toPx())
                    }
                    if (picking && !ui.comparing) ui.touched?.let {
                        val at = Offset(it.x * size.width, it.y * size.height)
                        // as large on the screen however close the photo is
                        drawCircle(familyColor(ui.family), 10.dp.toPx() / closer.scale, at)
                        drawCircle(Color.White, 14.dp.toPx() / closer.scale, at, style = Stroke(2.dp.toPx() / closer.scale))
                    }
                }.semantics {
                    customActions = listOf(CustomAccessibilityAction(if (ui.comparing) "Show it as it will be" else "Show it as it was") { does.compare(!ui.comparing); true }) +
                        if (cutting) emptyList() else listOf(CustomAccessibilityAction(if (closer.scale > 1f) "Show all of it" else "Look closer") {
                            closer = if (closer.scale > 1f) Closer() else closer.moved(Offset.Zero, 3f, Offset.Zero, area.fitted(shape), area.toSize())
                            true
                        }) + tool?.steps.orEmpty().map { (name, does) -> CustomAccessibilityAction(name) { does(); true } }
                },
            )
        }
        if (tool != null && !ui.comparing) Canvas(Modifier.aspectRatio(shape)) { tool.draw(this, Seen(size.width, size.height, closer.scale, closer.offset)) }
        val swiped = if (swiping) sliders[t.active[tab]] else null
        val moving = swiped?.let { it.label to it.shown(it.get(colors)) } ?: t.telling
        if (moving != null) Text(
            "${moving.first}  ${moving.second}",
            Modifier.align(Alignment.TopCenter).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 14.dp, vertical = 7.dp), style = MaterialTheme.typography.labelLarge.steady, maxLines = 1,
        )
        val word = if (ui.comparing) "As it was" else said ?: if (hint && !cutting && !touches && tab != "Curve" && closer.scale == 1f) "Hold to compare" else null
        if (word != null) Box(Modifier.aspectRatio(shape), if (tab == "Curve") Alignment.TopCenter else Alignment.BottomCenter) {
            Text(
                // may be wider than a narrow photo
                word, Modifier.then(if (word == said) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier).wrapContentWidth(unbounded = true).padding(10.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 12.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium, maxLines = 1,
            )
        }
    }
}
