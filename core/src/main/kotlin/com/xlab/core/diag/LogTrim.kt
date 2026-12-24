package com.xlab.core.diag

/** Appends a line and drops the oldest whole lines so the log stays within [maxChars]. */
fun appendTrimmed(existing: String, line: String, maxChars: Int): String {
    var text = existing + line + "\n"
    while (text.length > maxChars) {
        val cut = text.indexOf('\n')
        if (cut < 0 || cut == text.length - 1) return text.takeLast(maxChars)
        text = text.substring(cut + 1)
    }
    return text
}
