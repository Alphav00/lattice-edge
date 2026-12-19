package dev.lattice.edge.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.graphics.RectangleShape
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.memory.MemorySuggestion
import dev.lattice.edge.data.memory.MemorySuggestions
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.launch

/** Memory > Suggestions: facts the background model proposed while you chatted. Nothing is saved until Keep. */
@Composable
fun MemorySuggestionsScreen(suggestions: MemorySuggestions, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val items by remember { suggestions.pending }.collectAsStateWithLifecycle(initialValue = emptyList())
    val snackbar = remember { SnackbarHostState() }
    MemorySuggestionsContent(
        items = items,
        onBack = onBack,
        onKeep = { s, value ->
            scope.launch {
                if (suggestions.keep(s, value)) snackbar.showSnackbar("Saved to memory.")
                else snackbar.showSnackbar("Not saved: the memory store refused it (a record with that key may exist).")
            }
        },
        onDismiss = { s -> scope.launch { suggestions.dismiss(s) } },
        snackbarHost = { SnackbarHost(snackbar) },
    )
}

/** Stateless list for [MemorySuggestionsScreen]. */
@Composable
fun MemorySuggestionsContent(
    items: List<MemorySuggestion>,
    onBack: () -> Unit,
    onKeep: (MemorySuggestion, String) -> Unit,
    onDismiss: (MemorySuggestion) -> Unit,
    snackbarHost: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(containerColor = cs.surface, topBar = { MemoryTopBar("Suggestions", onBack) }, snackbarHost = snackbarHost) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = InstrumentSpacing.lg, end = InstrumentSpacing.lg,
                top = inner.calculateTopPadding(), bottom = inner.calculateBottomPadding() + InstrumentSpacing.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
        ) {
            item(key = "intro") {
                Text(
                    "Facts the background model on this phone noticed while you chatted. Keep saves one to your memory; " +
                        "Dismiss drops it. Nothing here is used in chat until you keep it.",
                    style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                )
            }
            if (items.isEmpty()) {
                item(key = "empty") {
                    Text("No suggestions right now.", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
                }
            }
            items(items, key = { it.id }) { s -> SuggestionCard(s, onKeep, onDismiss) }
        }
    }
}

@Composable
private fun SuggestionCard(s: MemorySuggestion, onKeep: (MemorySuggestion, String) -> Unit, onDismiss: (MemorySuggestion) -> Unit) {
    var value by rememberSaveable(s.id) { mutableStateOf(s.value) }
    Panel {
        Column(verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            val name = s.key.replace('_', ' ')
            Text(name, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            // Labelled for TalkBack: the key above is a separate node (Gemini audit finding 5).
            OutlinedTextField(
                value = value, onValueChange = { value = it }, singleLine = true, shape = RectangleShape,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Value to remember for $name" },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
                MemoryButton("Keep", { onKeep(s, value) }, filled = true, enabled = value.isNotBlank())
                MemoryButton("Dismiss", { onDismiss(s) })
            }
        }
    }
}
