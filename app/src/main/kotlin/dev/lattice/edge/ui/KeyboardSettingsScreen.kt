package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.data.AppSettings
import dev.lattice.edge.ime.ChipScope
import dev.lattice.edge.ime.KeyboardEngine
import dev.lattice.edge.ime.KeyboardSampling
import dev.lattice.edge.ime.KeyboardSettings
import dev.lattice.edge.ui.components.CollapsibleCard
import dev.lattice.edge.ui.components.ControlButton
import dev.lattice.edge.ui.components.ControlStyle
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.InstrumentSlider
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Settings > Keyboard (mockup artboard 1).
 *
 * The screen saves as each control changes. Every control here is the keyboard's own: the keyboard
 * stops borrowing the open chat's sampling unless the user turns that switch on.
 */
@Composable
fun KeyboardSettingsScreen(
    graph: AppGraph,
    onClose: () -> Unit,
    onOpenChip: (String) -> Unit,
    onOpenTones: () -> Unit,
    onOpenPrompt: () -> Unit,
) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val keyboard = settings.keyboardSettings
    val scope = rememberCoroutineScope()
    // Every change goes through the store's own read-modify-write, so two quick edits (a slider drag
    // and a switch tap) cannot undo each other by writing back an older snapshot.
    val save: ((KeyboardSettings) -> KeyboardSettings) -> Unit = { transform ->
        scope.launch { graph.settings.updateKeyboardSettings(transform) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = InstrumentSpacing.xl),
    ) {
        KeyboardHeader(onClose)
        GroupLabel("Model for keyboard runs")
        CollapsibleCard("Engine", engineSummary(keyboard), initiallyOpen = true) {
            PillSegments(
                options = KeyboardEngine.entries,
                selected = keyboard.engine,
                label = { it.name.lowercase().replaceFirstChar { c -> c.uppercase() } },
                onSelect = { e -> save { cur -> cur.copy(engine = e) } },
                modifier = Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            )
            Text(
                "Auto tries Gemma, then GGUF. Nano is not offered in the keyboard.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
            )
            ToggleRow(
                title = "Use the open chat's settings",
                detail = "Off: the keyboard keeps its own values below. Today it borrows them from whatever chat is open.",
                checked = keyboard.useOpenChatSettings,
                onChange = { on -> save { cur -> cur.copy(useOpenChatSettings = on) } },
            )
            InstrumentSlider(
                label = "Temperature",
                value = keyboard.sampling.temperature.toFloat(),
                onValueChange = { v -> save { cur -> cur.copy(sampling = cur.sampling.copy(temperature = v.toDouble().round2())) } },
                valueRange = 0f..2f,
                steps = 19,
                valueText = { "%.2f".format(it) },
            )
            Text(
                "Low keeps rewrites close to your words.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InstrumentSlider(
                label = "Top-k",
                value = keyboard.sampling.topK.toFloat(),
                onValueChange = { v -> save { cur -> cur.copy(sampling = cur.sampling.copy(topK = v.roundToInt().coerceIn(1, 200))) } },
                valueRange = 1f..200f,
                steps = 0,
                valueText = { it.roundToInt().toString() },
            )
            InstrumentSlider(
                label = "Top-p",
                value = keyboard.sampling.topP.toFloat(),
                onValueChange = { v -> save { cur -> cur.copy(sampling = cur.sampling.copy(topP = v.toDouble().round2())) } },
                valueRange = 0f..1f,
                steps = 19,
                valueText = { "%.2f".format(it) },
            )
            InstrumentSlider(
                label = "Max output",
                value = keyboard.sampling.maxOutputMultiplier.toFloat(),
                onValueChange = { v -> save { cur -> cur.copy(sampling = cur.sampling.copy(maxOutputMultiplier = v.toDouble().round1())) } },
                valueRange = 0.5f..3f,
                steps = 24,
                valueText = { "%.1f × input, min %d tokens".format(it, keyboard.sampling.maxOutputFloor) },
            )
            ToggleRow(
                title = "Thinking",
                detail = "Off makes rewrites faster.",
                checked = keyboard.thinking,
                onChange = { on -> save { cur -> cur.copy(thinking = on) } },
            )
        }

        GroupLabel("Context the keyboard may read")
        CollapsibleCard("Context limits", contextSummary(keyboard), initiallyOpen = true) {
            InstrumentSlider(
                label = "Page context",
                value = keyboard.pageContextChars.toFloat(),
                onValueChange = { v -> save { cur -> cur.copy(pageContextChars = v.roundToInt().coerceIn(PAGE_MIN, PAGE_MAX)) } },
                valueRange = PAGE_MIN.toFloat()..PAGE_MAX.toFloat(),
                steps = 0,
                valueText = { "${it.roundToInt()} characters" },
            )
            Text(
                "How much of the page behind the keyboard a run may read. 1,200 as drawn.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            InstrumentSlider(
                label = "Chat context",
                value = keyboard.chatContextChars.toFloat(),
                onValueChange = { v -> save { cur -> cur.copy(chatContextChars = v.roundToInt().coerceIn(CHAT_MIN, CHAT_MAX)) } },
                valueRange = CHAT_MIN.toFloat()..CHAT_MAX.toFloat(),
                steps = 0,
                valueText = { "${it.roundToInt()} characters" },
            )
            Text(
                "How much of the open chat a run may read. 4,000 as drawn.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        GroupLabel("Refine chips")
        CollapsibleCard("Tighten", chipSummary(keyboard, "Tighten"), initiallyOpen = true) {
            ChipRows(keyboard, onOpenChip)
        }

        GroupLabel("More")
        CollapsibleCard("Tones and Translate", "10 tones · 7 languages", initiallyOpen = true) {
            Text(
                "Tones and Translate",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(vertical = InstrumentSpacing.xs),
            )
            ControlButton(onClick = onOpenTones, style = ControlStyle.TONAL) { ink ->
                Text("Open Tones and Translate", color = ink)
            }
        }
        CollapsibleCard("Prompt from the keyboard", "Plain saved prompts only (no chip, macro, tone or Translate)", initiallyOpen = true) {
            ControlButton(onClick = onOpenPrompt, style = ControlStyle.TONAL) { ink ->
                Text("Open Prompt from the keyboard", color = ink)
            }
        }
        CollapsibleCard("Apply results right away", "Off: results wait in the Diff view for Apply.", initiallyOpen = true) {
            ToggleRow(
                title = "Apply results right away",
                detail = "Off: results wait in the Diff view for Apply.",
                checked = keyboard.applyResultsRightAway,
                onChange = { on -> save { cur -> cur.copy(applyResultsRightAway = on) } },
            )
        }
        CollapsibleCard("Show what it's doing", "\"Reading page…\", \"Waiting for Gemma…\" before the first word.", initiallyOpen = true) {
            ToggleRow(
                title = "Show what it's doing",
                detail = "\"Reading page…\", \"Waiting for Gemma…\" before the first word.",
                checked = keyboard.showProgress,
                onChange = { on -> save { cur -> cur.copy(showProgress = on) } },
            )
        }
        Text(
            "Never-AI apps and password fields are set in Privacy, not here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
        )
    }
}

/** The header of the Keyboard root screen (mockup artboard 1). */
@Composable
private fun KeyboardHeader(onClose: () -> Unit) {
    KeyboardScreenHeader(
        title = "Keyboard",
        subtitle = "Choose what each chip sends to the model, and how the model answers when you use the keyboard.",
        onClose = onClose,
    )
}

/** The header every Keyboard screen shares: a back chevron, "Settings", the title and a one-line caption. */
@Composable
internal fun KeyboardScreenHeader(title: String, subtitle: String, onClose: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm)) {
            ControlButton(onClick = onClose, style = ControlStyle.OUTLINED) { ink ->
                Text("‹", color = ink)
            }
            Text("Settings", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        }
        Text(
            title,
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = InstrumentSpacing.sm),
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = InstrumentSpacing.xs),
        )
    }
}

