package dev.lattice.edge.ime.views

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.lattice.edge.ime.ApplyFeedback
import dev.lattice.edge.ime.CustomMacro
import dev.lattice.edge.ime.DiffEngine
import dev.lattice.edge.ime.DiffSpan
import dev.lattice.edge.ime.DrawerMetrics
import dev.lattice.edge.ime.DrawerView
import dev.lattice.edge.ime.ImeRouterPolicy
import dev.lattice.edge.ime.ImeState
import dev.lattice.edge.ime.KeyboardEngine
import dev.lattice.edge.ime.Length
import dev.lattice.edge.ime.Macro
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.SAVED_RULE_ACTION
import dev.lattice.edge.ime.ScopePick
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.ime.data.CloudRuleEntity
import dev.lattice.edge.ime.data.CustomMacroEntity
import dev.lattice.edge.ime.data.SavedPromptEntity
import dev.lattice.edge.ime.data.toCloudRule
import dev.lattice.edge.hash.sha256
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.Router
import dev.lattice.edge.ui.theme.CodeStyle
import dev.lattice.edge.ui.theme.LocalControlStyle
import dev.lattice.edge.ui.theme.LocalExtendedColors
import kotlinx.coroutines.flow.Flow

interface DrawerActions {
    fun show(v: DrawerView)
    fun prompts(q: String): Flow<List<SavedPromptEntity>>
    fun customMacros(): Flow<List<CustomMacroEntity>>
    fun cloudRules(): Flow<List<CloudRuleEntity>>
    fun runSaved(p: SavedPromptEntity)
    fun newCustomPrompt(title: String, body: String)
    fun deletePrompt(p: SavedPromptEntity)
    fun togglePromptPinned(p: SavedPromptEntity)
    /** Swaps pinned prompt [p] with its neighbour: [delta] -1 moves it up, 1 moves it down. */
    fun movePromptPin(p: SavedPromptEntity, delta: Int)
    fun togglePromptCloud(p: SavedPromptEntity)
    fun deleteMacro(m: CustomMacroEntity)
    fun reorderMacro(m: CustomMacroEntity, newGridOrder: Int)
    fun assignMacroSlot(m: CustomMacroEntity, slot: Int?)
    /** Opens the app's Prompt Library editor for [p] (the keyboard has no text fields of its own). */
    fun editPrompt(p: SavedPromptEntity)
    /** Opens the app's Prompt Library editor for custom macro [m]. */
    fun editMacro(m: CustomMacroEntity)
    fun runSpec(spec: PromptBuilder.Spec, actionKey: String, toBuffer: Boolean = false)
    fun apply()
    /** Copies the visible result to the clipboard, finished or not. */
    fun copyResult()
    fun cycle()
    fun cancel()
    fun savePrompt()
    fun undo()
    fun insertBuffer()
    fun useBufferAsInput()
    fun setCloudRule(action: String, enabled: Boolean)
    /** Flips the keyboard engine between On-device and Open WebUI. Never opens the cloud by itself. */
    fun toggleEngine()
    /** Writes the one stored "allow cloud everywhere" flag. Callers confirm before turning it on. */
    fun setCloudEverywhere(on: Boolean)
    /** [id] null means the app's default Open WebUI model. */
    fun pickModel(id: String?)
    fun refreshModels()
    val hostPackage: String?
}

@Composable
fun Drawer(state: ImeState, a: DrawerActions) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(cs.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(4.dp)) {
            DrawerView.entries.forEach { v -> Pill(v.label, state.view == v) { a.show(v) } }
        }
        when (state.view) {
            DrawerView.LIBRARY -> LibraryView(state, a)
            DrawerView.MACROS -> MacroView(state, a)
            DrawerView.DIFF -> DiffDeck(state, a)
            DrawerView.TONE -> ToneView(state, a)
            DrawerView.TRANSLATE -> TranslateView(state, a)
            DrawerView.BUFFER -> BufferView(state, a)
        }
    }
}

/** Arrow deltas passed to [DrawerActions.movePromptPin]. */
const val PIN_UP = -1
const val PIN_DOWN = 1

