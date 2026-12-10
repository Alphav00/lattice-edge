package dev.lattice.edge.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.data.NoteSource
import dev.lattice.edge.data.ScratchPad
import dev.lattice.edge.ui.components.panelColor
import kotlinx.coroutines.launch
import java.time.Instant

/** Notes whose text contains [query] (any case); all of them when it is blank. */
internal fun filterNotes(notes: List<NoteEntity>, query: String): List<NoteEntity> {
    val q = query.trim()
    return if (q.isEmpty()) notes else notes.filter { it.text.contains(q, ignoreCase = true) }
}

/**
 * Memory > Scratch pad: the notes table, newest first, with search, edit, delete (a tombstone with
 * Undo, and a Deleted filter with Restore) and "Promote to wiki" (the wiki editor opens prefilled;
 * the note stays). Each row shows its source and, when private, a lock mark.
 */
@Composable
fun ScratchPadScreen(pad: ScratchPad, onBack: () -> Unit, onPromote: ((NoteEntity) -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    val live by remember { pad.observeLive() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val deleted by remember { pad.observeDeleted() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val snackbar = remember { SnackbarHostState() }
    var query by rememberSaveable { mutableStateOf("") }
    var showDeleted by rememberSaveable { mutableStateOf(false) }
    // The note being edited (its id), or NEW_NOTE for a new one; null when no sheet is open.
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }

    val deleteWithUndo: (NoteEntity) -> Unit = { note ->
        scope.launch {
            if (pad.delete(note.id)) {
                editingId = null
                val res = snackbar.showSnackbar("Note deleted. It is in Deleted.", actionLabel = "Undo", duration = SnackbarDuration.Long)
                if (res == SnackbarResult.ActionPerformed) pad.restore(note.id)
            }
        }
    }

    ScratchPadContent(
        notes = filterNotes(if (showDeleted) deleted else live, query),
        deletedCount = deleted.size,
        showDeleted = showDeleted,
        query = query,
        onQuery = { query = it },
        onShowDeleted = { showDeleted = it },
        onBack = onBack,
        onOpen = { editingId = it.id },
        onAdd = { editingId = NEW_NOTE },
        onRestore = { note ->
            scope.launch {
                if (pad.restore(note.id)) snackbar.showSnackbar("Note restored.")
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    )

    val id = editingId
    if (id != null) {
        val note = if (id == NEW_NOTE) null else live.firstOrNull { it.id == id }
        if (id != NEW_NOTE && note == null) {
            // Deleted or gone (or the list has not loaded yet after a rotation): close once it is known.
            LaunchedEffect(id, live) { if (live.isNotEmpty() || deleted.isNotEmpty()) editingId = null }
        } else {
            NoteSheet(
                note = note,
                onSave = { text, isPrivate ->
                    scope.launch {
                        val ok = if (note == null) pad.add(text, isPrivate) != null else pad.edit(note.id, text, isPrivate)
                        if (ok) editingId = null else snackbar.showSnackbar("Not saved: the note is empty or gone.")
                    }
                },
                onDelete = note?.let { n -> { deleteWithUndo(n) } },
                onPromote = if (note != null && onPromote != null) ({ editingId = null; onPromote(note) }) else null,
                onDismiss = { editingId = null },
            )
        }
    }
}

private const val NEW_NOTE = -1L

/** Stateless list for [ScratchPadScreen]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ScratchPadContent(
    notes: List<NoteEntity>,
    deletedCount: Int,
    showDeleted: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onShowDeleted: (Boolean) -> Unit,
    onBack: () -> Unit,
    onOpen: (NoteEntity) -> Unit,
    onAdd: () -> Unit,
    onRestore: (NoteEntity) -> Unit,
    snackbarHost: @Composable () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    Scaffold(
        containerColor = cs.surface,
        topBar = { MemoryTopBar("Scratch pad", onBack) },
        bottomBar = {
            if (!showDeleted) {
                Box(Modifier.fillMaxWidth().background(cs.surface).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    MemoryButton("New note", onAdd, Modifier.fillMaxWidth(), filled = true)
                }
            }
        },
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
                Text(
                    "Notes the assistant saved with remember, replies you pinned, and notes you wrote. " +
                        "Private notes (a lock) only reach a model running on this phone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            item(key = "search") {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQuery,
                    label = { Text("Search notes") },
                    singleLine = true,
                    shape = RectangleShape,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item(key = "filters") {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(selected = !showDeleted, onClick = { onShowDeleted(false) }, label = { Text("Notes") })
                    FilterChip(
                        selected = showDeleted,
                        onClick = { onShowDeleted(true) },
                        label = { Text(if (deletedCount > 0) "Deleted ($deletedCount)" else "Deleted") },
                    )
                }
            }
            if (notes.isEmpty()) {
                item(key = "empty") {
                    Text(
                        when {
                            query.isNotBlank() -> "No notes match."
                            showDeleted -> "Nothing deleted."
                            else -> "No notes yet."
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = cs.onSurface,
                    )
                }
            }
            items(notes, key = { it.id }) { note ->
                NoteRow(note, showDeleted, onOpen = { onOpen(note) }, onRestore = { onRestore(note) })
            }
        }
    }
}

/** "9 Dec 2026, 14:05 · pin · edited", with the lock when private. */
internal fun noteMeta(note: NoteEntity): String = buildString {
    append(memoryDateTime(Instant.ofEpochMilli(note.createdAt)))
    append(" · ")
    append(NoteSource.label(note.source))
    if (note.updatedAt != null) append(" · edited")
    if (note.isPrivate) append(" · private")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoteRow(note: NoteEntity, deleted: Boolean, onOpen: () -> Unit, onRestore: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(panelColor(), RectangleShape)
            .border(1.dp, cs.outlineVariant, RectangleShape)
            .then(if (deleted) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Edit", onClick = onOpen))
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Text(note.text, style = MaterialTheme.typography.bodyMedium, color = cs.onSurface, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (note.isPrivate) {
                    // The lock mark; TalkBack reads "private" from the meta line.
                    Text("\uD83D\uDD12", style = MaterialTheme.typography.labelMedium, modifier = Modifier.clearAndSetSemantics {})
                }
                Text(noteMeta(note), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
        if (deleted) {
            Spacer(Modifier.height(8.dp))
            MemoryButton("Restore", onRestore)
        }
    }
}

/** Edit or add one note: text, private switch; Save, Promote to wiki, Delete. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoteSheet(
    note: NoteEntity?,
    onSave: (text: String, isPrivate: Boolean) -> Unit,
    onDelete: (() -> Unit)?,
    onPromote: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var text by rememberSaveable(note?.id) { mutableStateOf(note?.text.orEmpty()) }
    var isPrivate by rememberSaveable(note?.id) { mutableStateOf(note?.isPrivate ?: false) }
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
            Text(if (note == null) "New note" else "Edit note", style = MaterialTheme.typography.titleMedium, color = cs.onSurface)
            note?.let {
                Spacer(Modifier.height(4.dp))
                Text(noteMeta(it), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                text, { text = it }, Modifier.fillMaxWidth().heightIn(min = 120.dp),
                label = { Text("Note") },
                shape = RectangleShape,
            )
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = isPrivate, role = Role.Switch, onValueChange = { isPrivate = it }),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Private", style = MaterialTheme.typography.bodyMedium, color = cs.onSurface)
                    Text("Only a model on this phone can recall it.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                }
                Switch(checked = isPrivate, onCheckedChange = null)
            }
            Spacer(Modifier.height(16.dp))
            MemoryButton("Save", { onSave(text, isPrivate) }, Modifier.fillMaxWidth(), filled = true, enabled = text.isNotBlank())
            if (onPromote != null) {
                Spacer(Modifier.height(8.dp))
                MemoryButton("Promote to wiki", onPromote, Modifier.fillMaxWidth())
            }
            if (onDelete != null) {
                Spacer(Modifier.height(8.dp))
                MemoryButton("Delete", onDelete, Modifier.fillMaxWidth())
            }
        }
    }
}
