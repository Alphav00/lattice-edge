package dev.lattice.edge.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.chat.ChatReactions
import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.memory.LexiconEntry
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.ReactionEffect
import dev.lattice.edge.ui.ReactionEffectPicker
import dev.lattice.edge.ui.components.panelColor
import kotlinx.coroutines.launch

/**
 * Memory > Reactions: every emoji in the lexicon with its meaning, effect and use count. Tap one to
 * change its meaning, effect or local-only tag, or to delete it (it goes to Memory > Deleted).
 */
@Composable
fun ReactionLexiconScreen(reactions: ChatReactions, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val entries by remember { reactions.observeLexicon() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val counts by remember { reactions.observeUseCounts() }.collectAsStateWithLifecycle(initialValue = emptyMap())
    val snackbar = remember { SnackbarHostState() }
    var editing by remember { mutableStateOf<LexiconEntry?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    ReactionLexiconContent(
        entries = entries,
        useCounts = counts,
        onBack = onBack,
        onOpen = { editing = it; error = null },
        snackbarHost = { SnackbarHost(snackbar) },
    )
    editing?.let { entry ->
        ReactionEntrySheet(
            entry = entry,
            error = error,
            onSave = { meaning, effect, localOnly ->
                scope.launch {
                    when (val res = reactions.update(entry, meaning, effect, localOnly)) {
                        is MemoryResult.Success -> {
                            editing = null
                            snackbar.showSnackbar("Saved ${EmojiKey.display(entry.emoji)}")
                        }
                        is MemoryResult.Failure -> {
                            error = humanMessage(res.failure)
                        }
                    }
                }
            },
            onDelete = {
                scope.launch {
                    when (val res = reactions.delete(entry)) {
                        is MemoryResult.Success -> {
                            editing = null
                            snackbar.showSnackbar("Deleted ${EmojiKey.display(entry.emoji)}. It is in Deleted.")
                        }
                        is MemoryResult.Failure -> {
                            error = humanMessage(res.failure)
                        }
                    }
                }
            },
            onDismiss = { editing = null },
        )
    }
}

/** Stateless list for [ReactionLexiconScreen]; most used first. */
@Composable
fun ReactionLexiconContent(
    entries: List<LexiconEntry>,
    useCounts: Map<String, Int>,
    onBack: () -> Unit,
    onOpen: (LexiconEntry) -> Unit,
    snackbarHost: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val sorted = remember(entries, useCounts) {
        entries.sortedWith(compareByDescending<LexiconEntry> { useCounts[it.emoji] ?: 0 }.thenBy { it.emoji })
    }
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar("Reactions", onBack) },
        snackbarHost = snackbarHost,
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = inner.calculateTopPadding(),
                bottom = inner.calculateBottomPadding() + 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "header") {
                Text(
                    "What each emoji means when you react to a reply. Use the react key on a reply in Chat to add one. " +
                        "The model is told these when \"Tell the model about reactions\" is on in Settings; local-only ones also keep web and MCP tools off.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                )
            }
            if (sorted.isEmpty()) {
                item(key = "empty") {
                    Text("No reactions yet.", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
                }
            }
            items(sorted, key = { it.record.recordId }) { e ->
                LexiconRow(e, useCounts[e.emoji] ?: 0) { onOpen(e) }
            }
        }
    }
}

@Composable
private fun LexiconRow(e: LexiconEntry, uses: Int, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val usesText = when (uses) {
        0 -> "Not used yet"
        1 -> "Used once"
        else -> "Used $uses times"
    }
    val effectText = e.effect.label + if (e.effect.available) "" else " (coming soon)"
    Row(
        Modifier
            .fillMaxWidth()
            .background(panelColor(), RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .clickable(role = Role.Button, onClickLabel = "Edit", onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = "${e.emoji} means ${e.meaning}. $effectText. $usesText."
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(EmojiKey.display(e.emoji), fontSize = 26.sp, modifier = Modifier.widthIn(min = 40.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.meaning.ifBlank { "No meaning" }, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text("$effectText · $usesText", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            if (e.localOnly) {
                Spacer(Modifier.height(4.dp))
                MemoryStatusPill(MemoryMark.PASSED, "local-only")
            }
        }
    }
}

/** Edit one entry: meaning, effect, local-only; Delete moves it to Memory > Deleted. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReactionEntrySheet(
    entry: LexiconEntry,
    error: String?,
    onSave: (meaning: String, effect: ReactionEffect, localOnly: Boolean) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var meaning by remember(entry.record.recordId) { mutableStateOf(entry.meaning) }
    var effect by remember(entry.record.recordId) { mutableStateOf(entry.effect) }
    var localOnly by remember(entry.record.recordId) { mutableStateOf(entry.localOnly) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = state,
        containerColor = cs.surfaceContainerHigh,
        scrimColor = cs.scrim.copy(alpha = 0.56f),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
        ) {
            Text(EmojiKey.display(entry.emoji), fontSize = 34.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                meaning, { meaning = it.take(EmojiLexicon.MEANING_MAX_CHARS) }, Modifier.fillMaxWidth(),
                label = { Text("Meaning") },
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            Text("When you use it", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            ReactionEffectPicker(effect) { effect = it }
            Spacer(Modifier.height(8.dp))
            // One toggleable row, so TalkBack reads the label with the switch ("Keep on this phone, switch, off").
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = localOnly, role = Role.Switch, onValueChange = { localOnly = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Keep on this phone", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                    Text("Tagged local-only: never sent to a web or MCP tool.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Switch(checked = localOnly, onCheckedChange = null)
            }
            error?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error)
            }
            Spacer(Modifier.height(16.dp))
            MemoryButton("Save", { onSave(meaning.trim(), effect, localOnly) }, Modifier.fillMaxWidth(), filled = true, enabled = meaning.isNotBlank())
            Spacer(Modifier.height(8.dp))
            MemoryButton("Delete", onDelete, Modifier.fillMaxWidth())
        }
    }
}
