package com.xlab.camera.save

import android.content.Context
import com.xlab.camera.Diagnostics
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.parseLook
import com.xlab.core.settings.Settings
import com.xlab.core.settings.parseSettings
import java.io.File
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Replaces the file in one step, so a crash never leaves half of it. */
private fun File.replaceText(text: String) {
    val temp = File(parentFile, "$name.tmp")
    temp.writeText(text)
    check(temp.renameTo(this)) { "Could not save $name" }
}

class SettingsStore(context: Context) {
    private val file = File(context.filesDir, "settings.properties")
    private val state = MutableStateFlow(if (file.exists()) parseSettings(file.readText()) else Settings())
    val settings: StateFlow<Settings> = state

    fun set(key: String, value: String) = replace(state.value.with(key, value))

    fun replace(settings: Settings) {
        state.value = settings
        file.replaceText(settings.toText())
    }
}

/** Built-in looks come with the app. Changed and new ones are files that take their place. */
class LookStore(private val context: Context) {
    private val folder = File(context.filesDir, "looks").apply { mkdirs() }
    private val builtIn: Map<String, Look> = context.assets.list("looks").orEmpty()
        .filter { it.endsWith(".properties") }
        .associate { name ->
            val id = name.removeSuffix(".properties")
            id to parseLook(id, context.assets.open("looks/$name").bufferedReader().use { it.readText() })
        }
    private val state = MutableStateFlow(load())
    val looks: StateFlow<List<Look>> = state

    private fun files() = folder.listFiles { f -> f.extension == "properties" }.orEmpty()

    private fun load(): List<Look> =
        (builtIn + files().associate { it.nameWithoutExtension to parseLook(it.nameWithoutExtension, it.readText()) })
            .values.sortedWith(compareBy({ it.order }, { it.name }))

    fun changed(): Map<String, Look> = files().map { it.nameWithoutExtension }.toSet().let { ids -> state.value.filter { it.id in ids }.associateBy { it.id } }

    fun isBuiltIn(id: String) = id in builtIn
    fun isChanged(id: String) = File(folder, "$id.properties").exists()

    fun save(look: Look) {
        File(folder, "${look.id}.properties").replaceText(look.toText())
        state.value = load()
    }

    /** Returns a built-in look to how it came, or deletes one you made. */
    fun reset(id: String) {
        File(folder, "$id.properties").delete()
        state.value = load()
    }

    fun resetAll() {
        files().forEach { it.delete() }
        state.value = load()
    }

    /** Shows a change without keeping it yet, while a slider is moving. */
    fun show(look: Look) {
        state.value = state.value.map { if (it.id == look.id) look else it }
    }

    private val tables = ConcurrentHashMap<String, Optional<CubeLut>>()

    fun table(look: Look): CubeLut? = look.lutFile?.let { name ->
        tables.getOrPut(name) {
            Optional.ofNullable(
                runCatching {
                    val bytes = context.assets.open("looks/$name").use { it.readBytes() }
                    if (name.endsWith(".cube")) CubeLut.parse(bytes.decodeToString()) else CubeLut.parse(bytes)
                }.onFailure { Diagnostics.log("Color table $name could not be read", it) }.getOrNull(),
            )
        }.orElse(null)
    }
}
