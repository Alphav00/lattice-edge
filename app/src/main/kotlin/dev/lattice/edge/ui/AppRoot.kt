package dev.lattice.edge.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.sha256
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.UUID
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.ui.components.rememberReducedMotion
import dev.lattice.edge.ui.memory.MemoryStoreScreen
import dev.lattice.edge.ui.theme.SpringBounce
import dev.lattice.edge.ui.theme.bevel
import dev.lattice.edge.ui.theme.pressFeedback

private val tabs = listOf("Chat", "Prompts", "Settings", "Status")

@Composable
fun AppRoot(
    graph: AppGraph,
    incomingSavePromptText: String? = null,
    onConsumeIncomingSavePrompt: () -> Unit = {},
    editPromptId: String? = null,
    editMacroId: String? = null,
    onConsumeEditRequest: () -> Unit = {},
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var prefillPrompt by rememberSaveable { mutableStateOf<String?>(null) }
    // Memory Store (issue #124 item 4): full screen over the tabs, opened from Settings. No fifth dock tab.
    var memoryOpen by rememberSaveable { mutableStateOf(false) }
    val pending by graph.broker.pending.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(editPromptId, editMacroId) {
        if (editPromptId != null || editMacroId != null) {
            tab = 1
            memoryOpen = false
        }
    }

    if (memoryOpen) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            MemoryStoreScreen(graph.memoryStore, onClose = { memoryOpen = false }, reactions = graph.reactions)
        }
    } else {
        AppFrame(tab, { tab = it }) {
            when (tab) {
                0 -> ChatScreen(
                    graph = graph,
                    prefillInput = prefillPrompt,
                    onConsumedPrefill = { prefillPrompt = null },
                )
                1 -> PromptLibraryScreen(
                    graph = graph,
                    onUsePrompt = { prompt ->
                        prefillPrompt = prompt.body
                        tab = 0
                    },
                    editPromptId = editPromptId,
                    editMacroId = editMacroId,
                    onConsumeEditRequest = onConsumeEditRequest,
                )
                2 -> SettingsScreen(graph, onOpenMemory = { memoryOpen = true })
                else -> StatusScreen(graph, onOpenSettings = { tab = 2 })
            }
        }
    }

    // In-app confirmation for any tool with side effects (set_timer, open_url, remember).
    pending?.let { req ->
        AlertDialog(
            shape = RectangleShape,
            onDismissRequest = { graph.broker.answer(req.id, false) },
            title = { Text("Allow ${req.tool}?") },
            text = { Text(req.summary) },
            confirmButton = { TextButton(onClick = { graph.broker.answer(req.id, true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { graph.broker.answer(req.id, false) }) { Text("Deny") } },
        )
    }

    // Incoming PROCESS_TEXT / SEND intent -> save directly to shared ImeDatabase Prompt Library.
    incomingSavePromptText?.let { textToSave ->
        SavePromptDialog(
            initialBody = textToSave,
            onDismiss = onConsumeIncomingSavePrompt,
            onSave = { title, body, tags, allowCloud ->
                val now = System.currentTimeMillis()
                scope.launch(Dispatchers.IO) {
                    graph.imeDb.dao().upsertPrompt(
                        SavedPromptEntity(
                            id = UUID.randomUUID().toString(),
                            title = title,
                            body = body,
                            tags = tags,
                            allowCloud = allowCloud,
                            createdAt = now,
                            updatedAt = now,
                            sourceHash = sha256(body),
                        ),
                    )
                }
                onConsumeIncomingSavePrompt()
                tab = 1
            },
        )
    }
}

/** Screen frame: content above a floating pill dock for the three tabs. */
@Composable
fun AppFrame(tab: Int, onTab: (Int) -> Unit, content: @Composable () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Box(Modifier.weight(1f)) { content() }
            Dock(tab, onTab)
        }
    }
}

@Composable
private fun Dock(tab: Int, onTab: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion()
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, bottom = 10.dp, top = 4.dp)
            .height(58.dp)
            .clip(RectangleShape)
            .background(cs.surfaceContainerLow)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .bevel()
            .padding(5.dp),
    ) {
        val slot = maxWidth / tabs.size
        // The highlight slides to the chosen tab with the token's spring; it jumps under reduced motion.
        val x by animateDpAsState(slot * tab, if (reduced) snap() else tween(260, easing = SpringBounce), label = "dock")
        Box(Modifier.offset(x = x).width(slot).fillMaxHeight().clip(RectangleShape).background(cs.primaryContainer).bevel(glossy = true))
        Row(Modifier.fillMaxSize().selectableGroup()) {
            tabs.forEachIndexed { i, label ->
                val on = i == tab
                val interaction = remember { MutableInteractionSource() }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressFeedback(interaction)
                        .clip(RectangleShape)
                        .selectable(on, interaction, null, role = Role.Tab) { onTab(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
                        color = if (on) cs.onPrimaryContainer else cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