@Composable
private fun ConfirmDeleteDialog(title: String, name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text("\"$name\" will be removed. This cannot be undone.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun LibraryView(state: ImeState, a: DrawerActions) {
    val cs = MaterialTheme.colorScheme
    val items by remember(state.query) { a.prompts(state.query) }.collectAsState(initial = emptyList())
    var showCreatePrompt by remember { mutableStateOf(false) }
    var pendingDeletePrompt by remember { mutableStateOf<SavedPromptEntity?>(null) }
    var draftTitle by remember { mutableStateOf("") }
    var draftBody by remember { mutableStateOf("") }
    Column {
        val tags = items.flatMap { it.tags.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 4.dp)) {
            if (state.query.isNotEmpty()) {
                Pill("All", false) { state.query = "" }
            }
            Pill("+ New Prompt", false) {
                draftTitle = "Custom ${items.size + 1}"
                draftBody = state.lastSpec?.let { PromptBuilder.system(it) + "\n\n{{text}}" } ?: "Rewrite: {{text}}"
                showCreatePrompt = true
            }
            tags.forEach { t -> Pill(t, state.query == t) { state.query = if (state.query == t) "" else t } }
        }
        LazyColumn(Modifier.height(170.dp)) {
            items(items, key = { it.id }) { p ->
                Column(
                    Modifier.fillMaxWidth().padding(4.dp).clip(MaterialTheme.shapes.medium).background(cs.surfaceContainer).padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Column(Modifier.fillMaxWidth().clickable { a.runSaved(p) }) {
                        Text((if (p.pinned) "📌 " else "") + p.title, color = cs.onSurface, fontSize = 14.sp)
                        Text(p.body, color = cs.onSurfaceVariant, fontSize = 12.sp, maxLines = 2)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Pill(if (p.pinned) "Unpin" else "Pin", p.pinned) { a.togglePromptPinned(p) }
                        if (p.pinned) {
                            Pill("↑", false) { a.movePromptPin(p, PIN_UP) }
                            Pill("↓", false) { a.movePromptPin(p, PIN_DOWN) }
                        }
                        Pill(if (p.allowCloud) "Cloud" else "Phone", p.allowCloud) { a.togglePromptCloud(p) }
                        Pill("Edit", false) { a.editPrompt(p) }
                        Pill("Del", false) { pendingDeletePrompt = p }
                    }
                }
            }
        }
        pendingDeletePrompt?.let { target ->
            ConfirmDeleteDialog(
                title = "Delete saved prompt?",
                name = target.title,
                onConfirm = { a.deletePrompt(target); pendingDeletePrompt = null },
                onDismiss = { pendingDeletePrompt = null },
            )
        }
        if (showCreatePrompt) {
            AlertDialog(
                onDismissRequest = { showCreatePrompt = false },
                title = { Text("New saved prompt") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = draftTitle,
                            onValueChange = { if (it.length <= 80) draftTitle = it },
                            label = { Text("Title") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            value = draftBody,
                            onValueChange = { if (it.length <= 8000) draftBody = it },
                            label = { Text("Body") },
                            minLines = 2,
                            maxLines = 4,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = draftTitle.isNotBlank() && draftBody.isNotBlank(),
                        onClick = {
                            a.newCustomPrompt(draftTitle.trim(), draftBody.trim())
                            showCreatePrompt = false
                        },
                    ) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { showCreatePrompt = false }) { Text("Cancel") }
                },
            )
        }
    }
}

