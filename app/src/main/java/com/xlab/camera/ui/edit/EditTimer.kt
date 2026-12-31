package com.xlab.camera.ui.edit

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import com.xlab.camera.Diagnostics
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import kotlinx.coroutines.delay
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.concurrent.thread

/** What follows a finger, each at its own pace. */
enum class Layer(val label: String) { PHOTO("photo"), RED("red"), HANDLES("handles") }

/**
 * Which change each edit and each picture of a drag belongs to. It never keeps one of them in the memory: a drag makes hundreds of
 * pictures, each of a few MB.
 */
private class Numbers {
    private class Key(of: Any, gone: ReferenceQueue<Any>?) : WeakReference<Any>(of, gone) {
        private val hash = System.identityHashCode(of)
        override fun hashCode() = hash
        // the same object, whatever is in it. One that is gone is only the same as itself
        override fun equals(other: Any?) = this === other || other is Key && get().let { it != null && it === other.get() }
    }

    private val all = HashMap<Key, Int>()
    private val gone = ReferenceQueue<Any>()

    operator fun get(of: Any): Int? = all[Key(of, null)]
    operator fun contains(of: Any) = get(of) != null
    operator fun set(of: Any, number: Int) {
        while (true) all.remove(gone.poll() ?: break)
        all[Key(of, gone)] = number
    }
    fun clear() = all.clear()
}

/**
 * How far the screen is behind the finger while something is dragged in the editor. There is one only in Test mode, so without it
 * nothing is measured, counted or written.
 *
 * Each change has a number and the time of its touch, and each picture knows the change it was made from. At every frame the age of
 * what is on the screen is counted, so pictures that were left out because they came too late count as well.
 *
 * @param now nanoseconds of the clock that touches and frames are told in
 * @param about what the numbers belong to: the phone and the photo
 */
class EditTimer(val now: () -> Long, private val about: () -> String, private val write: (String) -> Unit) {
    private class Follows {
        /** What the screen should show, and what it does. */
        var wanted = 0
        var drawn = 0
        var counted = 0
        /** The first change of this drag that it has to follow. */
        var first = 0
        val ages = ArrayList<Long>()
        /** How much older it was than the handles. */
        val behind = ArrayList<Long>()
        var pictures = 0
    }

    /** A finger is down, or what it did last is not clear on the screen yet. */
    var running by mutableStateOf(false)
        private set
    /** The screen does not show the last change yet, so its frames count. */
    var pending by mutableStateOf(false)
        private set
    /** How many milliseconds after the finger was lifted this is over, or null while it is down. A brush leaves its stroke only then, and the clear picture may never come. */
    var ends by mutableStateOf<Long?>(null)
        private set
    private var down = false
    private var touch = 0L
    private var key = ""
    private var masks = 0
    private val times = ArrayList<Long>()
    private val numbers = Numbers()
    private var layers = Layer.entries.associateWith { Follows() }
    private val parts = LinkedHashMap<String, ArrayList<Long>>()
    private val frames = LinkedHashMap<String, ArrayList<Long>>()
    private var clear: Long? = null

    /** A finger touched the screen, moved or was lifted [at] this time. */
    @Synchronized fun touched(at: Long, pressed: Boolean) {
        if (pressed && !down) {
            finish()
            running = true
        }
        touch = at
        down = pressed
        look()
    }

    /** What the finger did became [what]. [on] are the layers that have to follow it. */
    @Synchronized fun changed(what: Any, name: String, masked: Int = 0, on: Set<Layer> = setOf(Layer.PHOTO, Layer.HANDLES)) {
        // a button or a step back is no drag
        if (!running || what in numbers) return
        key = name
        masks = masked
        clear = null
        times += touch
        numbers[what] = times.size
        on.forEach { ask(it, times.size) }
        look()
    }

    private fun look() {
        pending = layers.values.any { it.first != 0 && (it.drawn != it.wanted || it.counted != it.drawn) }
        ends = if (down) null else if (clear != null || layers.getValue(Layer.PHOTO).first == 0) 100 else 5_000
    }

    /** [layer] has to become as [what] says, which was asked for with the change to [from]. */
    @Synchronized fun wanted(layer: Layer, what: Any, from: Any) {
        if (what in numbers) return
        val n = numbers[from] ?: return
        numbers[what] = n
        ask(layer, n)
    }

    private fun ask(layer: Layer, n: Int) = layers.getValue(layer).let { if (it.first == 0) it.first = n; it.wanted = maxOf(it.wanted, n) }

    /** [picture] was made [from] this. */
    @Synchronized fun made(layer: Layer, picture: Any, from: Any) {
        val n = numbers[from] ?: return
        numbers[picture] = n
        layers.getValue(layer).pictures++
    }

    /** This is on the screen with the frame that is being drawn. */
    @Synchronized fun drew(layer: Layer, what: Any) {
        val n = numbers[what] ?: return
        layers.getValue(layer).let { it.drawn = if (layer == Layer.HANDLES) maxOf(it.drawn, n) else n }
    }

    /** A new frame begins, and the one before is what is seen. */
    @Synchronized fun frame(at: Long) {
        if (times.isEmpty()) return
        // before the first picture of this drag, it is as old as the first change it does not have
        fun time(f: Follows) = times[maxOf(f.drawn, f.first) - 1]
        val handles = layers.getValue(Layer.HANDLES)
        for ((layer, f) in layers) {
            // nothing new to show, and what is there was counted
            if (f.first == 0 || f.drawn == f.wanted && f.counted == f.drawn) continue
            f.counted = f.drawn
            f.ages += maxOf(0L, at - time(f))
            if (layer != Layer.HANDLES && handles.first != 0) f.behind += maxOf(0L, time(handles) - time(f))
        }
        look()
    }

