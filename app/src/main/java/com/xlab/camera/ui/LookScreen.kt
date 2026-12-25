package com.xlab.camera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.xlab.core.look.Look
import kotlinx.coroutines.flow.drop

class LookActions(
    val back: () -> Unit = {},
    val save: (Look) -> Unit = {},
    val duplicate: () -> Unit = {},
    val reset: () -> Unit = {},
    val hide: (Boolean) -> Unit = {},
    val start: () -> Unit = {},
    val move: (Int) -> Unit = {},
    val favourite: (Boolean) -> Unit = {},
)

@Composable
fun LookScreen(look: Look, sample: Bitmap?, builtIn: Boolean, changed: Boolean, hidden: Boolean, isStart: Boolean, favourite: Boolean, act: LookActions) {
    Column(Modifier.fillMaxSize().imePadding()) {
        // For a look someone made, resetting means deleting it. That stays at the bottom, where nobody hits it by accident.
        ScreenTitle(look.fullName, act.back) { if (builtIn && changed) TextAction("Reset", onClick = act.reset) }
        // stays in view while the sliders scroll under it
        if (sample != null) Box(Modifier.fillMaxWidth().height(248.dp).padding(horizontal = 16.dp, vertical = 8.dp), Alignment.Center) {
            Image(
                sample.asImageBitmap(), "Your last photo with this look",
                Modifier.aspectRatio(sample.width.toFloat() / sample.height, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(16.dp)),
            )
        }
        PatchStrip(look, Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(if (sample == null) 96.dp else 40.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
            if (!builtIn) key(look.id) {
                val name = rememberTextFieldState(look.name)
                val now by rememberUpdatedState(look)
                val save by rememberUpdatedState(act.save)
                LaunchedEffect(name) {
                    snapshotFlow { name.text.toString() }.drop(1).collect { if (it.isNotBlank()) save(now.copy(name = it.trim())) }
                }
                OutlinedTextField(
                    name, Modifier.fillMaxWidth(), label = { Text("Name") }, inputTransformation = OneLine.maxLengthTrim(30),
                    lineLimits = TextFieldLineLimits.SingleLine, shape = RoundedCornerShape(16.dp), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            }
            CardGroup {
                controls.forEachIndexed { i, c ->
                    if (i > 0) RowLine()
                    SliderRow(c.name, c.help, c.get(look), c.range) { act.save(c.set(look, it)) }
                }
            }
            CardGroup {
                ToggleRow("Favourite", "Comes first in the camera. Holding its picture there does the same.", favourite, act.favourite)
                RowLine()
                ToggleRow("Show in the camera", "", !hidden) { act.hide(!it) }
                RowLine()
                ActionRow(if (isStart) "This is your starting look" else "Make this the starting look", enabled = !isStart, onClick = act.start)
                RowLine()
                ActionRow("Move earlier") { act.move(-1) }
                RowLine()
                ActionRow("Move later") { act.move(1) }
                RowLine()
                ActionRow("Make a copy", onClick = act.duplicate)
                RowLine()
                if (!builtIn) ActionRow("Delete this look", onClick = act.reset)
                else ActionRow("Undo my changes to this look", enabled = changed, onClick = act.reset)
            }
        }
    }
}
