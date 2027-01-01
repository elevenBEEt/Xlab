package com.xlab.camera.save

import android.content.Context
import com.xlab.camera.Diagnostics
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Share
import com.xlab.core.edit.parsePhotoEdit
import com.xlab.core.edit.taking
import com.xlab.core.look.CubeLut
import com.xlab.core.look.Look
import com.xlab.core.look.parseLook
import com.xlab.core.night.SensorPattern
import com.xlab.core.settings.Settings
import com.xlab.core.settings.parseSettings
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Replaces the file in one step, so a crash never leaves half of it. */
internal fun File.replaceText(text: String) {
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

/** Colors a person kept, to use them on other photos. */
data class Preset(
    val id: String, val name: String, val edit: PhotoEdit,
    /** What it changes. The rest of a photo stays as it is. */
    val shares: Set<Share> = Share.colors,
    val group: String = "",
    val favourite: Boolean = false,
    val hidden: Boolean = false,
    val order: Int = 0,
)

/** Each is a small file: its name, the edit in a line below, and what else there is to know in a third. */
class PresetStore(context: Context) {
    private val folder = File(context.filesDir, "presets").apply { mkdirs() }
    private val state = MutableStateFlow(load())
    val presets: StateFlow<List<Preset>> = state

    private fun files() = folder.listFiles { f -> f.extension == "preset" }.orEmpty().sortedBy { it.name }

    private fun load() = files().mapNotNull { f ->
        runCatching {
            val lines = f.readLines()
            val more = lines.getOrNull(2).orEmpty().split(";").associate { it.substringBefore("=") to it.substringAfter("=", "") }
            Preset(
                f.nameWithoutExtension, lines[0], checkNotNull(parsePhotoEdit(lines[1])),
                more["shares"]?.split(",")?.mapNotNull { name -> Share.entries.find { it.name == name } }?.toSet() ?: Share.colors,
                URLDecoder.decode(more["group"].orEmpty(), "UTF-8"), more["favourite"] == "true", more["hidden"] == "true", more["order"]?.toIntOrNull() ?: 0,
            )
        }.onFailure { Diagnostics.log("A preset could not be read", it) }.getOrNull()
    }.sortedBy { it.order }

    private fun line(text: String) = text.replace("\n", " ").trim()

    private fun write(p: Preset) = File(folder, "${p.id}.preset").replaceText(
        line(p.name).ifEmpty { "My preset" } + "\n" + PhotoEdit().taking(p.edit, p.shares intersect Share.colors).toText() +
            "\nshares=${p.shares.joinToString(",") { it.name }};group=${URLEncoder.encode(line(p.group), "UTF-8")};favourite=${p.favourite};hidden=${p.hidden};order=${p.order}",
    )

    /** Keeps the [shares] of [edit]. */
    fun add(name: String, edit: PhotoEdit, shares: Set<Share> = Share.colors, group: String = "") {
        var id = System.currentTimeMillis()
        while (File(folder, "$id.preset").exists()) id++
        write(Preset(id.toString(), name, edit, shares, group, order = (state.value.maxOfOrNull { it.order } ?: 0)))
        state.value = load()
    }

    /** Another name, group or edit for the preset with the same id. */
    fun change(preset: Preset) {
        if (state.value.none { it.id == preset.id }) return
        write(preset)
        state.value = load()
    }

    /** These two change places. Those between them stay where they are. */
    fun swap(id: String, other: String) {
        val all = state.value.toMutableList()
        val a = all.indexOfFirst { it.id == id }
        val b = all.indexOfFirst { it.id == other }
        if (a < 0 || b < 0) return
        all[a] = all[b].also { all[b] = all[a] }
        all.forEachIndexed { i, p -> if (p.order != i) write(p.copy(order = i)) }
        state.value = load()
    }

    fun delete(id: String) {
        File(folder, "$id.preset").delete()
        state.value = load()
    }

    fun deleteAll() {
        files().forEach { it.delete() }
        state.value = load()
    }
}

/** The pattern of this phone's sensor, once it was measured. Read when the first dark photo needs it. */
class PatternStore(context: Context) {
    private val file = File(context.filesDir, "sensor-pattern.bin")
    private var read = false
    private var kept: SensorPattern? = null

    @Synchronized fun get(): SensorPattern? {
        if (!read) {
            kept = runCatching { if (file.exists()) SensorPattern.of(file.readBytes()) else null }.onFailure { Diagnostics.log("The sensor pattern could not be read", it) }.getOrNull()
            read = true
        }
        return kept
    }

    @Synchronized fun set(pattern: SensorPattern) {
        // a half written file must never take the place of a good one
        val part = File(file.path + ".part")
        part.writeBytes(pattern.toBytes())
        check(part.renameTo(file)) { "The measurement could not be saved" }
        kept = pattern
        read = true
    }

    @Synchronized fun clear() {
        file.delete()
        kept = null
        read = true
    }
}
