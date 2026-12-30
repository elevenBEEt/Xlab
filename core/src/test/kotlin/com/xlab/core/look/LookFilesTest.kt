package com.xlab.core.look

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookFilesTest {
    private val files = File("../app/src/main/assets/looks").listFiles { f -> f.extension == "properties" }!!

    @Test fun everyLookLoadsWithNothingDropped() {
        assertTrue(files.size >= 10)
        for (f in files) {
            val look = parseLook(f.nameWithoutExtension, f.readText())
            val written = f.readLines().filter { it.isNotBlank() }.map { it.substringBefore("=") }
            val kept = look.toText().lines().map { it.substringBefore("=") }
            assertTrue("${f.name}: ${written - kept.toSet()}", kept.containsAll(written))
            assertTrue(look.name != look.id)
        }
    }

    private fun table(look: Look) = look.lutFile?.let { CubeLut.parse(File("../app/src/main/assets/looks/$it").readBytes()) }

    @Test fun proviaKeepsGreysAndVelviaIsMoreColorful() {
        fun look(id: String) = files.first { it.nameWithoutExtension == id }.let { parseLook(id, it.readText()) }.let { bakeLook(it, Correction(), table(it)) }
        fun color(lut: CubeLut, r: Float, g: Float, b: Float) = FloatArray(3).also { lut.sample(r, g, b, it) }
        for (v in listOf(0.2f, 0.5f, 0.8f)) color(look("provia"), v, v, v).forEach { assertEquals(v, it, 0.01f) }
        fun spread(id: String) = color(look(id), 0.3f, 0.5f, 0.25f).let { it.max() - it.min() }
        assertTrue(spread("velvia") > spread("provia") * 1.1f)
        assertTrue(spread("classic-chrome") < spread("provia") * 0.9f)
    }

    @Test fun fujiSkiesStayBlueInsteadOfPurple() {
        val o = FloatArray(3)
        for (f in files.filter { it.readText().contains("brand=Fuji") }) {
            val look = parseLook(f.nameWithoutExtension, f.readText())
            val lut = bakeLook(look, Correction(), table(look))
            for (sky in listOf(floatArrayOf(0.25f, 0.5f, 0.85f), floatArrayOf(0.45f, 0.65f, 0.93f))) {
                lut.sample(sky[0], sky[1], sky[2], o)
                // in blues, the hue in degrees: 180 is cyan, 240 blue, 270 purple
                val hue = 240f - 60f * (o[1] - o[0]) / (o[2] - o[0])
                assertTrue("${look.name}: $hue", hue in 190f..224f)
            }
        }
    }

    @Test fun aFilmThatLeavesBlueAloneKeepsTheSkysHue() {
        val o = FloatArray(3)
        // every Fuji table used to be turned at least two degrees toward cyan
        for (id in listOf("provia", "velvia", "pro-neg-hi")) {
            CubeLut.parse(File("../app/src/main/assets/looks/$id.table").readBytes()).sample(0.25f, 0.5f, 0.85f, o)
            assertEquals(id, 215f, 240f - 60f * (o[1] - o[0]) / (o[2] - o[0]), 1f)
        }
    }

    @Test fun greysNeverGetDarkerAsLightRises() {
        val o = FloatArray(3)
        for (f in files) {
            val lut = bakeLook(parseLook(f.nameWithoutExtension, f.readText()), Correction(), table(parseLook("x", f.readText())))
            var last = -1f
            for (i in 0..100) { lut.sample(i / 100f, i / 100f, i / 100f, o); assertTrue("${f.name} at $i", o[1] >= last); last = o[1] - 0.002f }
        }
    }

    @Test fun ordersAreDistinct() =
        assertEquals(files.size, files.map { parseLook("x", it.readText()).order }.distinct().size)

    private fun baked(f: File) = parseLook(f.nameWithoutExtension, f.readText()).let { bakeLook(it, Correction(), table(it)) }

    @Test fun morningSkyDoesNotTurnVioletOrCyan() {
        val o = FloatArray(3)
        val wrong = ArrayList<String>()
        for (f in files.filter { "mono=" !in it.readText() }) {
            val lut = baked(f)
            // measured in real photos: open sky, and pale sky beside the sun
            for (sky in listOf(floatArrayOf(136f, 158f, 201f), floatArrayOf(195f, 212f, 246f), floatArrayOf(226f, 238f, 253f))) {
                lut.sample(sky[0] / 255f, sky[1] / 255f, sky[2] / 255f, o)
                val spread = o.max() - o.min()
                val hue = 240f - 60f * (o[1] - o[0]) / (o[2] - o[0])
                // a trace of color is too weak to look like any hue
                if (spread > 0.04f && (o[2] < o.max() - 0.004f || hue !in 195f..221f)) wrong += "${f.nameWithoutExtension} ${sky[0]}: ${o.map { (it * 255).toInt() }} hue ${hue.toInt()}"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test fun hasselbladCanBeToldFromNeutral() {
        val lut = baked(files.first { it.nameWithoutExtension == "hasselblad" })
        val o = FloatArray(3)
        val colors = listOf(floatArrayOf(0.8f, 0.6f, 0.5f), floatArrayOf(0.3f, 0.45f, 0.2f), floatArrayOf(0.4f, 0.55f, 0.8f), floatArrayOf(0.15f, 0.15f, 0.15f), floatArrayOf(0.8f, 0.8f, 0.8f))
        val change = colors.map { c -> lut.sample(c[0], c[1], c[2], o); (0..2).maxOf { kotlin.math.abs(o[it] - c[it]) } }.average()
        assertTrue("$change", change > 0.035)
    }

    @Test fun onlyFilmGlows() {
        val all = files.map { parseLook(it.nameWithoutExtension, it.readText()) }
        for (look in all) if (look.group.isNotEmpty()) assertEquals(look.id, 0f, look.glow, 0f)
        val glow = all.filter { it.group.isEmpty() }.associate { it.id to it.glow }
        for (id in listOf("neutral", "leica", "hasselblad", "canon")) assertEquals(id, 0f, glow.getValue(id), 0f)
        for ((id, g) in glow) if (id !in listOf("neutral", "leica", "hasselblad", "canon")) assertTrue(id, g in 0.05f..0.5f)
        assertTrue(glow.getValue("gold") > glow.getValue("provia"))
    }

    @Test fun theEditorHasWarmCoolAndBlackAndWhitePresetsBesidesTheFilms() {
        val groups = files.map { parseLook(it.nameWithoutExtension, it.readText()) }.groupBy { it.group }
        assertEquals(setOf("", "warm", "cool", "mono"), groups.keys)
        for (g in listOf("warm", "cool", "mono")) assertEquals(g, 4, groups.getValue(g).size)
        assertTrue(groups.getValue("mono").all { it.mono.size == 3 })
        val grey = FloatArray(3)
        for ((g, sign) in listOf("warm" to 1, "cool" to -1)) for (look in groups.getValue(g)) {
            bakeLook(look, Correction(), null).sample(0.6f, 0.6f, 0.6f, grey)
            assertTrue("${look.id} ${grey.toList()}", (grey[0] - grey[2]) * sign > 0.02f)
        }
    }
}
