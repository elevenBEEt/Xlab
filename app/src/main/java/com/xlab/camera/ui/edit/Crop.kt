package com.xlab.camera.ui.edit

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.ChoicePill
import com.xlab.camera.ui.Glyph
import com.xlab.camera.ui.Quiet
import com.xlab.camera.ui.TextAction
import com.xlab.camera.ui.optionsOf
import com.xlab.core.render.Edit
import com.xlab.core.settings.Keys
import java.util.Locale

@Composable
internal fun CropPanel(edit: Edit, change: (Edit) -> Unit, turn: (Edit) -> Unit, done: () -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        optionsOf(Keys.ASPECT).forEach { (shape, label) -> ChoicePill(label, edit.shape == shape) { change(edit.copy(shape = shape)) } }
        Spacer(Modifier.width(8.dp))
        TextAction("Turn", glyph = Glyph.TURN) { change(edit.copy(quarter = (edit.quarter + 1) % 4)) }
    }
    AdjustRow("Straighten", edit.angle, -15f..15f, String.format(Locale.US, "%.1f°", edit.angle), onDone = done) { turn(edit.copy(angle = it)) }
    Text("Drag or pinch the photo to frame it.", Modifier.fillMaxWidth(), color = Quiet, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
}
