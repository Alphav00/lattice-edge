package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph

private val tabs = listOf("Chat", "Settings", "Status")

@Composable
fun AppRoot(graph: AppGraph) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val pending by graph.broker.pending.collectAsStateWithLifecycle()

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                tabs.forEachIndexed { i, label ->
                    TextButton(onClick = { tab = i }) {
                        Text(label, fontWeight = if (tab == i) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
            HorizontalDivider()
            Box(Modifier.weight(1f)) {
                when (tab) {
                    0 -> ChatScreen(graph)
                    1 -> SettingsScreen(graph)
                    else -> StatusScreen(graph)
                }
            }
        }
    }

    // In-app confirmation for any tool with side effects (set_timer, open_url, remember).
    pending?.let { req ->
        AlertDialog(
            onDismissRequest = { graph.broker.answer(req.id, false) },
            title = { Text("Allow ${req.tool}?") },
            text = { Text(req.summary) },
            confirmButton = { TextButton(onClick = { graph.broker.answer(req.id, true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { graph.broker.answer(req.id, false) }) { Text("Deny") } },
        )
    }
}
