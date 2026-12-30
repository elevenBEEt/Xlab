package com.xlab.core.edit

/** What was done, so it can be undone. Values that follow each other under one [key] are one step, until [settled]. */
data class History<T>(val now: T, private val before: List<T> = emptyList(), private val after: List<T> = emptyList(), private val key: String? = null) {
    val canUndo get() = before.isNotEmpty()
    val canRedo get() = after.isNotEmpty()
    /** What one step back and one step forward lead to. */
    val previous get() = before.lastOrNull()
    val next get() = after.firstOrNull()

    fun put(value: T, key: String): History<T> = when {
        value == now -> this
        // back where this step began, so there is nothing to take back
        key == this.key && value == previous -> History(value, before.dropLast(1))
        key == this.key && canUndo -> copy(now = value, after = emptyList())
        // enough for a long evening, and brush strokes do not fill the memory
        else -> History(value, (before + now).takeLast(200), emptyList(), key)
    }

    /** The finger was lifted. */
    fun settled() = copy(key = null)

    fun undo() = if (canUndo) History(before.last(), before.dropLast(1), listOf(now) + after) else this
    fun redo() = if (canRedo) History(after.first(), before + now, after.drop(1)) else this
}
