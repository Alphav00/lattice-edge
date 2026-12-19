package dev.lattice.edge.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.lattice.edge.data.memory.MemoryCheck
import dev.lattice.edge.data.memory.MemoryCheckResult
import dev.lattice.edge.data.memory.MemoryCheckState
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.theme.CodeStyle

/**
 * Shared editor for Edit (board 4, 4b) and Add (5, 5b). "Check and save" never greys out: it
 * reruns the checks and sends focus to the first failure (note n4). The save bar rides on the
 * keyboard through bottomBar + imePadding; Scaffold's content insets stay the default system bars,
 * which exclude the IME, so the padding is not applied twice.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryEditorContent(
    ed: MemoryEditorState,
    onBack: () -> Unit,
    onSave: () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val focus = remember { MemoryEditorField.entries.associateWith { FocusRequester() } }
    LaunchedEffect(ed.focusTick) {
        val field = ed.focusField
        if (ed.focusTick > 0 && field != null) {
            if (field == MemoryEditorField.VALUE) ed.showChanges = false
            // The value editor may need one frame to come back from the Changes view.
            withFrameNanos { }
            runCatching { focus.getValue(field).requestFocus() }
        }
    }
    val checks = ed.checks
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar(if (ed.isNew) "New memory" else "Edit ${ed.original?.key.orEmpty()}", onBack) },
        bottomBar = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceContainerLow)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                // One polite live region, on the summary only; it changes after the debounce (N7).
                Text(
                    checkSummary(checks),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                ed.saveError?.let {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MemoryMarkShape(MemoryMark.FAILED, 10.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("Not saved. $it", style = MaterialTheme.typography.bodySmall, color = cs.error)
                    }
                }
                Spacer(Modifier.height(8.dp))
                MemoryButton(if (ed.saving) "Saving" else "Check and save", onSave, Modifier.fillMaxWidth(), filled = true)
            }
        },
        snackbarHost = snackbarHost,
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            val fieldColors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor())
            ed.origin?.let { origin ->
                // Propose memory: say where the draft came from; nothing is saved until Check and save.
                Text(
                    "$origin. Nothing is saved until you tap Check and save.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.primary,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            OutlinedTextField(
                value = ed.namespace,
                onValueChange = { ed.namespace = it },
                label = { Text("Namespace") },
                supportingText = { Text("Lower case, such as user or work.notes") },
                singleLine = true,
                textStyle = CodeStyle.copy(color = cs.onSurface),
                colors = fieldColors,
                shape = RectangleShape,
                modifier = Modifier.fillMaxWidth().focusRequester(focus.getValue(MemoryEditorField.NAMESPACE)),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = ed.key,
                onValueChange = { ed.key = it },
                label = { Text("Key") },
                singleLine = true,
                textStyle = CodeStyle.copy(color = cs.onSurface),
                colors = fieldColors,
                shape = RectangleShape,
                modifier = Modifier.fillMaxWidth().focusRequester(focus.getValue(MemoryEditorField.KEY)),
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = ed.tags,
                onValueChange = { ed.tags = it },
                label = { Text("Tags (optional)") },
                supportingText = { Text("Separate with commas") },
                singleLine = true,
                colors = fieldColors,
                shape = RectangleShape,
                modifier = Modifier.fillMaxWidth().focusRequester(focus.getValue(MemoryEditorField.TAGS)),
            )

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                MemorySectionLabel("Value (JSON)", Modifier.weight(1f))
                if (!ed.isNew) {
                    FilterChip(selected = !ed.showChanges, onClick = { ed.showChanges = false }, label = { Text("Full JSON") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = ed.showChanges, onClick = { ed.showChanges = true }, label = { Text("Changes") })
                }
            }
            if (ed.showChanges && !ed.isNew) {
                MemoryDiffView(ed.originalValueText, ed.value.text.toString())
            } else {
                MemoryCodeEditor(ed, focus.getValue(MemoryEditorField.VALUE))
            }

            MemorySectionLabel("Checks")
            MemoryGatePanel(checks)
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Line-numbered JSON editor: a gutter beside a BasicTextField(TextFieldState) that scrolls sideways. */
@Composable
private fun MemoryCodeEditor(ed: MemoryEditorState, requester: FocusRequester) {
    val cs = MaterialTheme.colorScheme
    // derivedStateOf: the gutter recomposes when the line count changes, not on every keystroke.
    val lineCount by remember(ed) { derivedStateOf { ed.value.text.count { it == '\n' } + 1 } }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 120.dp)
            .background(wellColor())
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .padding(vertical = 10.dp),
    ) {
        Text(
            (1..lineCount).joinToString("\n"),
            style = CodeStyle,
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(start = 10.dp, end = 10.dp).clearAndSetSemantics {},
        )
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(end = 12.dp)) {
            BasicTextField(
                state = ed.value,
                modifier = Modifier
                    .widthIn(min = 200.dp)
                    .focusRequester(requester)
                    .semantics { contentDescription = "Value as JSON" },
                textStyle = CodeStyle.copy(color = cs.onSurface),
                cursorBrush = SolidColor(cs.primary),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            )
        }
    }
}

