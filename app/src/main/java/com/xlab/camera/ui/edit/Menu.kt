package com.xlab.camera.ui.edit

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.Raised
import com.xlab.camera.ui.TextAction
import com.xlab.core.edit.Share
import com.xlab.core.edit.changed

/** What can be done with the open tool, [here], and with the whole edit. */
@Composable
internal fun EditMenu(ui: EditUi, act: EditActions, ready: Boolean, here: List<Pair<String, () -> Unit>>) {
    val edit = ui.edit
    var copying by remember { mutableStateOf(false) }
    if (!ready) Spacer(Modifier.width(48.dp)) else MoreMenu("More", modifier = Modifier.onPhoto(), items = buildList {
        addAll(here)
        add("Copy settings" to { copying = true })
        if (ui.canPaste) add("Paste settings" to { act.done(); act.paste() })
        if (ui.canRepeat) add("Same as last photo" to { act.done(); act.repeat() })
        add((if (ui.showsHistogram) "Hide histogram" else "Show histogram") to { act.histogram(!ui.showsHistogram) })
        if (edit != ui.opened) add("Back to how it opened" to { act.once(ui.opened) })
        if (edit != ui.taken && ui.taken != ui.opened) add("Back to how it was taken" to { act.once(ui.taken) })
    })
    if (copying) CopyDialog(ui.changed, { copying = false }) { copying = false; act.copy(it) }
}

@Composable
private fun CopyDialog(there: Set<Share>, close: () -> Unit, copy: (Set<Share>) -> Unit) {
    // a crop rarely fits another photo
    var chosen by remember { mutableStateOf(there - Share.CUT) }
    AlertDialog(
        onDismissRequest = close, containerColor = Raised,
        title = { Text("Copy settings") },
        text = { if (there.isEmpty()) Text("Nothing is changed about this photo yet.", color = Quiet) else Column(Modifier.verticalScroll(rememberScrollState())) { ShareList(there, chosen) { chosen = it } } },
        confirmButton = { TextAction("Copy", enabled = chosen.isNotEmpty()) { copy(chosen) } },
        dismissButton = { TextAction("Cancel", tone = Color.Transparent, onClick = close) },
    )
}

/** How much of the photo is how bright, from black on the left to white on the right, in each of its three colors. */
@Composable
internal fun Histogram(all: List<Float>, colors: List<List<Float>>, modifier: Modifier) = Canvas(
    modifier.size(128.dp, 60.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.5f)).semantics { contentDescription = "Histogram"; stateDescription = if (colors.size == 3) "Red, green and blue" else "Brightness" },
) {
    fun shape(v: List<Float>, color: Color) = drawPath(Path().apply {
        moveTo(0f, size.height)
        v.forEachIndexed { i, y -> for (x in listOf(i, i + 1)) lineTo(x * size.width / v.size, size.height * (1f - 0.94f * y)) }
        lineTo(size.width, size.height)
        close()
    }, color, blendMode = BlendMode.Screen)
    if (colors.size == 3) colors.forEachIndexed { k, v -> shape(v, listOf(Color(0xFFB03028), Color(0xFF2C8A45), Color(0xFF2F5FC4))[k]) } else shape(all, Color(0xFF9A9A9A))
}
