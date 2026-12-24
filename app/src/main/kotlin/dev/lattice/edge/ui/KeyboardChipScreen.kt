package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.ime.ChipScope
import dev.lattice.edge.ime.ChipSettings
import dev.lattice.edge.ime.ContextPlacement
import dev.lattice.edge.ime.KeyboardPrompt
import dev.lattice.edge.ime.KeyboardSettings
import dev.lattice.edge.ime.PromptBuilder
import dev.lattice.edge.ime.RefineAction
import dev.lattice.edge.ime.ResultMode
import dev.lattice.edge.ui.components.CollapsibleCard
import dev.lattice.edge.ui.components.ControlButton
import dev.lattice.edge.ui.components.ControlStyle
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** The sample text the preview edits (mockup artboard 2). */
private const val PREVIEW_TEXT = "hey so i just wanted to say that i think we should maybe move the call to friday if thats ok"

/**
 * Settings > Keyboard > Edit a chip (mockup artboard 2, drawn for Tighten).
 *
 * Every control edits a local draft; Save writes the chip through the store's atomic update, and Reset
 * puts the draft back to the built-in defaults. The preview is the real [KeyboardPrompt] output for the
 * draft: no run, no network, no log.
 */
@Composable
fun KeyboardChipScreen(graph: AppGraph, name: String, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    KeyboardChipScreen(
        name = name,
        settings = graph.settings.flow,
        onSave = { next ->
            scope.launch {
                graph.settings.updateKeyboardSettings { s -> s.copy(chips = s.chips + (name to next.normalized())) }
                onClose()
            }
        },
        onClose = onClose,
    )
}

/**
 * The chip editor behind a nullable settings flow. The editor is not composed until [settings]
 * emits a real stored value, so its draft never starts from [AppSettings] defaults.
 */
@Composable
internal fun KeyboardChipScreen(
    name: String,
    settings: Flow<AppSettings?>,
    onSave: (ChipSettings) -> Unit,
    onClose: () -> Unit,
) {
    val loaded by settings.collectAsStateWithLifecycle(initialValue = null)
    val keyboard = loaded?.keyboardSettings
    if (keyboard == null) {
        KeyboardScreenLoading(
            title = "Edit $name",
            subtitle = "What the $name chip sends to the model.",
            onClose = onClose,
        )
        return
    }
    ChipEditor(name, keyboard, onSave, onClose)
}

