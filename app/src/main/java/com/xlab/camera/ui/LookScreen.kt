package com.xlab.camera.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.xlab.core.look.Look

class LookActions(
    val back: () -> Unit = {},
    val save: (Look) -> Unit = {},
    val duplicate: () -> Unit = {},
    val reset: () -> Unit = {},
    val hide: (Boolean) -> Unit = {},
    val start: () -> Unit = {},
    val move: (Int) -> Unit = {},
)

@Composable
fun LookScreen(look: Look, sample: Bitmap?, builtIn: Boolean, changed: Boolean, hidden: Boolean, isStart: Boolean, act: LookActions) {
    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenTitle(look.fullName, act.back)
        // stays in view while the sliders scroll under it
        if (sample != null) Image(sample.asImageBitmap(), "Your last photo with this look", Modifier.fillMaxWidth().height(240.dp).padding(vertical = 8.dp))
        PatchStrip(look, Modifier.fillMaxWidth().height(if (sample == null) 96.dp else 40.dp).padding(horizontal = 20.dp).clip(RoundedCornerShape(4.dp)))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
            if (!builtIn) {
                var name by remember(look.id) { mutableStateOf(look.name) }
                OutlinedTextField(
                    name, { name = it.take(30); if (name.isNotBlank()) act.save(look.copy(name = name.trim())) }, Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    label = { Text("Name") }, singleLine = true, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            }
            controls.forEach { c -> SliderRow(c.name, c.help, c.get(look), c.range) { act.save(c.set(look, it)) } }
            ToggleRow("Show in the camera", "", !hidden) { act.hide(!it) }
            TextAction(if (isStart) "This is your starting look" else "Make this the starting look", enabled = !isStart, onClick = act.start)
            TextAction("Move earlier") { act.move(-1) }
            TextAction("Move later") { act.move(1) }
            TextAction("Make a copy", onClick = act.duplicate)
            if (!builtIn) TextAction("Delete this look", onClick = act.reset)
            else TextAction("Undo my changes to this look", enabled = changed, onClick = act.reset)
        }
    }
}
