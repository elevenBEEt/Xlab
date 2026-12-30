package com.xlab.camera.ui.edit

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Segments
import com.xlab.camera.ui.optionsOf
import com.xlab.core.render.Extras
import com.xlab.core.settings.Keys

@Composable
internal fun ExtrasPanel(extras: Extras, glows: Boolean, change: (Extras) -> Unit, glow: (Extras) -> Unit, done: () -> Unit) = Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
    @Composable
    fun Line(name: String, content: @Composable () -> Unit) = if (LocalDensity.current.fontScale > 1.5f) Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.spacedBy(4.dp)) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        // the largest letters need more room than there is
        Box(Modifier.horizontalScroll(rememberScrollState())) { content() }
    } else Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(name, style = MaterialTheme.typography.bodyLarge)
        content()
    }
    Line("Border") { Segments(optionsOf(Keys.BORDER), extras.border) { change(extras.copy(border = it)) } }
    Line("Light leak") { Segments(optionsOf(Keys.LEAK), extras.leak) { change(extras.copy(leak = it)) } }
    Line("Date") { Segments(listOf("false" to "Off", "true" to "On"), extras.date.toString()) { change(extras.copy(date = it == "true")) } }
    if (glows) AdjustRow("Film glow", extras.glow, 0f..1.5f, "${Math.round(extras.glow * 100)}", 1f, done) { glow(extras.copy(glow = it)) }
}
