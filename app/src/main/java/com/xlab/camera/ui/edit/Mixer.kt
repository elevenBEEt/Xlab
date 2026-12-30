package com.xlab.camera.ui.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Accent
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Quiet
import com.xlab.core.edit.Mix
import com.xlab.core.edit.families

/** In the order of [families]. */
private val familyColors = listOf(0xFFE5443B, 0xFFEF8A34, 0xFFECC83D, 0xFF58B256, 0xFF45B8B0, 0xFF3F7FE0, 0xFF8458D6, 0xFFD64FA8).map { Color(it) }

fun familyColor(k: Int) = familyColors[k]

@Composable
fun MixerPanel(mixer: List<Mix>, family: Int, choose: (Int) -> Unit, change: (List<Mix>, String) -> Unit, done: () -> Unit) =
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            families.forEachIndexed { k, f ->
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).selectable(k == family, role = Role.RadioButton) { choose(k) }
                        .semantics { contentDescription = f.name }.padding(top = 5.dp, bottom = 3.dp),
                    Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(36.dp).border(2.dp, if (k == family) Bright else Color.Transparent, CircleShape).padding(5.dp).clip(CircleShape).background(familyColors[k]))
                    Box(Modifier.size(5.dp).clip(CircleShape).background(if (mixer[k] != Mix()) Accent else Color.Transparent))
                }
            }
        }
        val m = mixer[family]
        fun set(to: Mix, what: String) = change(mixer.mapIndexed { k, old -> if (k == family) to else old }, "mixer.$family.$what")
        AdjustRow("Hue", m.hue, -1f..1f, hundred(m.hue), onDone = done) { set(m.copy(hue = it), "hue") }
        AdjustRow("Saturation", m.saturation, -1f..1f, hundred(m.saturation), onDone = done) { set(m.copy(saturation = it), "saturation") }
        AdjustRow("Lightness", m.lightness, -1f..1f, hundred(m.lightness), onDone = done) { set(m.copy(lightness = it), "lightness") }
        Text("Or touch a color in the photo to pick it.", Modifier.padding(horizontal = 18.dp, vertical = 6.dp), color = Quiet, style = MaterialTheme.typography.bodyMedium)
    }
