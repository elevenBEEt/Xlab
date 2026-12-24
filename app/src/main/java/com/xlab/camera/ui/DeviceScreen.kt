package com.xlab.camera.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun DeviceScreen(report: String, onBack: () -> Unit, onShare: () -> Unit) = Column(Modifier.fillMaxSize()) {
    ScreenTitle("Camera report", onBack)
    FilledAction("Share", Modifier.padding(horizontal = 20.dp, vertical = 12.dp), onClick = onShare)
    SelectionContainer(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Text(report, style = MaterialTheme.typography.bodyMedium)
    }
}