@Composable
private fun MacroView(state: ImeState, a: DrawerActions) {
    val cs = MaterialTheme.colorScheme
    val custom by remember { a.customMacros() }.collectAsState(initial = emptyList())
    var routedMacro by remember { mutableStateOf<CustomMacroEntity?>(null) }
    var pendingDeleteMacro by remember { mutableStateOf<CustomMacroEntity?>(null) }
    val activeCustom = remember(custom, state.customMacroIds) {
        custom.filter { it.id in state.customMacroIds }
            .sortedWith(compareBy({ it.gridOrder }, { it.id }))
            .map { CustomMacro(it.id, it.name, it.fragment, it.gridOrder) }
    }
    val spec = PromptBuilder.Spec(macros = state.macros, custom = activeCustom)
    val preview = PromptBuilder.preview(spec, "{{text}}")
    val onRun = { a.runSpec(spec, "MACRO", toBuffer = Macro.BUFFER_ONLY in state.macros) }
    val onSave = { state.lastSpec = spec; a.newCustomPrompt("Macros: " + state.macros.joinToString("+"), PromptBuilder.system(spec) + "\n\n{{text}}") }
    // Sizes come from DrawerMetrics, so DRAWER_MAX is exactly the height of this tab without custom macros.
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = DrawerMetrics.CONTENT_VPAD.dp),
        verticalArrangement = Arrangement.spacedBy(DrawerMetrics.GAP.dp),
    ) {
        // One height for every theme (84 dp, was 70 + 14). Horus: ink border, surface fill, mono 12sp.
        // Other themes keep the old fill, no border and 11sp body text.
        val horus = LocalControlStyle.current.outlined
        val boxBase = Modifier.fillMaxWidth()
        Column((if (horus) boxBase.background(cs.surface).border(1.dp, cs.outline) else boxBase.background(cs.surfaceContainer)).padding(8.dp)) {
            Text(
                preview, color = cs.onSurface,
                style = if (horus) CodeStyle else LocalTextStyle.current,
                fontSize = if (horus) 12.sp else 11.sp, lineHeight = 16.sp,
                modifier = Modifier.fillMaxWidth().height(48.dp).verticalScroll(rememberScrollState()),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "~${Router.estimateTokens(listOf(ChatMsg(Role.SYSTEM, preview)))} tokens · ${sha256(preview).take(12)}",
                color = cs.onSurfaceVariant,
                style = if (horus) CodeStyle else LocalTextStyle.current,
                fontSize = if (horus) 12.sp else 11.sp, lineHeight = 16.sp, maxLines = 1,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(DrawerMetrics.TILE_GAP.dp)) {
            Macro.entries.chunked(3).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(DrawerMetrics.TILE_GAP.dp)) {
                    row.forEach { m ->
                        MacroButton(
                            macro = m,
                            active = state.macros,
                            onToggle = { state.macros = PromptBuilder.toggle(state.macros, m) },
                            modifier = Modifier.weight(1f).heightIn(min = DrawerMetrics.TILE.dp),
                        )
                    }
                }
            }
        }
        if (custom.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Custom macros (tap to toggle)", fontSize = 11.sp, color = cs.onSurfaceVariant)
                custom.forEach { m ->
                    val selected = m.id in state.customMacroIds
                    val slotLabel = m.gridSlot?.let { "S${it + 1}" } ?: "Off"
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pill(m.name, selected) {
                            state.customMacroIds = if (selected) state.customMacroIds - m.id else state.customMacroIds + m.id
                        }
                        Pill(slotLabel, m.gridSlot != null) { routedMacro = m }
                        Pill("✎", false) { a.editMacro(m) }
                        Pill("✕", false) { pendingDeleteMacro = m }
                    }
                }
            }
        }
        pendingDeleteMacro?.let { target ->
            ConfirmDeleteDialog(
                title = "Delete custom macro?",
                name = target.name,
                onConfirm = { a.deleteMacro(target); pendingDeleteMacro = null },
                onDismiss = { pendingDeleteMacro = null },
            )
        }
        routedMacro?.let { target ->
            AlertDialog(
                onDismissRequest = { routedMacro = null },
                title = { Text("Grid slot · ${target.name}") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Route to 12-key macro grid slot (1–12) or detach:", fontSize = 12.sp, color = cs.onSurfaceVariant)
                        (0 until 12).chunked(4).forEach { rowSlots ->
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                rowSlots.forEach { slot ->
                                    Pill(
                                        label = "S${slot + 1}",
                                        on = target.gridSlot == slot,
                                        onClick = {
                                            a.assignMacroSlot(target, slot)
                                            routedMacro = null
                                        },
                                    )
                                }
                            }
                        }
                        Pill("Unassign slot", false) {
                            a.assignMacroSlot(target, null)
                            routedMacro = null
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { routedMacro = null }) { Text("Close") }
                },
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ActionButton("Run", true, onRun, Modifier.weight(1f))
            ActionButton("Save as Prompt", false, onSave, Modifier.weight(1f))
        }
    }
}

