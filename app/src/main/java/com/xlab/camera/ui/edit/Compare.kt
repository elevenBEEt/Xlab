package com.xlab.camera.ui.edit

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.xlab.camera.ui.Bright
import com.xlab.camera.ui.Ink
import com.xlab.camera.ui.Raised

/** Shows the photo as it was for as long as it is held. For tools that need the touches on the photo themselves. */
@Composable
internal fun CompareButton(comparing: Boolean, compare: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val hold by rememberUpdatedState(compare)
    val now by rememberUpdatedState(comparing)
    Box(
        modifier.padding(end = 10.dp).sizeIn(minWidth = 48.dp, minHeight = 48.dp).pointerInput(Unit) {
            detectTapGestures(onPress = {
                hold(true)
                // also when another finger leaves this tool meanwhile
                try { tryAwaitRelease() } finally { hold(false) }
            })
        }.semantics(mergeDescendants = true) {
            role = Role.Button
            onClick(if (now) "Show it as it will be" else "Show it as it was") { hold(!now); true }
        },
        Alignment.Center,
    ) {
        Text(
            "Compare", Modifier.clip(CircleShape).background(if (comparing) Bright else Raised.copy(alpha = 0.85f)).padding(horizontal = 14.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelLarge, color = if (comparing) Ink else Bright, maxLines = 1,
        )
    }
}
