package dev.lattice.edge.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lattice.edge.data.memory.MemoryRemovedEntry
import dev.lattice.edge.data.memory.MemoryRemovedState
import dev.lattice.edge.ui.components.InstrumentSlideAction
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.theme.CodeStyle
import java.time.Instant

/**
 * Deleted list (board 2c): tombstones and expired memories (note n4). Each row has Restore and
 * Purge; "Purge all" is the red danger action, and every purge goes through [MemoryPurgeDialog].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MemoryDeletedContent(
    entries: List<MemoryRemovedEntry>,
    now: Instant,
    onBack: () -> Unit,
    onRestore: (MemoryRemovedEntry) -> Unit,
    onPurge: (List<MemoryRemovedEntry>) -> Unit,
    snackbarHost: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar("Deleted", onBack) },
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
            item(key = "intro") {
                Column(Modifier.padding(bottom = 8.dp)) {
                    Text(
                        if (entries.isEmpty()) "Nothing here. Deleted and expired memories wait here until you purge them."
                        else "Deleted and expired memories wait here. Restore brings one back. Purge removes it for good.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                    if (entries.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        MemoryDangerButton(
                            if (entries.size == 1) "Purge 1 for good" else "Purge all ${entries.size} for good",
                            { onPurge(entries) },
                        )
                    }
                }
            }
            items(entries, key = { it.record.recordId }) { entry ->
                MemoryDeletedRow(entry, now, { onRestore(entry) }, { onPurge(listOf(entry)) })
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryDeletedRow(entry: MemoryRemovedEntry, now: Instant, onRestore: () -> Unit, onPurge: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val rec = entry.record
    val (mark, word) = when (entry.state) {
        MemoryRemovedState.DELETED -> MemoryMark.FAILED to "Deleted"
        MemoryRemovedState.EXPIRED -> MemoryMark.WARNING to "Expired"
    }
    val whenText = entry.since?.let { relativeTime(it, now) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(panelColor(), RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(rec.key, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(previewOf(rec.value), style = CodeStyle, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(rec.namespace, style = CodeStyle, color = cs.onSurfaceVariant)
                MemoryStatusPill(mark, if (whenText != null) "$word $whenText" else word)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MemoryButton("Restore", onRestore)
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = onPurge, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Purge", style = MaterialTheme.typography.labelLarge, color = cs.error)
            }
        }
    }
}

/**
 * Purge cannot be undone, so it asks first, in red (re-review N5), and needs a deliberate slide.
 * The rail sits in the dialog's text slot (body, rail, Cancel) so it gets the dialog's full width
 * instead of the squeezed confirm-button slot (about 264dp on a 360dp phone, above the 240dp a
 * comfortable slide needs).
 */
@Composable
fun MemoryPurgeDialog(label: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        shape = RectangleShape,
        onDismissRequest = onDismiss,
        title = { Text("Purge $label for good?") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text("This removes it from the phone. You cannot undo it or restore it later.")
                Spacer(Modifier.height(20.dp))
                InstrumentSlideAction(
                    label = "Slide to purge",
                    onConfirm = onConfirm,
                    danger = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp),
                ) { Text("Cancel") }
            }
        },
        confirmButton = {},
    )
}
