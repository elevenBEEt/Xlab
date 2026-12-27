package com.xlab.camera.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xlab.core.look.Look
import com.xlab.core.settings.Keys
import com.xlab.core.settings.Settings
import com.xlab.core.settings.Spec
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
    val sensor: () -> Unit = {},
    val heat: () -> Unit = {},
    val shareLog: () -> Unit = {},
    val export: () -> Unit = {},
    val import: () -> Unit = {},
    val resetAll: () -> Unit = {},
)

/** A pasted line break becomes a space. SingleLine only draws it as one, and a search would not find anything. */
val OneLine = InputTransformation {
    for (i in 0 until length) if (charAt(i) == '\n') replace(i, i + 1, " ")
}

private const val LOOKS = "Looks"
private const val APP = "App"

@Composable
fun SettingsScreen(settings: Settings, looks: List<Look>, act: SettingsActions) {
    val typed = rememberTextFieldState()
    val query = typed.text.toString()
    var asking by rememberSaveable { mutableStateOf(false) }
    val sections = specs.map { it.section }.filter { it.isNotEmpty() }.distinct().let { listOf(LOOKS) + it + APP }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenTitle("Settings", act.back)
        BasicTextField(
            typed, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics { contentDescription = "Search settings" },
            inputTransformation = OneLine, lineLimits = TextFieldLineLimits.SingleLine, textStyle = MaterialTheme.typography.bodyLarge.copy(color = Bright), cursorBrush = SolidColor(Bright),
            decorator = { field ->
                Row(Modifier.fillMaxWidth().height(48.dp).clip(CircleShape).background(Raised).padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    GlyphIcon(Glyph.SEARCH, color = Quiet)
                    Box(Modifier.weight(1f), Alignment.CenterStart) {
                        if (query.isEmpty()) Text("Search settings", color = Quiet, style = MaterialTheme.typography.bodyLarge)
                        field()
                    }
                }
            },
        )
        if (query.isNotBlank()) {
            val found = searchSpecs(query.trim())
            LazyColumn(contentPadding = PaddingValues(16.dp)) {
                item {
                    if (found.isEmpty()) Text("Nothing matches “${query.trim()}”. Try a shorter word.", Modifier.padding(horizontal = 16.dp), color = Quiet)
                    else CardGroup { SettingRows(found, settings, act.set) }
                }
            }
            return@Column
        }
        // The section being read, or the one just asked for: the last ones are too short to ever reach the top
        var asked by remember { mutableStateOf<Int?>(null) }
        val dragged by list.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(dragged) { if (dragged) asked = null }
        val reading by remember {
            derivedStateOf {
                val info = list.layoutInfo
                if (!list.canScrollForward && list.canScrollBackward) sections.lastIndex
                else info.visibleItemsInfo.firstOrNull { it.offset + it.size > (info.viewportEndOffset - info.viewportStartOffset) / 4 }?.index ?: 0
            }
        }
        val active = asked ?: reading
        val row = rememberLazyListState()
        LaunchedEffect(active) { row.animateScrollToItem(maxOf(0, active - 1)) }
        LazyRow(state = row, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            itemsIndexed(sections) { i, name ->
                ChoicePill(name, i == active) {
                    asked = i
                    scope.launch { list.animateScrollToItem(i) }
                }
            }
        }
        // one item per section, so the buttons above can jump to it
        LazyColumn(Modifier.weight(1f).padding(top = 10.dp), list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 48.dp)) {
            items(sections) { name ->
                SectionLabel(name, Modifier.padding(top = 18.dp))
                CardGroup {
                    when (name) {
                        LOOKS -> looks.forEachIndexed { i, look ->
                            if (i > 0) RowLine()
                            LookRow(look, settings, act.openLook)
                        }
                        APP -> {
                            ActionRow("Camera report", "What your phone's camera can do.", onClick = act.phone)
                            RowLine()
                            ActionRow("Measure sensor noise", "Tap, then keep the main lens covered for about half a minute. Helps against grain in dark photos.", onClick = act.sensor)
                            RowLine()
                            ActionRow("Compare shots", "Saves the same scene several ways, to judge the processing.", onClick = act.compare)
                            RowLine()
                            ActionRow("Record a RAW burst", "Raw frames for improving HDR and Night. Goes to Download/Xlab.", onClick = act.burst)
                            RowLine()
                            if (settings.on(Keys.TEST_MODE)) {
                                ActionRow("Heat test", "Works on 30 made-up photos in a row and writes to the log how long each took and how warm the phone was. Takes a few minutes and warms the phone.", onClick = act.heat)
                                RowLine()
                            }
                            ActionRow("Share the log", "What happened when something went wrong.", onClick = act.shareLog)
                            RowLine()
                            ActionRow("Export settings and looks", "Saves a file you can keep.", onClick = act.export)
                            RowLine()
                            ActionRow("Import settings and looks", "Replaces your settings with an exported file.", onClick = act.import)
                            RowLine()
                            ActionRow("Reset everything", "Settings and looks. Your photos stay.") { asking = true }
                        }
                        else -> SettingRows(specs.filter { it.section == name }, settings, act.set)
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
    Modifier.fillMaxWidth().clickable(role = Role.Button) { onOpen(look.id) }.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
) {
    PatchStrip(look, Modifier.width(84.dp).height(32.dp).clip(RoundedCornerShape(8.dp)))
    Text(look.fullName, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
    val note = listOfNotNull(
        "Starting look".takeIf { look.id == settings.text(Keys.DEFAULT_LOOK) }, "Hidden".takeIf { look.id in settings.hiddenLooks() },
    ).joinToString(", ")
    Text(note, style = MaterialTheme.typography.bodyMedium, color = Quiet)
}

@Composable
private fun SettingRows(shown: List<Spec>, settings: Settings, set: (String, String) -> Unit) = shown.forEachIndexed { i, spec ->
    key(spec.key) {
        if (i > 0) RowLine()
        SettingRow(spec, settings.text(spec.key)) { set(spec.key, it) }
    }
}

fun Settings.hiddenLooks(): Set<String> = text(Keys.HIDDEN_LOOKS).split(",").filter { it.isNotBlank() }.toSet()
