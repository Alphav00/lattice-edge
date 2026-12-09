package dev.lattice.edge.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.lattice.edge.memory.MemoryImportConflictPolicy
import dev.lattice.edge.ui.components.panelColor
import dev.lattice.edge.ui.theme.CodeStyle

/** The clash choice with its visible question (re-review N6). Labels map onto the import policies. */
private data class PolicyOption(val policy: MemoryImportConflictPolicy, val label: String, val detail: String)

private val PolicyOptions = listOf(
    PolicyOption(MemoryImportConflictPolicy.REJECT_ON_CONFLICT, "Stop", "Import nothing if any memory in the file already exists here."),
    PolicyOption(
        MemoryImportConflictPolicy.SKIP_IDENTICAL,
        "Keep mine",
        "Skip memories that match yours exactly. If one differs, nothing is imported.",
    ),
    PolicyOption(
        MemoryImportConflictPolicy.OVERWRITE_IF_NEWER_VERSION,
        "Use newer",
        "Replace yours when the file has a newer version. Older or equal versions are skipped.",
    ),
)

/**
 * Backup (board 3) and restore clashes (3b) in one scrollable sheet. Export uses a SAF
 * CreateDocument file and import an OpenDocument file; nothing is written until "Import".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryBackupSheet(
    count: Int,
    preview: MemoryImportPreview?,
    policy: MemoryImportConflictPolicy,
    busy: Boolean,
    onPolicy: (MemoryImportConflictPolicy) -> Unit,
    onExport: () -> Unit,
    onPickImport: () -> Unit,
    onImport: () -> Unit,
    onDismiss: () -> Unit,
) {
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
                .padding(bottom = 24.dp),
        ) {
            Text(
                "Back up and restore",
                style = MaterialTheme.typography.titleLarge,
                color = cs.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            if (busy) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MemoryMarkShape(MemoryMark.PENDING, 12.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Working", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }

            if (preview == null) {
                MemorySectionLabel("Save a backup file")
                Text(
                    "Saves all $count ${if (count == 1) "memory" else "memories"} to a file you choose. Deleted ones are left out.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                MemoryButton("Save backup file", onExport, Modifier.fillMaxWidth(), filled = true)

                MemorySectionLabel("Restore from a file")
                Text(
                    "Choose a backup file. You see what is in it before anything changes.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                MemoryButton("Choose a backup file", onPickImport, Modifier.fillMaxWidth())
            } else {
                MemoryImportReview(preview, policy, onPolicy)
                Spacer(Modifier.height(16.dp))
                MemoryButton(
                    if (preview.total == 1) "Import 1 memory" else "Import ${preview.total} memories",
                    onImport,
                    Modifier.fillMaxWidth(),
                    filled = true,
                )
                Spacer(Modifier.height(8.dp))
                MemoryButton("Choose another file", onPickImport, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun MemoryImportReview(
    preview: MemoryImportPreview,
    policy: MemoryImportConflictPolicy,
    onPolicy: (MemoryImportConflictPolicy) -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Spacer(Modifier.height(8.dp))
    Text(
        buildString {
            append(if (preview.total == 1) "1 memory in this file" else "${preview.total} memories in this file")
            append(
                when (preview.clashes.size) {
                    0 -> ". None of them exist here yet."
                    1 -> ". 1 already exists here."
                    else -> ". ${preview.clashes.size} already exist here."
                },
            )
        },
        style = MaterialTheme.typography.bodyMedium,
        color = cs.onSurface,
    )

    MemorySectionLabel("If a memory already exists")
    Column(Modifier.selectableGroup()) {
        PolicyOptions.forEach { option ->
            val selected = option.policy == policy
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onPolicy(option.policy) })
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = selected, onClick = null)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(option.label, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                    Text(option.detail, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
            }
        }
    }

    if (preview.clashes.isNotEmpty()) {
        MemorySectionLabel("Already on this phone")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            preview.clashes.forEach { MemoryClashRow(it) }
        }
    }
}

/** A clash row; tap to expand a value diff (yours, then the file's). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryClashRow(clash: MemoryClash) {
    val cs = MaterialTheme.colorScheme
    var open by rememberSaveable(clash.incoming.recordId) { mutableStateOf(false) }
    val (mark, word) = if (clash.identical) MemoryMark.PASSED to "Same on both" else MemoryMark.WARNING to "Different"
    Column(
        Modifier
            .fillMaxWidth()
            .background(panelColor(), RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = if (open) "Hide difference" else "Show difference") { open = !open }
                .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(clash.incoming.key, style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(clash.incoming.namespace, style = CodeStyle, color = cs.onSurfaceVariant)
                Text("Yours v${clash.mine.version}, file v${clash.incoming.version}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                MemoryStatusPill(mark, word)
            }
            Spacer(Modifier.height(4.dp))
            Text(if (open) "Hide difference" else "Show difference", style = MaterialTheme.typography.labelLarge, color = cs.primary)
        }
        if (open) {
            Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                Text("Minus is yours, plus is the file's.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                MemoryDiffView(prettyValue(clash.mine.value), prettyValue(clash.incoming.value))
            }
        }
    }
}
