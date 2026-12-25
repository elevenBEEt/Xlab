package com.xlab.core.look

import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.hypot
import kotlin.math.pow
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the looks do to skin of every tone. */
class SkinTest {
    /** The Monk Skin Tone Scale by Ellis Monk and Google, CC BY 4.0, then the dark and light skin patches of the ColorChecker chart. */
    private val tones = listOf(
        0xf6ede4, 0xf3e7db, 0xf7ead0, 0xeadaba, 0xd7bd96, 0xa07e56, 0x825c43, 0x604134, 0x3a312a, 0x292420, 0x735244, 0xc29682,
    )

    private val files = File("../app/src/main/assets/looks").listFiles { f -> f.extension == "properties" }!!.sorted()

    /** Lightness, colorfulness and hue in degrees as the eye judges them (CIELAB). */
    private fun lch(c: FloatArray): Triple<Float, Float, Float> {
        val l = c.map { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }
        fun f(t: Float) = if (t > 0.008856f) cbrt(t) else 7.787f * t + 16f / 116f
        val x = f((0.4124f * l[0] + 0.3576f * l[1] + 0.1805f * l[2]) / 0.9505f)
        val y = f(0.2126f * l[0] + 0.7152f * l[1] + 0.0722f * l[2])
        val z = f((0.0193f * l[0] + 0.1192f * l[1] + 0.9505f * l[2]) / 1.089f)
        val a = 500f * (x - y)
        val b = 200f * (y - z)
        return Triple(116f * y - 16f, hypot(a, b), (atan2(b, a) * 180 / PI).toFloat())
    }

    @Test fun neutralLeavesSkinNoMoreColorfulThanItIs() {
        val lut = bakeLook(parseLook("neutral", File("../app/src/main/assets/looks/neutral.properties").readText()), Correction(), null)
        val wrong = ArrayList<String>()
        // as the camera sees it: under a window, a white lamp and warm lamps, already with the contrast of a photo
        for (tone in tones.drop(4) + listOf(0xa16a5c, 0xb07860, 0xb8744c, 0x9a5a3c)) {
            val c = FloatArray(3) { (tone shr 16 - 8 * it and 255) / 255f }
            val before = lch(c)
            lut.sample(c[0], c[1], c[2], c)
            val after = lch(c)
            if (before.second < 8f) continue
            val more = after.second / before.second
            if (more !in 0.78f..1.1f) wrong += "%06x: %.2f times as colorful".format(tone, more)
        }
        // skin by a window came out pink
        val c = floatArrayOf(0.63f, 0.42f, 0.385f)
        val before = lch(c)
        lut.sample(c[0], c[1], c[2], c)
        val turn = lch(c).third - before.third
        if (turn !in 1.5f..6f) wrong += "pink skin turns by %+.1f".format(turn)
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
    }

    @Test fun skinKeepsItsHue() {
        val wrong = ArrayList<String>()
        for (file in files) {
            val look = parseLook(file.nameWithoutExtension, file.readText())
            if (look.mono.isNotEmpty()) continue
            val lut = bakeLook(look, Correction(), look.lutFile?.let { CubeLut.parse(File(file.parentFile, it).readBytes()) })
            // Velvia is no film for portraits. Its table follows Fuji's, which makes pale yellow a bit greener, and stays that way
            val most = when (look.id) { "neutral" -> 3f; "velvia" -> 12.5f; else -> 10f }
            val greenest = if (look.id == "velvia") 102f else 97f
            val line = StringBuilder(look.id.padEnd(16))
            for ((i, tone) in tones.withIndex()) {
                val c = FloatArray(3) { (tone shr 16 - 8 * it and 255) / 255f }
                val before = lch(c)
                lut.sample(c[0], c[1], c[2], c)
                val after = lch(c)
                val turn = after.third - before.third
                line.append(" %+5.1f/%.2f".format(turn, after.second / before.second))
                // a color this weak looks grey, and its hue is nothing an eye can judge
                if (before.second < 8f || after.second < 6f) continue
                // below 30 degrees skin looks pink, far above 90 it looks green
                if (abs(turn) > most || after.third !in 30f..greenest) wrong += "${look.id}, tone ${i + 1}: %+.1f to %.0f".format(turn, after.third)
            }
            println("SKIN $line")
        }
        println("HUES " + tones.joinToString { t -> lch(FloatArray(3) { (t shr 16 - 8 * it and 255) / 255f }).let { "%.0f/%.0f".format(it.third, it.second) } })
        assertTrue(wrong.joinToString("\n", "\n"), wrong.isEmpty())
    }
}
