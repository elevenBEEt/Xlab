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

    @Test fun greysNeverGetDarkerAsLightRises() {
        val o = FloatArray(3)
        for (f in files) {
            val lut = bakeLook(parseLook(f.nameWithoutExtension, f.readText()), Correction(), null)
            var last = -1f
            for (i in 0..100) { lut.sample(i / 100f, i / 100f, i / 100f, o); assertTrue("${f.name} at $i", o[1] >= last); last = o[1] }
        }
    }

    @Test fun ordersAreDistinct() =
        assertEquals(files.size, files.map { parseLook("x", it.readText()).order }.distinct().size)
}
