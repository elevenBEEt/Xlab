package com.xlab.core.save

private val taken = Regex("^XLAB_\\d{8}_\\d{6}_\\d{3}")

/** What a photo, its original and its copies in other looks have in common, or null for other pictures. */
fun shotOf(fileName: String): String? = taken.find(fileName)?.value

private val described = Regex("^XLAB_\\d{8}_\\d{6}_\\d{3}_(Photo|HDR|Night|Manual)_")

/** For example XLAB_20261225_064056_123_HDR_Fuji-Velvia. Starts with the time, so names sort by it. */
fun photoName(shot: String, kind: String, label: String): String {
    val words = label.replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(40)
    return "${shot}_${kind}_${words.ifEmpty { "Look" }}"
}

private fun writtenKind(fileName: String): String? = described.find(fileName)?.groupValues?.get(1)

/** Photo, HDR, Night or Manual, read back from a file name. */
fun kindOf(fileName: String): String = writtenKind(fileName) ?: "Photo"

/** What the gallery writes on a photo, such as HDR and Fuji Velvia. Null for photos from before their names said it. */
fun labelOf(fileName: String): Pair<String, String>? = writtenKind(fileName)?.let { kind ->
    val look = fileName.replace(described, "").substringBeforeLast('.').replace(Regex(" \\(\\d+\\)$"), "")
    kind to look.replace('-', ' ')
}
