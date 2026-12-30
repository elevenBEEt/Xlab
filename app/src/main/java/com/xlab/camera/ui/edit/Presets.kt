package com.xlab.camera.ui.edit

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.PatchStrip
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.PhotoEdit
import com.xlab.core.look.Look

private val groups = listOf("Film", "Warm", "Cool", "B&W", "Mine")

private fun groupOf(look: Look) = when (look.group) {
    "warm" -> "Warm"
    "cool" -> "Cool"
    "mono" -> "B&W"
    else -> "Film"
}

private class Tile(val id: String, val name: String, val brand: String, val look: Look?, val chosen: Boolean, val choose: () -> Unit)

@Composable
fun PresetPanel(ui: EditUi, act: EditActions) {
    val edit = ui.edit
    val film = ui.looks.find { it.id == edit.film }
    val mine = ui.mine.find { edit.sameColorsAs(it.edit) }
    var group by rememberSaveable { mutableStateOf(film?.let(::groupOf) ?: "Film") }
    var naming by rememberSaveable { mutableStateOf(false) }
    val untouched = edit.sameColorsAs(PhotoEdit())
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            for (g in groups) ChoicePill(g, g == group) { group = g }
            TextAction("+ Save", enabled = !untouched && mine == null) { naming = true }
            TextAction("Reset", enabled = !untouched) { act.once(edit.withColorsOf(PhotoEdit())) }
        }
        val tiles = if (group == "Mine") ui.mine.map { p -> Tile(p.id, p.name, "", null, p.id == mine?.id) { act.once(edit.withColorsOf(p.edit)) } } else buildList {
            add(Tile("", "None", "No film", null, edit.film.isEmpty()) { act.once(edit.copy(film = "", strength = 1f)) })
            for (l in ui.looks) if (groupOf(l) == group || group == "B&W" && l.mono.isNotEmpty()) {
                add(Tile(l.id, l.name, l.brand, l, l.id == edit.film) { act.once(edit.copy(film = l.id, strength = 1f)) })
            }
        }
        if (tiles.isEmpty()) Text(
            "Change a photo until you like it, then tap Save. Its colors are kept here for your other photos.",
            Modifier.padding(horizontal = 18.dp, vertical = 24.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium,
        ) else TileStrip(group, tiles, ui.samples)
        if (group == "Mine") {
            if (mine != null) TextAction("Delete ${mine.name}", Modifier.padding(horizontal = 14.dp), glyph = Glyph.DELETE, tone = Color.Transparent) { act.deletePreset(mine) }
        } else if (film != null) AdjustRow("Strength", edit.strength, 0f..1f, "${Math.round(edit.strength * 100)}", 1f, act.done) { act.change(edit.copy(strength = it), "strength") }
    }
    if (naming) NamePreset({ naming = false }) {
        act.keepPreset(it)
        naming = false
        group = "Mine"
    }
}

@Composable
private fun NamePreset(close: () -> Unit, keep: (String) -> Unit) {
    val name = rememberTextFieldState()
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text("Name your preset") },
        text = { OutlinedTextField(name, Modifier.fillMaxWidth(), label = { Text("Name") }, inputTransformation = InputTransformation.maxLength(30), lineLimits = TextFieldLineLimits.SingleLine, shape = RoundedCornerShape(16.dp)) },
        confirmButton = { TextAction("Save", enabled = name.text.isNotBlank()) { keep(name.text.toString()) } },
        dismissButton = { TextAction("Cancel", tone = Color.Transparent, onClick = close) },
    )
}

@Composable
private fun TileStrip(group: String, tiles: List<Tile>, samples: Map<String, Bitmap>) {
    val list = rememberLazyListState()
    val chosen = tiles.indexOfFirst { it.chosen }
    LaunchedEffect(group, chosen) { if (chosen >= 0) list.animateScrollToItem(maxOf(0, chosen - 1)) }
    LazyRow(Modifier.fillMaxWidth().padding(top = 8.dp), list, contentPadding = PaddingValues(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(tiles, key = { it.id }) { tile ->
            Column(Modifier.width(92.dp).selectable(tile.chosen, role = Role.RadioButton, onClick = tile.choose)) {
                Box(Modifier.fillMaxWidth().height(66.dp).border(2.dp, if (tile.chosen) Accent else Color.Transparent, RoundedCornerShape(10.dp)).padding(3.dp)) {
                    val inside = Modifier.fillMaxSize().clip(RoundedCornerShape(7.dp))
                    val sample = samples[tile.id]
                    if (sample != null) Image(sample.asImageBitmap(), null, inside, contentScale = ContentScale.Crop)
                    else if (tile.look != null) PatchStrip(tile.look, inside) else Box(inside.background(Raised))
                }
                val text = Modifier.padding(start = 4.dp)
                Text(tile.name, text, color = if (tile.chosen) Bright else Quiet, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(tile.brand, text, color = Quiet, style = MaterialTheme.typography.labelSmall, maxLines = 1)
            }
        }
    }
}
