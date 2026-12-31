package com.xlab.camera.ui.edit

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.camera.save.Preset
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.GlyphAction
import com.xlab.camera.ui.PatchStrip
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.edit.Share
import com.xlab.core.edit.changed
import com.xlab.core.edit.taking
import com.xlab.core.edit.withPreset
import com.xlab.core.look.Look

private const val FAVOURITES = "Favorites"
private const val MINE = "Mine"

private fun groupOf(look: Look) = when (look.group) {
    "warm" -> "Warm"
    "cool" -> "Cool"
    "mono" -> "B&W"
    else -> "Film"
}

private class Tile(val id: String, val name: String, val brand: String, val look: Look?, val chosen: Boolean, val choose: () -> Unit)

/** Whether [e] looks as this preset makes it. */
private fun Preset.fits(e: PhotoEdit) = e.taking(edit, shares) == e

/** What of [e] this preset decides, under all that makes it look as it does. Its name and group do not. */
private fun Preset.left(e: PhotoEdit) = Preset("", "", edit, shares) to PhotoEdit().taking(e, shares)

@Composable
internal fun PresetPanel(ui: EditUi, t: EditTools, act: EditActions) {
    val edit = ui.edit
    val film = ui.looks.find { it.id == edit.film }
    val shown = ui.mine.filter { !it.hidden }
    val untouched = edit.changed().none { it in Share.colors }
    // a preset that fits without having been put on here is there as strong as it was kept
    fun amountOf(p: Preset) = t.amounts[p.left(edit)] ?: if (p.fits(edit) && p.edit.changed().isNotEmpty()) 1f else null
    val last = t.laid?.let { p -> ui.mine.find { it.id == p.id } }
    // at an amount of 0 it changes nothing, and is still the one that was chosen
    val mine = last?.takeIf { amountOf(it) != null } ?: if (untouched) null else ui.mine.find { amountOf(it) != null }
    val kept = ui.mine.any { PhotoEdit().taking(it.edit, it.shares intersect Share.colors) == PhotoEdit().withColorsOf(edit) }
    var group by rememberSaveable { mutableStateOf(film?.let(::groupOf) ?: "Film") }
    var naming by rememberSaveable { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Preset?>(null) }
    var regrouping by remember { mutableStateOf<Preset?>(null) }
    val own = shown.map { it.group }.filter { it.isNotEmpty() }.distinct()
    val starred = ui.favourites.isNotEmpty() || shown.any { it.favourite }
    val groups = listOfNotNull(FAVOURITES.takeIf { starred }, "Film", "Warm", "Cool", "B&W", MINE) + own
    if (group !in groups) group = "Film"
    fun lay(p: Preset, by: Float) {
        // it replaces its parts whole, so another amount needs nothing of what was there before
        val to = edit.withPreset(p.edit, p.shares, by)
        t.laid = p
        t.amounts[p.left(to)] = by
        act.change(to, "preset.${p.id}")
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = EDGE), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            for (g in groups) WordTab(g, g == group) { group = g }
            PanelButton("+ Save", enabled = !untouched && !kept) { naming = true }
        }
        fun tile(p: Preset) = Tile(p.id, p.name, "", null, p.id == mine?.id) { act.done(); lay(p, 1f); act.done() }
        fun tile(l: Look) = Tile(l.id, l.name, l.brand, l, l.id == edit.film) { act.once(edit.copy(film = l.id, strength = 1f)) }
        val tiles = when (group) {
            FAVOURITES -> ui.looks.filter { it.id in ui.favourites }.map(::tile) + shown.filter { it.favourite }.map(::tile)
            MINE -> shown.filter { it.group.isEmpty() }.map(::tile)
            in own -> shown.filter { it.group == group }.map(::tile)
            else -> buildList {
                add(Tile("", "None", "No film", null, edit.film.isEmpty()) { act.once(edit.copy(film = "", strength = 1f)) })
                for (l in ui.looks) if (groupOf(l) == group || group == "B&W" && l.mono.isNotEmpty()) add(tile(l))
            }
        }
        if (tiles.isEmpty()) Text(
            "Change a photo until you like it, then tap Save. Its colors are kept here for your other photos.",
            Modifier.padding(horizontal = EDGE, vertical = 24.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium,
        ) else TileStrip(group, tiles, ui.samples)
        val chosenFilm = tiles.any { it.chosen && it.look != null }
        if (mine != null && tiles.any { it.id == mine.id }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    val by = amountOf(mine) ?: 1f
                    AdjustRow("Amount", by, 0f..2f, "${Math.round(by * 100)}", 1f, act.done) { lay(mine, it) }
                }
                // it changes places with the one beside it on the screen
                val beside = tiles.mapNotNull { tile -> ui.mine.find { it.id == tile.id } }
                val at = beside.indexOfFirst { it.id == mine.id }
                MoreMenu("More about ${mine.name}", listOfNotNull(
                    (if (mine.favourite) "Remove from favorites" else "Add to favorites") to { act.changePreset(mine.copy(favourite = !mine.favourite)) },
                    "Rename" to { renaming = mine },
                    "Change group" to { regrouping = mine },
                    beside.getOrNull(at - 1)?.let { "Move left" to { act.swapPresets(mine, it) } },
                    beside.getOrNull(at + 1)?.let { "Move right" to { act.swapPresets(mine, it) } },
                    "Hide" to { act.changePreset(mine.copy(hidden = true)) },
                    "Delete ${mine.name}" to { act.deletePreset(mine) },
                ), Modifier.padding(end = 6.dp))
            }
        } else if (film != null && chosenFilm) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { AdjustRow("Strength", edit.strength, 0f..2f, "${Math.round(edit.strength * 100)}", 1f, act.done) { act.change(edit.copy(strength = it), "strength") } }
            MoreMenu("More about ${film.name}", listOf(
                (if (film.id in ui.favourites) "Remove from favorites" else "Add to favorites") to { act.favouriteFilm(film.id, film.id !in ui.favourites) },
                "Hide" to { act.hideFilm(film.id) },
            ), Modifier.padding(end = 6.dp))
        }
        // changed since it was put on: the preset can be brought up to date
        if (group != "Film" && mine == null && last != null && !untouched) PanelRow { PanelButton("Update ${last.name}") { act.changePreset(last.copy(edit = edit)); t.laid = null } }
        val hidden = ui.mine.filter { it.hidden }
        if (group == MINE && hidden.isNotEmpty()) PanelRow { PanelButton("Show ${hidden.size} hidden") { hidden.forEach { act.changePreset(it.copy(hidden = false)) } } }
    }
    if (naming) KeepDialog(edit, own, { naming = false }) { name, shares, to ->
        act.keepPreset(name, shares, to)
        naming = false
        group = to.ifEmpty { MINE }
    }
    renaming?.let { p -> TypeDialog("Name your preset", p.name, KeyboardType.Text, "Save", { renaming = null }) { renaming = null; act.changePreset(p.copy(name = it.trim())) } }
    regrouping?.let { p ->
        TypeDialog("Group for ${p.name}", p.group.ifEmpty { MINE }, KeyboardType.Text, "Save", { regrouping = null }) {
            regrouping = null
            val to = it.trim().let { g -> if (g == MINE || g in listOf(FAVOURITES, "Film", "Warm", "Cool", "B&W")) "" else g }
            act.changePreset(p.copy(group = to))
            group = to.ifEmpty { MINE }
        }
    }
}

