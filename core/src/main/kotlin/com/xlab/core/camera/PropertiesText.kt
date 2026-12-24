package com.xlab.core.camera

/** Simple key=value text readable by java.util.Properties. Arrays become comma lists. */
fun propertiesText(entries: List<Pair<String, Any?>>): String = entries.joinToString("") { (key, value) ->
    val text = when (value) {
        null -> ""
        is FloatArray -> value.joinToString(",")
        is IntArray -> value.joinToString(",")
        else -> value.toString().replace("\\", "\\\\").replace("\n", " ")
    }
    "$key=$text\n"
}
