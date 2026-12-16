package dev.lattice.edge.ui

import androidx.compose.runtime.saveable.rememberSaveable
import dev.lattice.edge.markdown.Markdown
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.ime.ImportValidator
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.data.edited
import dev.lattice.edge.hash.sha256
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ScreenHeader
import dev.lattice.edge.ui.components.wellColor
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.SignalKind
import dev.lattice.edge.ui.theme.isHellscape
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private enum class LibraryTab(val label: String) {
    PROMPTS("Prompts"),
    MACROS("Macros"),
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromptLibraryScreen(
    graph: AppGraph,
    onUsePrompt: (SavedPromptEntity) -> Unit,
    /** Prompt id to open in the editor once (from the keyboard drawer's Edit). */
    editPromptId: String? = null,
    /** Custom macro id to open in the editor once (from the keyboard drawer's Edit). */
    editMacroId: String? = null,
    onConsumeEditRequest: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val dao = remember(graph) { graph.imeDb.dao() }

    var activeTab by remember { mutableStateOf(LibraryTab.PROMPTS) }
    var query by remember { mutableStateOf("") }
    var importBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) }
    var showNewPrompt by remember { mutableStateOf(false) }
    var showNewMacro by remember { mutableStateOf(false) }
    var editingPrompt by remember { mutableStateOf<SavedPromptEntity?>(null) }
    var editingMacro by remember { mutableStateOf<CustomMacroEntity?>(null) }
    // F-07: Delete asks first; there is no undo for a deleted prompt.
    var confirmDelete by remember { mutableStateOf<SavedPromptEntity?>(null) }
    confirmDelete?.let { doomed ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete this prompt?") },
            text = { Text("\"${Markdown.plainInline(doomed.title)}\" is removed from the library. This cannot be undone.") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = null; scope.launch { dao.deletePrompt(doomed.id) } }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }

    val prompts by remember(query) { dao.searchPrompts(query) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val macros by dao.customMacros().collectAsStateWithLifecycle(initialValue = emptyList())

    // Edit request from the keyboard drawer: open the editor for that prompt.
    LaunchedEffect(editPromptId) {
        val id = editPromptId ?: return@LaunchedEffect
        activeTab = LibraryTab.PROMPTS
        editingPrompt = withContext(Dispatchers.IO) { dao.promptById(id) }
        onConsumeEditRequest()
    }
    LaunchedEffect(editMacroId) {
        val id = editMacroId ?: return@LaunchedEffect
        activeTab = LibraryTab.MACROS
        editingMacro = withContext(Dispatchers.IO) { dao.macroById(id) }
        onConsumeEditRequest()
    }

    val jsonPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            }
            if (bytes == null) {
                importBanner = false to "Could not read selected file"
                return@launch
            }
            when (val res = ImportValidator.validate(bytes)) {
                is ImportValidator.Result.Rejected -> {
                    importBanner = false to "Import rejected: ${res.reason}"
                }
                is ImportValidator.Result.Ok -> {
                    val now = System.currentTimeMillis()
                    var nextOrder = dao.maxMacroOrder()
                    withContext(Dispatchers.IO) {
                        res.bundle.prompts.forEach { p ->
                            dao.upsertPrompt(
                                SavedPromptEntity(
                                    id = UUID.randomUUID().toString(),
                                    title = p.title,
                                    body = p.body,
                                    tags = p.tags.joinToString(","),
                                    // Imported files stay default-deny (ImportValidator); the Edit dialog can open them.
                                    allowCloud = p.allowCloud,
                                    pinned = p.pinned,
                                    createdAt = now,
                                    updatedAt = now,
                                    sourceHash = sha256(p.body),
                                ),
                            )
                        }
                        res.bundle.macros.forEach { m ->
                            nextOrder += 1
                            dao.upsertMacro(
                                CustomMacroEntity(
                                    id = UUID.randomUUID().toString(),
                                    name = m.name,
                                    fragment = m.fragment,
                                    gridOrder = nextOrder,
                                    createdAt = now,
                                    updatedAt = now,
                                    sourceHash = m.sourceHash,
                                ),
                            )
                        }
                    }
                    importBanner = true to "Imported ${res.bundle.prompts.size} prompts and ${res.bundle.macros.size} macros"
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        ScreenHeader("Prompt Library", "Shared with keyboard saved prompts & custom macros")

        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            PillSegments(
                options = LibraryTab.entries,
                selected = activeTab,
                label = { it.label },
                onSelect = { activeTab = it },
                modifier = Modifier.fillMaxWidth(),
            )

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Import JSON", { jsonPicker.launch(arrayOf("application/json", "*/*")) }, filled = true)
                if (activeTab == LibraryTab.PROMPTS) {
                    PillButton("+ New prompt", { showNewPrompt = true })
                } else {
                    PillButton("+ New macro", { showNewMacro = true })
                }
            }

            importBanner?.let { (ok, msg) ->
                Panel(accent = if (ok) SignalKind.LOCAL else SignalKind.FAULT) {
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = if (ok) cs.onSurface else cs.error)
                }
            }

            if (activeTab == LibraryTab.PROMPTS) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Filter prompts or tags") },
                    singleLine = true,
                    shape = if (isHellscape()) MaterialTheme.shapes.extraSmall else RectangleShape,
                    colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
                )
            }
        }

        GroupLabel(if (activeTab == LibraryTab.PROMPTS) "Saved prompts (${prompts.size})" else "Custom macros (${macros.size})")

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (activeTab == LibraryTab.PROMPTS) {
                if (prompts.isEmpty()) {
                    item {
                        Panel {
                            Text(
                                "No saved prompts yet. Add one above, import a JSON bundle, or save any message from Chat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(prompts, key = { it.id }) { p ->
                        Panel(accent = if (p.pinned) SignalKind.CAUTION else null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    (if (p.pinned) "[PIN] " else "") + Markdown.plainInline(p.title),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = cs.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    p.sourceHash.take(12),
                                    style = CodeStyle,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            // F-06: a long body folds at three lines with a visible "Show more" that unfolds it.
                            var bodyOpen by rememberSaveable(p.id) { mutableStateOf(false) }
                            var bodyClipped by remember(p.id, p.body) { mutableStateOf(false) }
                            Text(
                                p.body,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = if (bodyOpen) Int.MAX_VALUE else 3,
                                overflow = TextOverflow.Ellipsis,
                                onTextLayout = { if (!bodyOpen) bodyClipped = it.hasVisualOverflow },
                            )
                            if (bodyClipped || bodyOpen) {
                                TextButton(onClick = { bodyOpen = !bodyOpen }) { Text(if (bodyOpen) "Show less" else "Show more") }
                            }
                            if (p.tags.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text("tags: ${p.tags}", style = CodeStyle, color = cs.primary)
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ActionChip("Use in Chat", filled = true) {
                                    scope.launch {
                                        dao.markUsed(p.id, System.currentTimeMillis())
                                        onUsePrompt(p)
                                    }
                                }
                                ActionChip("Edit", filled = false) { editingPrompt = p }
                                ActionChip(if (p.pinned) "Unpin" else "Pin", filled = false) {
                                    scope.launch {
                                        dao.upsertPrompt(p.copy(pinned = !p.pinned, updatedAt = System.currentTimeMillis()))
                                    }
                                }
                                ActionChip("Delete", filled = false) { confirmDelete = p }
                            }
                        }
                    }
                }
            } else {
                if (macros.isEmpty()) {
                    item {
                        Panel {
                            Text(
                                "No custom macros yet. Add a reusable fragment or import a JSON bundle.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    items(macros, key = { it.id }) { m ->
                        Panel {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(m.name, style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.weight(1f))
                                Text(m.sourceHash.take(12), style = CodeStyle, color = cs.onSurfaceVariant)
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(m.fragment, style = CodeStyle, color = cs.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ActionChip("Edit", filled = false) { editingMacro = m }
                                ActionChip("Delete", filled = false) {
                                    scope.launch { dao.deleteMacro(m.id) }
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }

    if (showNewPrompt) {
        SavePromptDialog(
            initialBody = "",
            onDismiss = { showNewPrompt = false },
            onSave = { title, body, tags, allowCloud ->
                val now = System.currentTimeMillis()
                scope.launch {
                    dao.upsertPrompt(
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
                    showNewPrompt = false
                }
            },
        )
    }

    editingPrompt?.let { p ->
        SavePromptDialog(
            initialBody = p.body,
            initialTitle = p.title,
            initialTags = p.tags,
            initialAllowCloud = p.allowCloud,
            dialogTitle = "Edit prompt",
            onDismiss = { editingPrompt = null },
            onSave = { title, body, tags, allowCloud ->
                scope.launch {
                    dao.upsertPrompt(p.edited(title, body, tags, System.currentTimeMillis(), allowCloud))
                    editingPrompt = null
                }
            },
        )
    }

    if (showNewMacro) {
        MacroDialog(
            dialogTitle = "New custom macro",
            onDismiss = { showNewMacro = false },
            onSave = { name, fragment ->
                val now = System.currentTimeMillis()
                scope.launch {
                    val order = dao.maxMacroOrder() + 1
                    dao.upsertMacro(
                        CustomMacroEntity(
                            id = UUID.randomUUID().toString(),
                            name = name,
                            fragment = fragment,
                            gridOrder = order,
                            createdAt = now,
                            updatedAt = now,
                            sourceHash = sha256(fragment),
                        ),
                    )
                    showNewMacro = false
                }
            },
        )
    }

    editingMacro?.let { m ->
        MacroDialog(
            dialogTitle = "Edit macro",
            initialName = m.name,
            initialFragment = m.fragment,
            onDismiss = { editingMacro = null },
            onSave = { name, fragment ->
                scope.launch {
                    dao.upsertMacro(m.edited(name, fragment, System.currentTimeMillis()))
                    editingMacro = null
                }
            },
        )
    }
}

/** New or edit dialog for a custom macro; returns trimmed name and fragment. */
@Composable
private fun MacroDialog(
    dialogTitle: String,
    onDismiss: () -> Unit,
    onSave: (name: String, fragment: String) -> Unit,
    initialName: String = "",
    initialFragment: String = "",
) {
    var name by remember(initialName) { mutableStateOf(initialName.take(ImportValidator.MAX_TITLE)) }
    var fragment by remember(initialFragment) { mutableStateOf(initialFragment.take(ImportValidator.MAX_FRAGMENT)) }
    val dialogShape = if (isHellscape()) MaterialTheme.shapes.large else RectangleShape
    val fieldShape = if (isHellscape()) MaterialTheme.shapes.extraSmall else RectangleShape
    AlertDialog(
        shape = dialogShape,
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name, { if (it.length <= ImportValidator.MAX_TITLE) name = it },
                    label = { Text("Name") }, singleLine = true, shape = fieldShape,
                )
                OutlinedTextField(
                    fragment, { if (it.length <= ImportValidator.MAX_FRAGMENT) fragment = it },
                    label = { Text("Fragment") }, minLines = 3, maxLines = 6, shape = fieldShape,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank() && fragment.isNotBlank(),
                onClick = { onSave(name.trim(), fragment.trim()) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
fun SavePromptDialog(
    initialBody: String,
    onDismiss: () -> Unit,
    onSave: (title: String, body: String, tags: String, allowCloud: Boolean) -> Unit,
    initialTitle: String? = null,
    initialTags: String = "",
    /** The prompt's Open WebUI permission; new prompts allow it (the keyboard's engine pick and cloud rules still decide). */
    initialAllowCloud: Boolean = true,
    dialogTitle: String = "Save to Prompt Library",
) {
    var title by remember(initialBody, initialTitle) {
        mutableStateOf(
            (initialTitle ?: initialBody.lineSequence().firstOrNull().orEmpty().trim().take(48))
                .take(ImportValidator.MAX_TITLE),
        )
    }
    var body by remember(initialBody) { mutableStateOf(initialBody.take(ImportValidator.MAX_BODY)) }
    var tags by remember(initialTags) { mutableStateOf(initialTags) }
    var keepOnPhone by remember(initialAllowCloud) { mutableStateOf(!initialAllowCloud) }
    val dialogShape = if (isHellscape()) MaterialTheme.shapes.large else RectangleShape
    val fieldShape = if (isHellscape()) MaterialTheme.shapes.extraSmall else RectangleShape

    AlertDialog(
        shape = dialogShape,
        onDismissRequest = onDismiss,
        title = { Text(dialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    title, { if (it.length <= ImportValidator.MAX_TITLE) title = it },
                    label = { Text("Title") }, singleLine = true, shape = fieldShape,
                )
                OutlinedTextField(
                    body, { if (it.length <= ImportValidator.MAX_BODY) body = it },
                    label = { Text("Prompt body") }, minLines = 3, maxLines = 6, shape = fieldShape,
                )
                OutlinedTextField(
                    tags, { tags = it },
                    label = { Text("Tags (comma-separated)") }, singleLine = true, shape = fieldShape,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Keep on phone", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "Keyboard runs of this prompt never go to Open WebUI, even when it is chosen.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = keepOnPhone, onCheckedChange = { keepOnPhone = it })
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank() && body.isNotBlank(),
                onClick = { onSave(title.trim(), body.trim(), tags.trim(), !keepOnPhone) },
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun ActionChip(label: String, filled: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = if (isHellscape()) MaterialTheme.shapes.small else RectangleShape
    Box(
        Modifier
            .clip(shape)
            .background(if (filled) cs.primary else cs.surfaceContainerLow, shape)
            .then(if (!filled) Modifier.border(1.dp, cs.outline, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (filled) cs.onPrimary else cs.onSurface,
        )
    }
}