/** Changes view: removed lines with a minus, added lines with a plus, the rest plain. */
@Composable
fun MemoryDiffView(before: String, after: String) {
    val cs = MaterialTheme.colorScheme
    val diff = remember(before, after) { memoryLineDiff(before, after) }
    Column(
        Modifier
            .fillMaxWidth()
            .background(wellColor())
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .horizontalScroll(rememberScrollState())
            .padding(10.dp),
    ) {
        when {
            diff == null -> Text("Too long to compare line by line.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            diff.none { it.kind != MemoryDiffLine.Kind.SAME } -> Text("No changes yet.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            else -> diff.forEach { line ->
                val (prefix, color, spoken) = when (line.kind) {
                    MemoryDiffLine.Kind.SAME -> Triple("  ", cs.onSurfaceVariant, "Unchanged")
                    MemoryDiffLine.Kind.REMOVED -> Triple("− ", cs.error, "Removed")
                    MemoryDiffLine.Kind.ADDED -> Triple("+ ", cs.secondary, "Added")
                }
                Text(
                    prefix + line.text,
                    style = CodeStyle,
                    color = color,
                    softWrap = false,
                    modifier = Modifier.semantics { contentDescription = "$spoken: ${line.text}" },
                )
            }
        }
    }
}

/** "2 of 3 live checks pass", the IME summary line (N10) and the polite announcement (N7). */
fun checkSummary(checks: List<MemoryCheckResult>?): String {
    if (checks == null) return "Checking as you type"
    val passed = checks.count { it.state == MemoryCheckState.PASSED }
    val first = checks.firstOrNull { it.state == MemoryCheckState.FAILED }
    return if (first == null && passed == checks.size) {
        "All $passed live checks pass. Read back and Saved run when you save."
    } else {
        "$passed of ${checks.size} live checks pass" + (first?.let { ". ${it.check.label().name} failed." } ?: ".")
    }
}

/**
 * The gate panel: the five-check rail, then one row per check with its shape, plain name, state
 * word, G-code and reason. Checks run independently, so every row has its own result (N8).
 */
@Composable
fun MemoryGatePanel(checks: List<MemoryCheckResult>?, saved: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    val marks = memoryRailMarks(checks, saved)
    Panel {
        MemoryCheckRail(marks, showWords = true)
        Spacer(Modifier.height(12.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            marks.forEachIndexed { i, mark ->
                val label = MemoryCheckLabels[i]
                val reason = checks?.getOrNull(i)?.message
                Row(
                    Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {}
                        .heightIn(min = 32.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.padding(top = 3.dp)) { MemoryMarkShape(mark, 14.dp) }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("${label.name}  ·  ${mark.word()}", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                        // The plain reason only; rule codes stay in logs (MM2-14).
                        if (!reason.isNullOrBlank()) {
                            Text(
                                reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (mark == MemoryMark.FAILED) cs.error else cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Saved receipt (board 4c): all five checks, with the G4 read-back hash and the G5 save time. */
@Composable
fun MemorySavedContent(record: MemoryRecord, isNew: Boolean, onDone: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar(if (isNew) "Added" else "Saved", onDone) },
        bottomBar = {
            Box(Modifier.fillMaxWidth().background(cs.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                MemoryButton("Done", onDone, Modifier.fillMaxWidth(), filled = true)
            }
        },
    ) { inner ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(inner)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MemoryStatusPill(MemoryMark.PASSED, "Saved")
                Spacer(Modifier.width(10.dp))
                Text(record.key, style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
            }
            Spacer(Modifier.height(8.dp))
            Text(MemoryKeptCopy, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant)
            MemorySectionLabel("Checks")
            MemoryGatePanel(
                checks = MemoryCheck.entries.map { MemoryCheckResult(it, MemoryCheckState.PASSED) },
                saved = true,
            )
            MemorySectionLabel("Receipt")
            Panel {
                MemoryMetaRow("Read back (G4)", "Matches ${record.verification.sha256.take(12)}", mono = true)
                MemoryMetaRow("Saved (G5)", memoryDateTime(parseIso(record.verification.verifiedAt)))
                MemoryMetaRow("Version", record.version.toString(), mono = true)
                MemoryMetaRow("Namespace", record.namespace, mono = true)
            }
        }
    }
}