/** Shown by a keyboard sub-screen while its stored settings load, so no draft starts from defaults. */
@Composable
internal fun KeyboardScreenLoading(title: String, subtitle: String, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(bottom = InstrumentSpacing.xl)) {
        KeyboardScreenHeader(title, subtitle, onClose)
        Text(
            "Loading keyboard settings…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = InstrumentSpacing.lg, vertical = InstrumentSpacing.md),
        )
    }
}

/** The chip rows with their subtitles, as drawn on artboard 1. */
@Composable
private fun ChipRows(keyboard: KeyboardSettings, onOpenChip: (String) -> Unit) {
    val names = listOf("Tighten", "Polish", "Deconstruct")
    Column(Modifier.fillMaxWidth()) {
        names.forEach { name ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                    Text(
                        chipSummary(keyboard, name),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ControlButton(onClick = { onOpenChip(name) }, style = ControlStyle.OUTLINED) { ink ->
                    Text("›", color = ink)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = InstrumentSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Macros (12) and custom", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Shared rules, edit each one",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** The subtitle of a chip row: what it reads, and its sampling. */
private fun chipSummary(keyboard: KeyboardSettings, name: String): String {
    val chip = keyboard.chip(name)
    val scope = if (chip.scope == ChipScope.WHOLE_FIELD) "Whole field" else "Field or selection"
    val context = when {
        chip.pageContext && chip.chatContext -> "page + chat context"
        chip.pageContext -> "page context"
        chip.chatContext -> "chat context"
        else -> "no context"
    }
    val temperature = if (name == "Deconstruct") 0.4 else 0.2
    return "$scope · $context · $temperature"
}

/** The context card's summary line: the two caps, as drawn. */
private fun contextSummary(keyboard: KeyboardSettings): String =
    "page ${keyboard.pageContextChars} chars \u00b7 chat ${keyboard.chatContextChars} chars"

/** The engine card's summary line. */
private fun engineSummary(keyboard: KeyboardSettings): String =
    when (keyboard.engine) {
        KeyboardEngine.AUTO -> "Auto"
        KeyboardEngine.GEMMA -> "Gemma"
        KeyboardEngine.GGUF -> "GGUF"
    }

/** The smallest page cap the slider offers. */
private const val PAGE_MIN = 200

/** The largest page cap the slider offers; the page read itself is cut at 8,000. */
private const val PAGE_MAX = 8_000

/** The smallest chat cap the slider offers. */
private const val CHAT_MIN = 200

/** The largest chat cap the slider offers; the chat read itself is cut at 8,000. */
private const val CHAT_MAX = 8_000

/** Rounds to two decimals, so a slider step does not drift the stored value. */
private fun Double.round2(): Double = (this * 100).roundToInt() / 100.0

/** Rounds to one decimal, so a slider step does not drift the stored value. */
private fun Double.round1(): Double = (this * 10).roundToInt() / 10.0
