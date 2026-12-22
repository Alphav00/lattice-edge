package dev.lattice.edge.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import dev.lattice.edge.ime.DEFAULT_LANGUAGES
import dev.lattice.edge.ime.KeyboardSettings
import dev.lattice.edge.ime.Tone
import dev.lattice.edge.ui.components.CollapsibleCard
import dev.lattice.edge.ui.components.ControlButton
import dev.lattice.edge.ui.components.ControlStyle
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.launch

/**
 * Settings > Keyboard > Tones and Translate (mockup artboard 3).
 *
 * Each change goes through the store's atomic update. A tone row's switch sets whether the tone is
 * shown; its line is what the tone sends. Neutral adds nothing, so its line stays empty unless typed.
 * "Add a tone" is not drawn: [KeyboardSettings] has no user-added tones yet.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
fun KeyboardTonesScreen(graph: AppGraph, onClose: () -> Unit) {
    val settings by graph.settings.flow.collectAsStateWithLifecycle(initialValue = AppSettings())
    val keyboard = settings.keyboardSettings
    val scope = rememberCoroutineScope()
    val save: ((KeyboardSettings) -> KeyboardSettings) -> Unit = { transform ->
        scope.launch { graph.settings.updateKeyboardSettings(transform) }
    }
    var newLanguage by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(bottom = InstrumentSpacing.xl),
    ) {
        KeyboardScreenHeader("Tones and Translate", "10 tones · ${keyboard.languages.size} languages", onClose)

        GroupLabel("Tones")
        Tone.entries.forEach { tone ->
            val name = tone.label()
            val line = keyboard.toneLines[tone.name] ?: tone.fragment.orEmpty()
            CollapsibleCard(name, if (tone.name in keyboard.hiddenTones) "Hidden" else (tone.fragment ?: "Adds nothing"), initiallyOpen = false) {
                ToggleRow(
                    title = "Show $name",
                    detail = "Off hides the tone in the keyboard; its line is kept.",
                    checked = tone.name !in keyboard.hiddenTones,
                    onChange = { visible ->
                        save { s ->
                            s.copy(hiddenTones = if (visible) s.hiddenTones - tone.name else s.hiddenTones + tone.name)
                        }
                    },
                )
                OutlinedTextField(
                    value = line,
                    onValueChange = { text -> save { s -> s.copy(toneLines = s.toneLines + (tone.name to text)) } },
                    modifier = Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm),
                    singleLine = true,
                    label = { Text("Tone line") },
                )
                if (tone.fragment == null) {
                    Text(
                        "Neutral adds nothing: an empty line sends no tone instruction.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = InstrumentSpacing.xs),
                    )
                }
            }
        }

        GroupLabel("Translate")
        CollapsibleCard("Instruction", "Translate the text into {language}.", initiallyOpen = true) {
            OutlinedTextField(
                value = keyboard.translateInstruction,
                onValueChange = { text -> save { s -> s.copy(translateInstruction = text) } },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                label = { Text("Translate instruction") },
            )
            Text(
                "Use {language} where the chosen language goes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
            )
        }
        CollapsibleCard("Languages", keyboard.languages.joinToString(", "), initiallyOpen = true) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(InstrumentSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.xs),
            ) {
                offeredLanguages(keyboard).forEach { language ->
                    val checked = language in keyboard.languages
                    ControlButton(
                        onClick = {
                            save { s ->
                                s.copy(languages = if (checked) s.languages - language else s.languages + language)
                            }
                        },
                        style = if (checked) ControlStyle.TONAL else ControlStyle.OUTLINED,
                        selected = checked,
                    ) { ink -> Text(if (checked) "✓ $language" else language, color = ink) }
                }
            }
            OutlinedTextField(
                value = newLanguage,
                onValueChange = { newLanguage = it },
                modifier = Modifier.fillMaxWidth().padding(top = InstrumentSpacing.sm),
                singleLine = true,
                label = { Text("Add language") },
            )
            ControlButton(
                onClick = {
                    val name = newLanguage.trim()
                    if (name.isNotEmpty()) {
                        save { s ->
                            if (s.languages.any { it.equals(name, ignoreCase = true) }) s
                            else s.copy(languages = s.languages + name)
                        }
                        newLanguage = ""
                    }
                },
                modifier = Modifier.padding(top = InstrumentSpacing.sm),
                style = ControlStyle.OUTLINED,
                enabled = newLanguage.isNotBlank(),
            ) { ink -> Text("Add", color = ink) }
        }
        CollapsibleCard("Include page and chat context", if (keyboard.translateIncludeContext) "On" else "Off for Translate", initiallyOpen = true) {
            ToggleRow(
                title = "Include page and chat context",
                detail = "Off for Translate. On: adds up to ${keyboard.pageContextChars} chars of the page and ${keyboard.chatContextChars} chars of the open chat.",
                checked = keyboard.translateIncludeContext,
                onChange = { on -> save { s -> s.copy(translateIncludeContext = on) } },
            )
        }
    }
}

/** The languages the Translate card offers: the built-in seven plus any the user added. */
private fun offeredLanguages(keyboard: KeyboardSettings): List<String> =
    (DEFAULT_LANGUAGES + keyboard.languages).distinct()

/** "CASUAL" -> "Casual". */
private fun Tone.label(): String = name.lowercase().replaceFirstChar { it.uppercase() }
