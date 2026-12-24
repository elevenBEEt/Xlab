package com.xlab.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xlab.core.look.Look
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import com.xlab.core.settings.searchSpecs
import com.xlab.core.settings.specs
import kotlinx.coroutines.launch

class SettingsActions(
    val back: () -> Unit = {},
    val set: (String, String) -> Unit = { _, _ -> },
    val openLook: (String) -> Unit = {},
    val phone: () -> Unit = {},
    val compare: () -> Unit = {},
    val burst: () -> Unit = {},
    val shareLog: () -> Unit = {},
    val export: () -> Unit = {},
    val import: () -> Unit = {},
    val resetAll: () -> Unit = {},
)

private const val LOOKS = "Looks"
private const val APP = "App"

@Composable
fun SettingsScreen(settings: Settings, looks: List<Look>, act: SettingsActions) {
    var query by rememberSaveable { mutableStateOf("") }
    var asking by rememberSaveable { mutableStateOf(false) }
    val sections = specs.map { it.section }.filter { it.isNotEmpty() }.distinct().let { listOf(LOOKS) + it + APP }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenTitle("Settings", act.back)
        BasicTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).semantics { contentDescription = "Search settings" },
            singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Bright), cursorBrush = SolidColor(Bright),
            decorationBox = { field ->
                Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(Raised).padding(horizontal = 16.dp), Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Search settings", color = Quiet, style = MaterialTheme.typography.bodyLarge)
                    field()
                }
            },
        )
        if (query.isNotBlank()) {
            val found = searchSpecs(query.trim())
            LazyColumn(contentPadding = PaddingValues(20.dp)) {
                if (found.isEmpty()) item { Text("Nothing matches “${query.trim()}”. Try a shorter word.", color = Quiet) }
                items(found, key = { it.key }) { spec -> SettingRow(spec, settings.text(spec.key)) { act.set(spec.key, it) } }
            }
            return@Column
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 8.dp)) {
            items(sections) { name -> TextAction(name) { scope.launch { list.animateScrollToItem(sections.indexOf(name)) } } }
        }
        // one item per section, so the buttons above can jump to it
        LazyColumn(Modifier.weight(1f), list, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 48.dp)) {
            items(sections) { name ->
                Column(Modifier.padding(top = 22.dp)) {
                    Text(name, Modifier.padding(bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    when (name) {
                        LOOKS -> looks.forEach { LookRow(it, settings, act.openLook) }
                        APP -> {
                            ActionRow("Camera report", "What your phone's camera can do.", act.phone)
                            ActionRow("Compare shots", "Saves the same scene several ways, to judge the processing.", act.compare)
                            ActionRow("Record a RAW burst", "Raw frames for improving HDR and Night. Goes to Download/Xlab.", act.burst)
                            ActionRow("Share the log", "What happened when something went wrong.", act.shareLog)
                            ActionRow("Export settings and looks", "Saves a file you can keep.", act.export)
                            ActionRow("Import settings and looks", "Replaces your settings with an exported file.", act.import)
                            ActionRow("Reset everything", "Settings and looks. Your photos stay.") { asking = true }
                        }
                        else -> specs.filter { it.section == name }.forEach { spec -> SettingRow(spec, settings.text(spec.key)) { act.set(spec.key, it) } }
                    }
                }
            }
        }
    }
    if (asking) AlertDialog(
        onDismissRequest = { asking = false }, containerColor = Raised,
        title = { Text("Reset everything?") },
        text = { Text("Your settings go back to the start, and looks you changed or made are deleted. Photos stay.", color = Quiet) },
        confirmButton = { TextAction("Reset everything") { asking = false; act.resetAll() } },
        dismissButton = { TextAction("Keep") { asking = false } },
    )
}

@Composable
private fun LookRow(look: Look, settings: Settings, onOpen: (String) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(look.id) }.padding(vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    PatchStrip(look, Modifier.width(92.dp).height(32.dp).clip(RoundedCornerShape(3.dp)))
    Text(look.fullName, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    val note = listOfNotNull(
        "Starting look".takeIf { look.id == settings.text(Keys.DEFAULT_LOOK) }, "Hidden".takeIf { look.id in settings.hiddenLooks() },
    ).joinToString(", ")
    Text(note, style = MaterialTheme.typography.bodyMedium, color = Quiet)
}

@Composable
private fun ActionRow(title: String, help: String, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(vertical = 12.dp)) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    Text(help, style = MaterialTheme.typography.bodyMedium, color = Quiet)
}

fun Settings.hiddenLooks(): Set<String> = text(Keys.HIDDEN_LOOKS).split(",").filter { it.isNotBlank() }.toSet()
