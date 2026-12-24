package com.xlab.core.save

private val taken = Regex("^XLAB_\\d{8}_\\d{6}_\\d{3}")

/** What a photo, its original and its copies in other looks have in common, or null for other pictures. */
fun shotOf(fileName: String): String? = taken.find(fileName)?.value