@Composable
private fun DiffDeck(state: ImeState, a: DrawerActions) {
    val cs = MaterialTheme.colorScheme
    val cand = state.deckText
    Column(Modifier.padding(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.badge + if (state.cloudUsed) "  ☁" else "", color = cs.onSurfaceVariant, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text("${if (state.candidates.isEmpty()) 0 else state.index + 1}/3", color = cs.onSurfaceVariant, fontSize = 11.sp,
                modifier = Modifier.clickable { if (state.candidates.isNotEmpty()) state.index = (state.index + 1) % state.candidates.size })
        }
        val old = state.source?.text.orEmpty()
        val spans = if (cand == null) emptyList() else DiffEngine.diff(old, cand)
        val text = buildAnnotatedString {
            spans.forEach { s ->
                when (s) {
                    is DiffSpan.Equal -> append(s.text)
                    is DiffSpan.Delete -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, background = cs.error.copy(alpha = 0.24f))) { append(s.text) }
                    is DiffSpan.Insert -> withStyle(SpanStyle(background = cs.tertiary, color = cs.onTertiary)) { append(s.text) }
                }
            }
        }
        BasicText(text, style = TextStyle(color = cs.onSurface, fontSize = 14.sp), modifier = Modifier.fillMaxWidth().height(120.dp).verticalScroll(rememberScrollState()))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // The close button stays outside the scrolling part, so it is always in reach.
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // The label changes when a result is showing that cannot be applied, so the button does not look usable.
                val applyLabel = ApplyFeedback.label(state.streaming, state.candidates.getOrNull(state.index))
                if (!state.bufferMode) Pill(applyLabel, !state.streaming && state.applyable != null) { if (!state.streaming) a.apply() }
                Pill("Copy", false) { a.copyResult() }
                Pill("Cycle", false) { a.cycle() }
                Pill("Save Prompt", false) { a.savePrompt() }
            }
            Pill("✕", false) { a.cancel() }
        }
    }
}

@Composable
private fun ScopePills(state: ImeState) = Row {
    Pill("Current Sentence", state.scope == ScopePick.SENTENCE) { state.scope = ScopePick.SENTENCE }
    Pill("Selection", state.scope == ScopePick.SELECTION) { if (state.hasSelection) state.scope = ScopePick.SELECTION }
}

@Composable
private fun ToneView(state: ImeState, a: DrawerActions) = Column(Modifier.padding(4.dp)) {
    ScopePills(state)
    Text("Tone", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(Modifier.horizontalScroll(rememberScrollState())) { Tone.entries.forEach { t -> Pill(t.name.lowercase().replaceFirstChar { it.uppercase() }, state.tone == t) { state.tone = t } } }
    Text("Length", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row { Length.entries.forEach { l -> Pill(l.name.lowercase().replaceFirstChar { it.uppercase() }, state.length == l) { state.length = l } } }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Pill("JSON Schema", state.structuredJson) { state.structuredJson = !state.structuredJson }
        Pill("Preview Diff", true) {
            a.runSpec(
                PromptBuilder.Spec(
                    tone = state.tone,
                    length = state.length,
                    structuredJson = state.structuredJson,
                ),
                "TONE_LENGTH",
            )
        }
    }
}

private val LANGS = listOf("English", "Spanish", "French", "German", "Italian", "Portuguese", "Japanese")

@Composable
private fun TranslateView(state: ImeState, a: DrawerActions) = Column(Modifier.padding(4.dp)) {
    val cs = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Pill(state.langFrom, false) { state.langFrom = LANGS[(LANGS.indexOf(state.langFrom) + 1) % LANGS.size] }
        Pill("⇄", false) { val f = state.langFrom; state.langFrom = state.langTo; state.langTo = f }
        Pill(state.langTo, false) { state.langTo = LANGS[(LANGS.indexOf(state.langTo) + 1) % LANGS.size] }
        Pill(state.tone.name.lowercase(), false) { state.tone = Tone.entries[(state.tone.ordinal + 1) % Tone.entries.size] }
    }
    ScopePills(state)
    Text(state.source?.text ?: "Source: current sentence or selection", fontSize = 12.sp, color = cs.onSurfaceVariant, maxLines = 2, modifier = Modifier.padding(4.dp))
    Text(state.visible ?: "Translation preview", fontSize = 13.sp, color = cs.onSurface, maxLines = 3, modifier = Modifier.padding(4.dp))
    // No Apply here (spec 3.6): Preview Diff is the only way to write.
    Row {
        Pill("Preview Diff", true) { a.runSpec(PromptBuilder.Spec(translateTo = state.langTo, tone = state.tone), "TRANSLATE") }
        Pill("To Buffer", false) { a.runSpec(PromptBuilder.Spec(translateTo = state.langTo, tone = state.tone), "TRANSLATE", toBuffer = true) }
    }
}

