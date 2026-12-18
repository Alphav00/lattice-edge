package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.GemmaEngine
import dev.lattice.edge.ui.components.PillSegments

/** One line for a panel or pill: the values that are set, or "engine defaults". */
fun GenerationOptions.summary(): String = buildList {
    temperature?.let { add("temp $it") }
    topP?.let { add("top_p $it") }
    topK?.let { add("top_k $it") }
    maxTokens?.let { add("max $it") }
    repeatPenalty?.let { add("repeat $it") }
    seed?.let { add("seed $it") }
    if (stop.isNotEmpty()) add("stop ×${stop.size}")
    thinking?.let { add(if (it) "thinking on" else "thinking off") }
}.joinToString(" · ").ifEmpty { "engine defaults" }

/** Which engine applies which setting; shown under the fields so nothing is silently ignored. */
const val GENERATION_SUPPORT_NOTE =
    "Thinking off: Open WebUI sends think=false (Ollama) or reasoning_effort=none, LiteRT-LM turns it off, " +
        "GGUF hides <think> blocks, Nano has no thinking mode. " +
        "Open WebUI: all (top_k and repeat penalty only for Ollama models). " +
        "GGUF: all. LiteRT-LM: temperature, top_p, top_k, max tokens, seed. " +
        "LiteRT-LM on NPU uses the model's built-in sampling. " +
        "Nano: temperature, top_k, max tokens, seed. Other values are not available on that engine."

/**
 * Edits [initial]. A blank field means "not set": the chat falls back to the Settings default,
 * and Settings falls back to the engine's own default. Reset clears every field.
 */
@Composable
fun GenerationOptionsDialog(
    title: String,
    initial: GenerationOptions,
    onDismiss: () -> Unit,
    onSave: (GenerationOptions) -> Unit,
    /** Shown as the placeholder of each blank field (the value that applies when it stays blank). */
    inherited: GenerationOptions = GenerationOptions(),
) {
    val r = GenerationOptions.RANGES
    var temperature by remember { mutableStateOf(initial.temperature?.toString().orEmpty()) }
    var topP by remember { mutableStateOf(initial.topP?.toString().orEmpty()) }
    var topK by remember { mutableStateOf(initial.topK?.toString().orEmpty()) }
    var maxTokens by remember { mutableStateOf(initial.maxTokens?.toString().orEmpty()) }
    var repeat by remember { mutableStateOf(initial.repeatPenalty?.toString().orEmpty()) }
    var seed by remember { mutableStateOf(initial.seed?.toString().orEmpty()) }
    var stop by remember { mutableStateOf(initial.stop.joinToString("\n")) }
    var thinking by remember { mutableStateOf(initial.thinking) }

    fun build() = GenerationOptions(
        temperature = temperature.trim().toDoubleOrNull(),
        topP = topP.trim().toDoubleOrNull(),
        topK = topK.trim().toIntOrNull(),
        maxTokens = maxTokens.trim().toIntOrNull(),
        repeatPenalty = repeat.trim().toDoubleOrNull(),
        seed = seed.trim().toIntOrNull(),
        stop = stop.lines().filter { it.isNotEmpty() },
        thinking = thinking,
    ).clamped()

    AlertDialog(
        shape = RectangleShape,
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Temperature ${r.temperature.start}–${r.temperature.endInclusive}", temperature, inherited.temperature, Modifier.weight(1f)) { temperature = it }
                    NumberField("top_p 0–1", topP, inherited.topP, Modifier.weight(1f)) { topP = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("top_k ${r.topK.first}–${r.topK.last}", topK, inherited.topK, Modifier.weight(1f), integer = true) { topK = it }
                    NumberField("Max tokens", maxTokens, inherited.maxTokens, Modifier.weight(1f), integer = true) { maxTokens = it }
                }
                localMaxTokensNote(maxTokens.trim().toIntOrNull() ?: inherited.maxTokens)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumberField("Repeat penalty 1–2", repeat, inherited.repeatPenalty, Modifier.weight(1f)) { repeat = it }
                    NumberField("Seed", seed, inherited.seed, Modifier.weight(1f), integer = true) { seed = it }
                }
                Text("Thinking", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PillSegments(
                    options = listOf<Boolean?>(null, true, false),
                    selected = thinking,
                    label = { when (it) { null -> "Default"; true -> "On"; false -> "Off" } },
                    onSelect = { thinking = it },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    stop, { stop = it },
                    label = { Text("Stop sequences (one per line, max ${GenerationOptions.MAX_STOP})") },
                    minLines = 2, maxLines = 4, shape = RectangleShape, modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Blank = default. $GENERATION_SUPPORT_NOTE",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(build()) }) { Text("Save") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onSave(GenerationOptions()) }) { Text("Reset to defaults") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    inherited: Number?,
    modifier: Modifier,
    integer: Boolean = false,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { v -> if (v.all { it.isDigit() || (!integer && it == '.') }) onChange(v) },
        label = { Text(label, maxLines = 1) },
        placeholder = { Text(inherited?.toString() ?: "default") },
        singleLine = true,
        shape = RectangleShape,
        keyboardOptions = KeyboardOptions(keyboardType = if (integer) KeyboardType.Number else KeyboardType.Decimal),
        modifier = modifier,
    )
}

/**
 * Shown under Max tokens when the value is larger than an on-device engine will use (PR 249 m3): Gemma and
 * GGUF keep the reply to half of their window, so the rest of the window is left for the prompt.
 */
internal fun localMaxTokensNote(maxTokens: Int?): String? {
    val localCap = GemmaEngine.MAX_NUM_TOKENS / 2
    if (maxTokens == null || maxTokens <= localCap) return null
    return "On-device engines use at most $localCap of these (half their window); Open WebUI is sent all $maxTokens."
}
