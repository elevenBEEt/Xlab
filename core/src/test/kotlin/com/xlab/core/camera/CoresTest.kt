package com.xlab.core.camera

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class CoresTest {
    private val folder: File = Files.createTempDirectory("cpu").toFile().apply { deleteOnExit() }

    private fun core(i: Int, speed: String?, vararg caches: String) {
        val core = File(folder, "cpu$i").apply { mkdirs() }
        if (speed != null) File(core, "cpufreq").apply { mkdirs() }.let { File(it, "cpuinfo_max_freq").writeText("$speed\n") }
        caches.forEachIndexed { k, size -> File(core, "cache/index$k").apply { mkdirs() }.let { File(it, "size").writeText("$size\n") } }
    }

    @Test fun coresThatAreAlikeAreToldOnce() {
        for (i in 0..5) core(i, "2000000", "32K", "32K", "128K", "1024K")
        for (i in 6..7) core(i, "2200000", "64K", "64K", "256K", "1024K")
        File(folder, "cpufreq").mkdirs() // lies there too, but is no core
        assertEquals("6 with 2000 MHz and caches of 32K 32K 128K 1024K, 2 with 2200 MHz and caches of 64K 64K 256K 1024K", coresIn(folder))
    }

    @Test fun aPhoneThatKeepsItToItselfIsNoProblem() {
        core(0, null)
        assertEquals("1 with unknown speed and unknown caches", coresIn(folder))
        assertEquals("not reported", coresIn(File(folder, "nowhere")))
    }
}
