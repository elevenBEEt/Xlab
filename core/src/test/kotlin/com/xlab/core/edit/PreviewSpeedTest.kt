package com.xlab.core.edit

import com.xlab.core.look.LUT_SIZE
import com.xlab.core.look.Look
import com.xlab.core.raw.PackedImage
import com.xlab.core.render.Frame
import com.xlab.core.render.renderPhoto
import kotlin.math.sin
import org.junit.Test

/** How long each step takes that a finger waits for in the editor. Only says it, as a computer is not the phone. */
class PreviewSpeedTest {
    private fun scene(w: Int, h: Int) = PackedImage(w, h, IntArray(w * h) { i ->
        val x = i % w / w.toFloat()
        val y = i / w / h.toFloat()
        val l = 0.15f + 0.6f * (1f - y) + 0.08f * sin(x * 90f) * sin(y * 70f)
        PackedImage.pack(l, l * 0.9f, l * (0.7f + 0.3f * x))
    })

    private fun line(n: Int) = Stroke(List(40) { Spot(0.1f + 0.8f * it / 39f, 0.1f + 0.8f * ((n * 7 + it) % 23) / 23f) }, 0.05f)

    @Test fun eachStepOfADrag() {
        val bright = Adjust(exposure = 0.5f)
        fun circle(t: Float, soft: Float = 0.5f) = Mask("", listOf(Piece(PieceKind.RADIAL, listOf(t, 0.5f, 0.3f, 0.2f, 20f, soft))), bright)
        val drags: Map<String, (Float) -> PhotoEdit> = mapOf(
            "exposure" to { t -> PhotoEdit(adjust = Adjust(exposure = t)) },
            "shadows" to { t -> PhotoEdit(adjust = Adjust(shadows = t)) },
            "sharpening" to { t -> PhotoEdit(adjust = Adjust(sharpness = t)) },
            "noise" to { t -> PhotoEdit(adjust = Adjust(noise = t)) },
            "clarity" to { t -> PhotoEdit(adjust = Adjust(clarity = t)) },
            "dehaze" to { t -> PhotoEdit(adjust = Adjust(haze = t)) },
            "circle moved" to { t -> PhotoEdit(masks = listOf(circle(t))) },
            "circle feather" to { t -> PhotoEdit(masks = listOf(circle(0.5f, t))) },
            "gradient moved" to { t -> PhotoEdit(masks = listOf(Mask("", listOf(Piece(PieceKind.LINEAR, listOf(0.5f, t, 0.5f, t + 0.2f))), bright))) },
            "exposure of a circle" to { t -> PhotoEdit(masks = listOf(circle(0.5f).copy(adjust = Adjust(exposure = t)))) },
            "circle with clarity moved" to { t -> PhotoEdit(masks = listOf(circle(t).copy(adjust = Adjust(clarity = 0.5f)))) },
            "brush, 6 strokes, next" to { t -> PhotoEdit(masks = listOf(Mask("", listOf(Piece(PieceKind.BRUSH, strokes = List(6, ::line) + Stroke(List(10) { Spot(t * it / 10f, 0.5f) }, 0.05f))), bright))) },
        )
        for ((w, h) in listOf(900 to 675, 1800 to 1350)) {
            println("previewSpeed ${w}x$h, median of 25 in ms: masks and detail, table, drawing, red")
            val from = Worked(scene(w, h))
            val covers = Covers()
            val look = Look("x", "X")
            for ((name, drag) in drags) {
                val times = List(4) { ArrayList<Double>() }
                repeat(40) { k ->
                    val e = drag(0.2f + 0.015f * k)
                    fun <T> lap(i: Int, make: () -> T): T { val s = System.nanoTime(); return make().also { if (k >= 15) times[i] += (System.nanoTime() - s) / 1e6 } }
                    val worked = lap(0) { from.of(e) }
                    val table = lap(1) { bakeEdit(e, Films(null, null), LUT_SIZE) }
                    lap(2) { renderPhoto(worked, table, look, Frame(0, 0, w, h), 0f, 1) { _, _, _ -> } }
                    e.masks.firstOrNull()?.let { m -> lap(3) { maskPicture(m, from.picture, covers) } }
                }
                println("previewSpeed   %-26s %s".format(name, times.joinToString("  ") { t -> if (t.isEmpty()) "-" else "%.1f".format(t.sorted()[t.size / 2]) }))
            }
        }
    }
}