/** Name, group and what of the photo a new preset holds. */
@Composable
private fun KeepDialog(edit: PhotoEdit, groups: List<String>, close: () -> Unit, keep: (String, Set<Share>, String) -> Unit) {
    val name = rememberTextFieldState()
    val there = remember { edit.changed().filter { it in Share.colors }.toSet() }
    var shares by remember { mutableStateOf(there) }
    var group by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text("Name your preset") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(name, Modifier.fillMaxWidth(), label = { Text("Name") }, inputTransformation = InputTransformation.maxLength(30), lineLimits = TextFieldLineLimits.SingleLine, shape = RoundedCornerShape(16.dp))
                if (groups.isNotEmpty()) Row(Modifier.padding(top = 10.dp).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) { for (g in listOf("") + groups) ChoicePill(g.ifEmpty { MINE }, g == group) { group = g } }
                if (there.size > 1) ShareList(there, shares) { shares = it }
            }
        },
        confirmButton = { TextAction("Save", enabled = name.text.isNotBlank() && shares.isNotEmpty()) { keep(name.text.toString(), shares, group) } },
        dismissButton = { TextAction("Cancel", tone = Color.Transparent, onClick = close) },
    )
}

/** What is taken along, one line each. */
@Composable
internal fun ShareList(all: Collection<Share>, chosen: Set<Share>, change: (Set<Share>) -> Unit) = Column(Modifier.padding(top = 8.dp)) {
    for (s in Share.entries.filter { it in all }) Row(
        Modifier.fillMaxWidth().toggleable(s in chosen, role = Role.Checkbox) { change(if (it) chosen + s else chosen - s) }.heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(s in chosen, null, colors = CheckboxDefaults.colors(checkedColor = Accent, checkmarkColor = Bright))
        Text(s.label, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun TileStrip(group: String, tiles: List<Tile>, samples: Map<String, Bitmap>) {
    val list = rememberLazyListState()
    val chosen = tiles.indexOfFirst { it.chosen }
    LaunchedEffect(group, chosen) { if (chosen >= 0) list.animateScrollToItem(maxOf(0, chosen - 1)) }
    LazyRow(Modifier.fillMaxWidth().padding(top = 4.dp), list, contentPadding = PaddingValues(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(tiles, key = { it.id }) { tile ->
            Column(Modifier.width(92.dp).semantics { if (tile.brand.isNotEmpty()) stateDescription = tile.brand }.selectable(tile.chosen, role = Role.RadioButton, onClick = tile.choose)) {
                Box(Modifier.fillMaxWidth().height(100.dp).border(2.dp, if (tile.chosen) Accent else Color.Transparent, RoundedCornerShape(10.dp)).padding(3.dp)) {
                    val inside = Modifier.fillMaxSize().clip(RoundedCornerShape(7.dp))
                    val sample = samples[tile.id]
                    if (sample != null) Image(sample.asImageBitmap(), null, inside, contentScale = ContentScale.Crop)
                    else if (tile.look != null) PatchStrip(tile.look, inside) else Box(inside.background(Raised))
                }
                Text(tile.name, Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 3.dp), textAlign = TextAlign.Center, color = if (tile.chosen) Bright else Quiet, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** More about one thing, behind three dots. */
@Composable
internal fun MoreMenu(description: String, items: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        GlyphAction(Glyph.MORE, description) { open = true }
        DropdownMenu(open, { open = false }, containerColor = Raised) {
            for ((name, does) in items) DropdownMenuItem({ Text(name, style = MaterialTheme.typography.bodyLarge) }, onClick = { open = false; does() })
        }
    }
}
