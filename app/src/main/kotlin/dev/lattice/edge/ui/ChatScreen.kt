package dev.lattice.edge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.engine.OwuiModel
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.ui.theme.BubbleShape
import dev.lattice.edge.ui.theme.Halo
import dev.lattice.edge.ui.theme.bevel
import dev.lattice.edge.ui.theme.haloFor
import dev.lattice.edge.ui.theme.pressFeedback
import androidx.compose.foundation.interaction.MutableInteractionSource
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(graph: AppGraph) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val messages by graph.chat.messages.collectAsStateWithLifecycle(initialValue = emptyList())
    val streaming by graph.chat.streaming.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var models by remember { mutableStateOf<List<OwuiModel>>(emptyList()) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    LaunchedEffect(Unit) { models = runCatching { graph.owui.listModels() }.getOrDefault(emptyList()) }
    LaunchedEffect(messages.size, streaming?.text?.length) {
        val count = messages.size + if (streaming != null) 1 else 0
        if (count > 0) listState.scrollToItem(count - 1)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            RouteMode.entries.forEachIndexed { i, mode ->
                SegmentedButton(
                    selected = settings.routeMode == mode,
                    onClick = { scope.launch { graph.settings.setRouteMode(mode) } },
                    shape = SegmentedButtonDefaults.itemShape(index = i, count = RouteMode.entries.size),
                ) { Text(mode.name.lowercase().replaceFirstChar { it.uppercase() }) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Private")
            Spacer(Modifier.width(4.dp))
            Switch(checked = settings.privateMode, onCheckedChange = { v -> scope.launch { graph.settings.setPrivate(v) } })
            Spacer(Modifier.weight(1f))
            ModelPicker(settings.choice, models) { c -> scope.launch { graph.settings.setChoice(c) } }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(messages, key = { it.id }) { Bubble(it) }
            streaming?.let { s ->
                item(key = "streaming") {
                    val badge = s.engine?.let { badgeText(it.name, s.fallbackFrom?.name) } ?: "routing..."
                    BubbleBox(
                        user = false, text = s.text.ifEmpty { "..." }, badge = badge,
                        halo = haloFor(s.engine, s.fallbackFrom != null, failed = false),
                    )
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message") },
                maxLines = 5,
            )
            Spacer(Modifier.width(8.dp))
            val sendInteraction = remember { MutableInteractionSource() }
            Button(
                interactionSource = sendInteraction,
                modifier = Modifier.pressFeedback(sendInteraction),
                enabled = input.isNotBlank() && streaming == null,
                onClick = {
                    val text = input.trim()
                    input = ""
                    // App scope: the reply keeps streaming if the user switches tabs.
                    graph.appScope.launch { graph.chat.send(text) }
                },
            ) { Text("Send") }
        }
    }
}

@Composable
private fun ModelPicker(choice: ModelChoice, models: List<OwuiModel>, onPick: (ModelChoice) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val label = when (choice) {
        ModelChoice.Auto -> "Model: Auto"
        is ModelChoice.Local -> choice.engine.label
        is ModelChoice.Remote -> models.firstOrNull { it.id == choice.modelId }?.name ?: choice.modelId
    }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.widthIn(max = 220.dp)) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Auto (router decides)") }, onClick = { open = false; onPick(ModelChoice.Auto) })
            listOf(EngineId.NANO, EngineId.GEMMA).forEach { e ->
                DropdownMenuItem(text = { Text("${e.label} (on-device)") }, onClick = { open = false; onPick(ModelChoice.Local(e)) })
            }
            if (models.isEmpty()) {
                DropdownMenuItem(text = { Text("No OWUI models (check Settings)") }, onClick = { open = false }, enabled = false)
            }
            models.forEach { m ->
                DropdownMenuItem(
                    text = {
                        Column(Modifier.widthIn(max = 300.dp)) {
                            Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (m.name != m.id) {
                                Text(m.id, style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    },
                    onClick = { open = false; onPick(ModelChoice.Remote(m.id)) },
                )
            }
        }
    }
}

private fun badgeText(engine: String?, fallbackFrom: String?): String {
    val e = engine?.let { runCatching { EngineId.valueOf(it).label }.getOrDefault(it) } ?: "unknown"
    val f = fallbackFrom?.let { runCatching { EngineId.valueOf(it).label }.getOrDefault(it) }
    return "via $e" + (f?.let { " (fallback from $it)" } ?: "")
}

@Composable
private fun Bubble(m: MessageEntity) {
    val user = m.role == Role.USER.name
    val engine = m.engine?.let { runCatching { EngineId.valueOf(it) }.getOrNull() }
    BubbleBox(
        user = user, text = m.content, badge = if (user) null else badgeText(m.engine, m.fallbackFrom), error = m.isError,
        halo = haloFor(engine, m.fallbackFrom != null, m.isError),
    )
}

@Composable
private fun BubbleBox(user: Boolean, text: String, badge: String?, error: Boolean = false, halo: Halo = Halo.AMBER) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
        Text(
            text,
            modifier = Modifier
                .widthIn(max = 320.dp)
                .background(
                    when { error -> colors.errorContainer; user -> colors.primaryContainer; else -> colors.surfaceContainerHigh },
                    BubbleShape,
                )
                .bevel()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
        badge?.let { EngineChip(it, halo) }
    }
}