@Composable
private fun ChipEditor(
    name: String,
    keyboard: KeyboardSettings,
    onSave: (ChipSettings) -> Unit,
    onClose: () -> Unit,
) {
    val stored = keyboard.chip(name)
    var draft by remember(name) { mutableStateOf(stored) }

    val spec = remember(name) { chipSpec(name) }
    val builtIn = remember(spec) { spec.refine?.fragment.orEmpty() }
    val previewKeyboard = keyboard.copy(chips = keyboard.chips + (name to draft))
    val previewSystem = KeyboardPrompt.system(spec, previewKeyboard, previewContext(draft, keyboard))
    val previewUser = KeyboardPrompt.user(spec, PREVIEW_TEXT)

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = InstrumentSpacing.xl),
    ) {
        KeyboardScreenHeader("Edit $name", "What the $name chip sends to the model.", onClose)

        CollapsibleCard("Instruction", if (draft.instruction.isBlank()) "Built-in" else null, initiallyOpen = true) {
            OutlinedTextField(
                value = draft.instruction.ifEmpty { builtIn },
                onValueChange = { draft = draft.copy(instruction = it) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                label = { Text("Instruction") },
            )
            Text(
                "Empty uses the built-in instruction. Reset to default puts the built-in one back.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
            )
            ControlButton(
                onClick = { draft = ChipSettings.defaultFor(name) },
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
                style = ControlStyle.OUTLINED,
            ) { ink -> Text("Reset to default", color = ink) }
        }

        GroupLabel("Rules")
        CollapsibleCard("Rules", rulesSummary(draft), initiallyOpen = true) {
            ToggleRow(
                title = "Same language as the text",
                detail = "Reply in the same language as the text.",
                checked = draft.sameLanguage,
                onChange = { draft = draft.copy(sameLanguage = it) },
            )
            ToggleRow(
                title = "Never longer than the original",
                detail = "Never make it longer than the original.",
                checked = draft.neverLonger,
                onChange = { draft = draft.copy(neverLonger = it) },
            )
            ToggleRow(
                title = "Return only the rewritten text",
                detail = "Return only the rewritten text. Do not wrap it in quotes. No commentary, no leading blank lines.",
                checked = draft.resultOnly,
                onChange = { draft = draft.copy(resultOnly = it) },
            )
        }

        GroupLabel("What it reads")
        CollapsibleCard("Your text", scopeSummary(draft), initiallyOpen = true) {
            PillSegments(
                options = ChipScope.entries,
                selected = draft.scope,
                label = { if (it == ChipScope.WHOLE_FIELD) "Whole field" else "Selection, else field" },
                onSelect = { draft = draft.copy(scope = it) },
                modifier = Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            )
            Text(
                "Up to 8,000 chars. Longer text is refused, not cut.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CollapsibleCard("Page on screen", if (draft.pageContext) "On" else "Off", initiallyOpen = true) {
            ToggleRow(
                title = "Page on screen",
                detail = "On: adds up to ${keyboard.pageContextChars} chars read from the app behind the keyboard.",
                checked = draft.pageContext,
                onChange = { draft = draft.copy(pageContext = it) },
            )
        }
        CollapsibleCard("Open chat", if (draft.chatContext) "On" else "Off", initiallyOpen = true) {
            ToggleRow(
                title = "Open chat",
                detail = "On: adds up to ${keyboard.chatContextChars} chars of the chat you last had open.",
                checked = draft.chatContext,
                onChange = { draft = draft.copy(chatContext = it) },
            )
        }
        CollapsibleCard("Where context goes", if (draft.placement == ContextPlacement.BEFORE_INSTRUCTION) "Before" else "After", initiallyOpen = true) {
            PillSegments(
                options = ContextPlacement.entries,
                selected = draft.placement,
                label = { if (it == ContextPlacement.BEFORE_INSTRUCTION) "Before the instruction" else "After the instruction" },
                onSelect = { draft = draft.copy(placement = it) },
                modifier = Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            )
        }

        GroupLabel("Model")
        CollapsibleCard("Use the keyboard defaults", if (draft.useKeyboardDefaults) "Keyboard defaults" else "$name's own", initiallyOpen = true) {
            ToggleRow(
                title = "Use the keyboard defaults",
                detail = "Gemma or GGUF · temperature %.2f · top-k %d · top-p %.2f".format(
                    keyboard.sampling.temperature, keyboard.sampling.topK, keyboard.sampling.topP,
                ),
                checked = draft.useKeyboardDefaults,
                onChange = { draft = draft.copy(useKeyboardDefaults = it) },
            )
        }

        GroupLabel("Result")
        CollapsibleCard("Result", resultSummary(draft), initiallyOpen = true) {
            PillSegments(
                options = ResultMode.entries,
                selected = draft.result,
                label = { when (it) { ResultMode.SHOW_DIFF -> "Show diff"; ResultMode.APPLY_NOW -> "Apply now"; ResultMode.COPY -> "Copy" } },
                onSelect = { draft = draft.copy(result = it) },
                modifier = Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            )
        }

        GroupLabel("What the model gets")
        CollapsibleCard("Preview", "Read-only preview", initiallyOpen = true) {
            PreviewBlock(previewSystem)
            PreviewBlock(previewUser)
            Text(
                "New: your text is fenced, so the model edits it instead of answering it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
            )
        }

        ControlButton(
            onClick = {
                val next = draft.normalized()
                if (next == stored) onClose() else onSave(next)
            },
            modifier = Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
            style = ControlStyle.FILLED,
        ) { ink -> Text("Save", color = ink) }
    }
}

/** The prompt spec a chip name stands for (artboard 2 is drawn for Tighten). */
internal fun chipSpec(name: String): PromptBuilder.Spec = when (name) {
    "Polish" -> PromptBuilder.Spec(refine = RefineAction.POLISH)
    "Deconstruct" -> PromptBuilder.Spec(refine = RefineAction.DECONSTRUCT)
    else -> PromptBuilder.Spec(refine = RefineAction.TIGHTEN)
}

/** The context the chip would read, as the preview shows it; null when the chip reads nothing. */
private fun previewContext(chip: ChipSettings, keyboard: KeyboardSettings): String? = when {
    chip.pageContext && chip.chatContext ->
        "Page: up to ${keyboard.pageContextChars} chars from the app behind the keyboard.\n" +
            "Chat: up to ${keyboard.chatContextChars} chars of the chat you last had open."
    chip.pageContext -> "Page: up to ${keyboard.pageContextChars} chars from the app behind the keyboard."
    chip.chatContext -> "Chat: up to ${keyboard.chatContextChars} chars of the chat you last had open."
    else -> null
}

/** A read-only block of prompt text. */
@Composable
internal fun PreviewBlock(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = InstrumentSpacing.xs),
    )
}

private fun rulesSummary(chip: ChipSettings): String {
    val on = listOfNotNull(
        "same language".takeIf { chip.sameLanguage },
        "never longer".takeIf { chip.neverLonger },
        "result only".takeIf { chip.resultOnly },
    )
    return if (on.isEmpty()) "No rules" else on.joinToString(" · ")
}

private fun scopeSummary(chip: ChipSettings): String =
    if (chip.scope == ChipScope.WHOLE_FIELD) "Whole field" else "Selection, else field"

private fun resultSummary(chip: ChipSettings): String = when (chip.result) {
    ResultMode.SHOW_DIFF -> "Show diff"
    ResultMode.APPLY_NOW -> "Apply now"
    ResultMode.COPY -> "Copy"
}
