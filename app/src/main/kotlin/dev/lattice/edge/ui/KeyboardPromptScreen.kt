package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import dev.lattice.edge.ime.ContextPlacement
import dev.lattice.edge.ime.KeyboardPrompt
import dev.lattice.edge.ime.KeyboardSettings
import dev.lattice.edge.ime.PromptResultMode
import dev.lattice.edge.ime.PromptSettings
import dev.lattice.edge.ime.KeyboardSampling
import dev.lattice.edge.ui.components.CollapsibleCard
import dev.lattice.edge.ui.components.ControlButton
import dev.lattice.edge.ui.components.ControlStyle
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.InstrumentSlider
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The request the preview answers (mockup artboard 4). */
private const val PREVIEW_REQUEST = "write a reply saying yes to friday"

/** What the preview shows as the field's text when the prompt includes the field. */
private const val PREVIEW_FIELD = "(what is already in the box)"

/** The run shape [PromptSettings] applies to; mirrors [KeyboardPrompt.isPromptRun]. */
internal const val PROMPT_RUN_SCOPE =
    "Plain saved prompts only: no chip, macro, custom action, tone, length override or Translate."

/**
 * Settings > Keyboard > Prompt from the keyboard (mockup artboard 4).
 *
 * Every control edits a local draft. The preview is the real [KeyboardPrompt] output for the draft
 * (system prompt with the context block when asked, then the request and the fenced field text): no run,
 * no network, no log. Save writes the prompt through the store's atomic update; Reset puts the draft
 * back to the drawn defaults.
 */
@Composable
fun KeyboardPromptScreen(graph: AppGraph, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    KeyboardPromptScreen(
        settings = graph.settings.flow,
        onSave = { next ->
            scope.launch {
                graph.settings.updateKeyboardSettings { s -> s.copy(prompt = next.normalized()) }
                onClose()
            }
        },
        onClose = onClose,
    )
}

/**
 * The prompt editor behind a nullable settings flow. The editor is not composed until [settings]
 * emits a real stored value, so its draft never starts from [AppSettings] defaults.
 */
@Composable
internal fun KeyboardPromptScreen(
    settings: Flow<AppSettings?>,
    onSave: (PromptSettings) -> Unit,
    onClose: () -> Unit,
) {
    val loaded by settings.collectAsStateWithLifecycle(initialValue = null)
    val keyboard = loaded?.keyboardSettings
    if (keyboard == null) {
        KeyboardScreenLoading(
            title = "Prompt from the keyboard",
            subtitle = "Plain saved prompts only.",
            onClose = onClose,
        )
        return
    }
    PromptEditor(keyboard, onSave, onClose)
}

