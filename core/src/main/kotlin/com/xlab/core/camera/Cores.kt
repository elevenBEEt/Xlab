package com.xlab.core.camera

import java.io.File

/** What the processor's cores are like. How much memory each has close by decides how large the parts of a picture may be. */
fun coresIn(folder: File = File("/sys/devices/system/cpu")): String {
    fun File.line() = runCatching { readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
    val cores = folder.list().orEmpty().filter { Regex("cpu\\d+").matches(it) }.sortedBy { it.drop(3).toInt() }.map { name ->
        val speed = File(folder, "$name/cpufreq/cpuinfo_max_freq").line()?.toLongOrNull()?.let { "${it / 1000} MHz" } ?: "unknown speed"
        val caches = (0..4).mapNotNull { File(folder, "$name/cache/index$it/size").line() }
        "with $speed and " + if (caches.isEmpty()) "unknown caches" else "caches of ${caches.joinToString(" ")}"
    }
    return cores.groupingBy { it }.eachCount().entries.joinToString { (core, n) -> "$n $core" }.ifEmpty { "not reported" }
}