@Composable
private fun BufferView(state: ImeState, a: DrawerActions) = Column(Modifier.padding(6.dp).verticalScroll(rememberScrollState())) {
    val cs = MaterialTheme.colorScheme
    val rules by remember { a.cloudRules() }.collectAsState(initial = emptyList())
    Text(state.buffer ?: "Buffer empty", fontSize = 12.sp, color = cs.onSurface, maxLines = 4)
    Row {
        Pill("Use as Input", false) { a.useBufferAsInput() }
        Pill("Insert via Diff", false) { a.insertBuffer() }
    }
    Text("Gemma: ${state.gemmaState} · Nano: ${state.nano.name.lowercase()} (retries next session)", fontSize = 12.sp, color = cs.onSurfaceVariant)
    CloudSection(state, a, rules)
    val pkg = a.hostPackage ?: return@Column
    Text("Cloud for $pkg (default off)", fontSize = 12.sp, color = LocalExtendedColors.current.warning)
    val cloudRules = rules.map { it.toCloudRule() }
    ImeRouterPolicy.KEYBOARD_RULE_ACTIONS.forEach { act ->
        // The switch shows the permission the policy actually gives, so it cannot read off while the
        // text still goes to the cloud through the global flag or a wildcard rule.
        val on = ImeRouterPolicy.appRuleAllowed(cloudRules, pkg, listOf(act), state.cloudEverywhere)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (act == SAVED_RULE_ACTION) "LIBRARY PROMPTS" else act, fontSize = 12.sp, color = cs.onSurface, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = { a.setCloudRule(act, it) })
        }
    }
}

/** Top of the cloud section (spec 3.7): the allow-everywhere switch, the engine choice, the Open WebUI model. */
@Composable
private fun CloudSection(state: ImeState, a: DrawerActions, rules: List<CloudRuleEntity>) {
    val cs = MaterialTheme.colorScheme
    var confirm by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Allow cloud everywhere (default off)", fontSize = 12.sp, color = LocalExtendedColors.current.warning, modifier = Modifier.weight(1f))
        Switch(checked = state.cloudEverywhere, onCheckedChange = { if (it) confirm = true else { confirm = false; a.setCloudEverywhere(false) } })
    }
    if (confirm) {
        Column(Modifier.fillMaxWidth().background(cs.surfaceContainer).padding(8.dp)) {
            Text(
                "Text from any app may be sent to your Open WebUI server when Open WebUI is chosen. Password and other protected fields are still never sent.",
                fontSize = 12.sp, color = cs.onSurface,
            )
            Row {
                Pill("Allow everywhere", true) { confirm = false; a.setCloudEverywhere(true) }
                Pill("Cancel", false) { confirm = false }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Engine", fontSize = 12.sp, color = cs.onSurfaceVariant, modifier = Modifier.padding(end = 6.dp))
        Pill("On-device", state.engine == KeyboardEngine.DEVICE) { if (state.engine != KeyboardEngine.DEVICE) a.toggleEngine() }
        Pill("Open WebUI", state.engine == KeyboardEngine.OWUI) { if (state.engine != KeyboardEngine.OWUI) a.toggleEngine() }
    }
    if (state.engine == KeyboardEngine.OWUI) {
        // The controller loads the list only while cloud is open for this app; otherwise it sets a note.
        LaunchedEffect(state.cloudEverywhere, rules, state.engine) { a.refreshModels() }
        val models = state.owuiModels
        val picked = state.remoteModel
        state.modelsNote?.let { Text(it, fontSize = 12.sp, color = cs.onSurfaceVariant) }
        // The picker stays up when the list could not be loaded: the user still picks the app default
        // or a model, and sees which one the keyboard will use.
        if (models != null || state.owuiModelsFailed) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                Pill("App default", picked == null) { a.pickModel(null) }
                models?.forEach { m -> Pill(m.name.take(28), picked == m.id) { a.pickModel(m.id) } }
            }
            if (models == null && picked != null) {
                Text("Using ${picked.take(28)}", fontSize = 12.sp, color = cs.onSurfaceVariant)
            }
        }
    }
}