@Composable
private fun PromptEditor(
    keyboard: KeyboardSettings,
    onSave: (PromptSettings) -> Unit,
    onClose: () -> Unit,
) {
    val stored = keyboard.prompt
    var draft by remember { mutableStateOf(stored) }

    val previewSystem = KeyboardPrompt.system(draft.systemPrompt, previewContext(draft, keyboard), ContextPlacement.BEFORE_INSTRUCTION)
    val previewUser = PREVIEW_REQUEST + if (draft.includeField) "\n" + KeyboardPrompt.user(PREVIEW_FIELD) else ""

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = InstrumentSpacing.xl),
    ) {
        KeyboardScreenHeader("Prompt from the keyboard", "Plain saved prompts only.", onClose)
        Text(
            PROMPT_RUN_SCOPE,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = InstrumentSpacing.lg),
        )

        CollapsibleCard("System prompt", null, initiallyOpen = true) {
            OutlinedTextField(
                value = draft.systemPrompt,
                onValueChange = { draft = draft.copy(systemPrompt = it) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 3,
                label = { Text("System prompt") },
            )
        }

        GroupLabel("What it sees")
        CollapsibleCard("What it sees", if (draft.includeField) "Prompt + field" else "Prompt only", initiallyOpen = true) {
            PillSegments(
                options = listOf(false, true),
                selected = draft.includeField,
                label = { if (it) "Prompt + field" else "Prompt only" },
                onSelect = { draft = draft.copy(includeField = it) },
                modifier = Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            )
            ToggleRow(
                title = "Page on screen",
                detail = "On: adds up to ${keyboard.pageContextChars} chars read from the app behind the keyboard.",
                checked = draft.pageContext,
                onChange = { draft = draft.copy(pageContext = it) },
            )
            ToggleRow(
                title = "Open chat",
                detail = "On: adds up to ${keyboard.chatContextChars} chars of the chat you last had open.",
                checked = draft.chatContext,
                onChange = { draft = draft.copy(chatContext = it) },
            )
        }

        GroupLabel("Model")
        CollapsibleCard("Model", if (draft.useKeyboardDefaults) "Keyboard defaults" else "Prompt's own sampling", initiallyOpen = true) {
            ToggleRow(
                title = "Use the keyboard defaults",
                detail = "Gemma or GGUF · temperature %.2f · top-k %d · top-p %.2f".format(
                    keyboard.sampling.temperature, keyboard.sampling.topK, keyboard.sampling.topP,
                ),
                checked = draft.useKeyboardDefaults,
                onChange = { draft = draft.copy(useKeyboardDefaults = it) },
            )
        }
        CollapsibleCard("Sampling", samplingSummary(draft.sampling), initiallyOpen = true) {
            InstrumentSlider(
                label = "Temperature",
                value = draft.sampling.temperature.toFloat(),
                onValueChange = { v -> draft = draft.copy(sampling = draft.sampling.copy(temperature = v.toDouble().round2())) },
                valueRange = 0f..2f,
                steps = 19,
                valueText = { "%.2f".format(it) },
            )
            InstrumentSlider(
                label = "Top-k",
                value = draft.sampling.topK.toFloat(),
                onValueChange = { v -> draft = draft.copy(sampling = draft.sampling.copy(topK = v.roundToInt().coerceIn(1, 200))) },
                valueRange = 1f..200f,
                steps = 0,
                valueText = { it.roundToInt().toString() },
            )
            InstrumentSlider(
                label = "Top-p",
                value = draft.sampling.topP.toFloat(),
                onValueChange = { v -> draft = draft.copy(sampling = draft.sampling.copy(topP = v.toDouble().round2())) },
                valueRange = 0f..1f,
                steps = 19,
                valueText = { "%.2f".format(it) },
            )
            InstrumentSlider(
                label = "Max output",
                value = draft.sampling.maxOutputFloor.toFloat(),
                onValueChange = { v -> draft = draft.copy(sampling = draft.sampling.copy(maxOutputFloor = v.roundToInt().coerceIn(32, 2_048))) },
                valueRange = 32f..2_048f,
                steps = 0,
                valueText = { "${it.roundToInt()} tokens" },
            )
            ToggleRow(
                title = "Thinking",
                detail = "Off makes the prompt answer faster.",
                checked = draft.thinking,
                onChange = { draft = draft.copy(thinking = it) },
            )
        }

        GroupLabel("Result")
        CollapsibleCard("Result", resultSummary(draft.result), initiallyOpen = true) {
            PillSegments(
                options = PromptResultMode.entries,
                selected = draft.result,
                label = { when (it) { PromptResultMode.INSERT -> "Insert"; PromptResultMode.REPLACE -> "Replace"; PromptResultMode.PREVIEW -> "Preview" } },
                onSelect = { draft = draft.copy(result = it) },
                modifier = Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            )
        }

        GroupLabel("What the model gets")
        CollapsibleCard("Preview", "Read-only preview", initiallyOpen = true) {
            PreviewBlock(previewSystem)
            PreviewBlock(previewUser)
            Text(
                "The field's text is fenced, so the model edits it instead of answering it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
            )
        }

        Row(Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md)) {
            ControlButton(
                onClick = { draft = PromptSettings.DEFAULT },
                modifier = Modifier.weight(1f).padding(end = InstrumentSpacing.sm),
                style = ControlStyle.OUTLINED,
            ) { ink -> Text("Reset", color = ink) }
            ControlButton(
                onClick = {
                    val next = draft.normalized()
                    if (next == stored) onClose() else onSave(next)
                },
                modifier = Modifier.weight(1f),
                style = ControlStyle.FILLED,
            ) { ink -> Text("Save", color = ink) }
        }
    }
}

/** The context the prompt would read, as the preview shows it; null when it reads nothing. */
private fun previewContext(prompt: PromptSettings, keyboard: KeyboardSettings): String? = when {
    prompt.pageContext && prompt.chatContext ->
        "Page: up to ${keyboard.pageContextChars} chars from the app behind the keyboard.\n" +
            "Chat: up to ${keyboard.chatContextChars} chars of the chat you last had open."
    prompt.pageContext -> "Page: up to ${keyboard.pageContextChars} chars from the app behind the keyboard."
    prompt.chatContext -> "Chat: up to ${keyboard.chatContextChars} chars of the chat you last had open."
    else -> null
}

private fun samplingSummary(s: KeyboardSampling): String =
    "%.2f · %d · %.2f · %d tokens".format(s.temperature, s.topK, s.topP, s.maxOutputFloor)

private fun resultSummary(mode: PromptResultMode): String = when (mode) {
    PromptResultMode.INSERT -> "Insert"
    PromptResultMode.REPLACE -> "Replace"
    PromptResultMode.PREVIEW -> "Preview"
}

private fun Double.round2(): Double = (this * 100).roundToInt() / 100.0