    /** What the phone says about a frame: how long all of it took, and [named] parts of that. */
    @Synchronized fun drawnIn(named: Map<String, Long>) {
        if (down && times.isNotEmpty()) named.forEach { (name, time) -> frames.getOrPut(name) { ArrayList() } += time }
    }

    @Synchronized fun took(part: String, time: Long) {
        if (running) parts.getOrPut(part) { ArrayList() } += time
    }

    /** The clear picture of [what] is there. */
    @Synchronized fun cleared(what: Any) {
        if (!running || times.isEmpty() || numbers[what] != layers.getValue(Layer.PHOTO).wanted) return
        clear = now() - times.last()
        look()
    }

    /** The time after the last touch is over, unless a finger came down again meanwhile. */
    @Synchronized fun rested() {
        if (!down) finish()
    }

    /** Writes down what was dragged, also when the clear picture never came. */
    @Synchronized fun finish() {
        if (times.isNotEmpty()) write(text())
        running = false
        pending = false
        ends = null
        times.clear()
        numbers.clear()
        layers = Layer.entries.associateWith { Follows() }
        parts.clear()
        frames.clear()
        clear = null
    }

    private fun text() = buildString {
        append("Editor speed, $key, ${if (masks == 1) "1 mask" else "$masks masks"}, ${about()}\n")
        append("  ${times.size} changes in ${(times.last() - times.first()) / 1_000_000} ms. Median, 95 of 100, worst in ms:\n")
        frames.forEach { (name, all) -> append("  $name ${told(all)}${if (name == WHOLE) ", over 16.7: ${all.count { it > 16_700_000 } * 100 / all.size} % of ${all.size}" else ""}\n") }
        for ((layer, f) in layers) if (f.ages.isNotEmpty()) {
            append("  ${layer.label} behind the finger ${told(f.ages)}")
            if (layer != Layer.HANDLES) append(", behind the handles ${told(f.behind)}, ${f.pictures} pictures")
            append("\n")
        }
        parts.forEach { (name, all) -> append("  making: $name ${told(all)}\n") }
        append(clear?.let { "  clear ${it / 1_000_000} ms after the last change" } ?: "  the clear picture did not come")
    }

    companion object {
        const val WHOLE = "a frame"

        /** Median, the one that 95 of 100 stay below, and the worst, in milliseconds. */
        fun told(all: List<Long>): String {
            if (all.isEmpty()) return "-"
            val s = all.sorted()
            fun at(p: Int) = String.format(Locale.US, "%.1f", s[(s.size * p + 99) / 100 - 1] / 1e6)
            return "${at(50)} / ${at(95)} / ${at(100)}"
        }
    }
}

/** A timer only in Test mode, and null without it. */
internal fun editTimerFor(settings: Settings, write: (String) -> Unit = ::logBeside, about: () -> String): EditTimer? =
    if (settings.on(Keys.TEST_MODE)) EditTimer(System::nanoTime, about, write) else null

/** The log is a file, and the next touch can come at any moment. So it is not written where the screen is drawn. */
private fun logBeside(text: String) {
    thread(name = "editor speed", priority = Thread.MIN_PRIORITY) { Diagnostics.speed(text) }
}

/** What it was measured on. */
internal fun Context.phone(): String {
    val screen = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    return "${Build.MODEL}, Android ${Build.VERSION.RELEASE}, screen ${Math.round(screen.refreshRate)} Hz"
}

/** Does it, and with a timer notes how long it took. */
internal inline fun <T> EditTimer?.part(name: String, make: () -> T): T {
    if (this == null) return make()
    val from = now()
    return make().also { took(name, now() - from) }
}

/** Sees every touch before anyone else does, and when what was changed is drawn. */
internal fun Modifier.timed(timer: EditTimer?, edit: Any): Modifier = if (timer == null) this else drawWithContent {
    drawContent()
    timer.drew(Layer.HANDLES, edit)
}.pointerInput(timer) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.let { all -> timer.touched(all.maxOf { it.uptimeMillis } * 1_000_000, all.any { it.pressed }) }
    }
}

/** Counts the frames while something is dragged. */
@Composable
internal fun FramesFor(timer: EditTimer) {
    // frames are asked for only while there is something to count, as they would warm the phone
    LaunchedEffect(timer, timer.pending) { while (timer.pending) withFrameNanos(timer::frame) }
    LaunchedEffect(timer, timer.ends) {
        delay(timer.ends ?: return@LaunchedEffect)
        timer.rested()
    }
    val window = LocalContext.current.window()
    DisposableEffect(timer, window) {
        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            timer.drawnIn(buildMap {
                put(EditTimer.WHOLE, m.getMetric(FrameMetrics.TOTAL_DURATION))
                put("of it on the UI thread", listOf(FrameMetrics.INPUT_HANDLING_DURATION, FrameMetrics.ANIMATION_DURATION, FrameMetrics.LAYOUT_MEASURE_DURATION, FrameMetrics.DRAW_DURATION).sumOf(m::getMetric))
                put("of it pictures to the screen", m.getMetric(FrameMetrics.SYNC_DURATION))
                if (Build.VERSION.SDK_INT >= 31) put("of it GPU", m.getMetric(FrameMetrics.GPU_DURATION))
            })
        }
        window?.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        onDispose {
            window?.removeOnFrameMetricsAvailableListener(listener)
            timer.finish()
        }
    }
}

private tailrec fun Context.window(): Window? = if (this is Activity) window else (this as? ContextWrapper)?.baseContext?.window()
