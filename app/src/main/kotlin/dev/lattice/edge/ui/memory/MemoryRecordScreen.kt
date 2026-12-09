package dev.lattice.edge.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lattice.edge.data.memory.MemoryExpiry
import dev.lattice.edge.data.memory.MemoryHistoryEntry
import dev.lattice.edge.memory.MemoryAuditStatus
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.theme.CodeStyle
import java.time.Instant

/** Record detail (board 2). Edit is the only primary action; Delete lives in the overflow menu (N10). */
@Composable
fun MemoryRecordContent(
    record: MemoryRecord?,
    history: List<MemoryHistoryEntry>,
    expiry: MemoryExpiry,
    now: Instant,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit,
    onCopyKey: () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val live = record != null && record.active && expiry !is MemoryExpiry.Expired
    Scaffold(
        containerColor = cs.surface,
        topBar = {
            MemoryTopBar(record?.key ?: "Memory", onBack) {
                if (record != null) {
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        MemoryIconButton("More options", { menu = true }) { MemoryOverflowGlyph() }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text("Copy key") }, onClick = { menu = false; onCopyKey() })
                            if (live) {
                                DropdownMenuItem(text = { Text("Delete") }, onClick = { menu = false; onDelete() })
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (record != null) {
                Box(Modifier.fillMaxWidth().background(cs.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (live) {
                        MemoryButton("Edit", onEdit, Modifier.fillMaxWidth(), filled = true)
                    } else {
                        MemoryButton("Restore", onRestore, Modifier.fillMaxWidth(), filled = true)
                    }
                }
            }
        },
        snackbarHost = snackbarHost,
    ) { inner ->
        if (record == null) {
            Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                Text("Loading", style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            }
            return@Scaffold
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            val (mark, word) = recordStatus(record, expiry, now)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(record.namespace, style = CodeStyle, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(10.dp))
                MemoryStatusPill(mark, word)
            }

            MemorySectionLabel("Value")
            MemoryValueWell(prettyValue(record.value))

            if (record.tags.isNotEmpty()) {
                MemorySectionLabel("Tags")
                Text(record.tags.joinToString("  ·  "), style = CodeStyle, color = cs.onSurface)
            }

            MemorySectionLabel("Where it came from")
            Panel {
                MemoryMetaRow("Saved by", sourceWords(record))
                MemoryMetaRow("Changed", memoryDateTime(parseIso(record.updatedAt)))
                MemoryMetaRow("Added", memoryDateTime(parseIso(record.createdAt)))
                MemoryMetaRow("Version", record.version.toString(), mono = true)
                MemoryMetaRow("Keep until", expiryWords(expiry))
                MemoryMetaRow("Read back", "Matches ${record.verification.sha256.take(12)}", mono = true)
                MemoryMetaRow("Record", record.recordId, mono = true)
            }

            MemorySectionLabel("History")
            if (history.isEmpty()) {
                Text("No history yet.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    history.forEach { MemoryHistoryRow(it) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

internal fun recordStatus(record: MemoryRecord, expiry: MemoryExpiry, now: Instant): Pair<MemoryMark, String> = when {
    !record.active -> MemoryMark.FAILED to "Deleted"
    expiry is MemoryExpiry.Expired -> MemoryMark.WARNING to "Expired"
    expiry is MemoryExpiry.Expires && java.time.Duration.between(now, expiry.at).toDays() < 1 -> MemoryMark.WARNING to "Expires ${relativeTime(expiry.at, now)}"
    else -> MemoryMark.PASSED to "Checked"
}

private fun sourceWords(record: MemoryRecord): String {
    val who = if (record.provenance.actorRole == "user") "You" else record.provenance.actorRole
    val how = when (record.provenance.sourceType) {
        MemorySourceType.EXPLICIT_USER_INPUT -> "typed in"
        MemorySourceType.VERIFIED_TOOL_READBACK -> "from a checked tool result"
        MemorySourceType.DERIVED_DETERMINISTIC -> "worked out from other memories"
    }
    return "$who, $how"
}

private fun expiryWords(expiry: MemoryExpiry): String = when (expiry) {
    MemoryExpiry.Never -> "Until you delete it"
    is MemoryExpiry.Expires -> memoryDateTime(expiry.at)
    is MemoryExpiry.Expired -> "Expired ${memoryDateTime(expiry.at)}"
}

private fun operationWords(op: String): String = when (op) {
    "CREATE" -> "Added"
    "UPDATE" -> "Changed"
    "MANUAL_EDIT" -> "Edited"
    "DELETE" -> "Deleted"
    "RESTORE" -> "Restored"
    "IMPORT" -> "Imported"
    "ROLLBACK" -> "Rolled back"
    "PURGE" -> "Purged"
    else -> op.lowercase().replaceFirstChar { it.uppercase() }
}

/** One history line: shape plus word for the outcome, then what happened and when. */
@Composable
private fun MemoryHistoryRow(entry: MemoryHistoryEntry) {
    val cs = MaterialTheme.colorScheme
    val (mark, outcome) = when (entry.status) {
        MemoryAuditStatus.REJECTED.name -> MemoryMark.FAILED to "Stopped"
        MemoryAuditStatus.ROLLED_BACK.name -> MemoryMark.WARNING to "Rolled back"
        else -> MemoryMark.PASSED to "Done"
    }
    val what = operationWords(entry.operation)
    val versions = if (entry.fromVersion == entry.toVersion || entry.fromVersion == 0) "v${entry.toVersion}" else "v${entry.fromVersion} to v${entry.toVersion}"
    val time = memoryDateTime(parseIso(entry.timestamp))
    val reason = entry.errorCode?.let { " ($it)" }.orEmpty()
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$what, $versions, $outcome$reason, $time" }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 3.dp)) { MemoryMarkShape(mark, 12.dp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("$what  $versions  ·  $outcome", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
            Text(time + reason, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
        }
    }
}

/**
 * Delete confirmation (board 2b). Delete can be undone (the memory goes to Deleted), so the button
 * is tonal, not red, and the snackbar that follows offers Undo (re-review N5). The sheet scrolls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryDeleteSheet(record: MemoryRecord, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
            Text("Delete ${record.key}?", style = MaterialTheme.typography.titleLarge, color = cs.onSurface)
            Spacer(Modifier.height(8.dp))
            Text(
                "It moves to Deleted. You can bring it back from there until you purge it.",
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            MemoryButton("Delete", onConfirm, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            MemoryButton("Keep it", onDismiss, Modifier.fillMaxWidth())
        }
    }
}
