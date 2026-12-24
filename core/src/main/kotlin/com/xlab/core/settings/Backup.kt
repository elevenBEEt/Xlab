package com.xlab.core.settings

import com.xlab.core.look.Look
import com.xlab.core.look.parseLook
import java.io.StringReader
import java.io.StringWriter
import java.util.Properties

private val safeId = Regex("[A-Za-z0-9_-]{1,64}")

fun exportBackup(settings: Settings, looks: Map<String, Look>): String {
    val p = Properties()
    p["xlab.backup"] = "1"
    p["settings"] = settings.toText()
    looks.forEach { (id, look) -> p["look.$id"] = look.toText() }
    return StringWriter().also { p.store(it, null) }.toString()
}

/** Null when the text is not a backup made by this app. */
fun importBackup(text: String): Pair<Settings, Map<String, Look>>? {
    val p = Properties()
    if (runCatching { p.load(StringReader(text)) }.isFailure || p.getProperty("xlab.backup") != "1") return null
    val looks = p.stringPropertyNames().filter { it.startsWith("look.") }
        .map { it.removePrefix("look.") }.filter(safeId::matches)
        .associateWith { parseLook(it, p.getProperty("look.$it")) }
    return parseSettings(p.getProperty("settings").orEmpty()) to looks
}
