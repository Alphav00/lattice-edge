package dev.lattice.edge.ui
import dev.lattice.edge.ui.theme.ColdOccultSlider
import dev.lattice.edge.ui.theme.isColdOccult

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.dream.DreamEngineChoice
import dev.lattice.edge.dream.DreamMode
import dev.lattice.edge.dream.DreamRunLabel
import dev.lattice.edge.dream.DreamSchedule
import dev.lattice.edge.dream.DreamSettings
import dev.lattice.edge.dream.DreamWorker
import dev.lattice.edge.ui.components.GroupLabel
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.components.PillSegments
import dev.lattice.edge.ui.components.Readout
import dev.lattice.edge.ui.components.ToggleRow
import dev.lattice.edge.ui.components.wellColor
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

/** Settings > Learning (dreaming, slice 3b): plain rows with the existing Settings components. */
@Composable
fun LearningSection(graph: AppGraph) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by graph.settings.dreamFlow.collectAsStateWithLifecycle(initialValue = DreamSettings())
    val lastCompleted by graph.db.dreamRunDao().observeLastCompletedAt().collectAsStateWithLifecycle(initialValue = null)
    val recent by graph.db.dreamRunDao().observeRecent(1).collectAsStateWithLifecycle(initialValue = emptyList())
    fun save(v: DreamSettings) { scope.launch { graph.settings.setDreamSettings(v) } }
    val cs = MaterialTheme.colorScheme

    GroupLabel("Learning")
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (DreamSchedule.showDreamNow(s, lastCompleted, System.currentTimeMillis())) {
            Panel {
                Text("No dream for three nights or more", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
                Text("Android may have kept the nightly run from starting.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                PillButton("Dream now", { DreamWorker.dreamNow(ctx, s) }, filled = true)
            }
        }
        Panel {
            ToggleRow(
                "Learn while chatting",
                "After each reply, the background model on this phone suggests facts to remember. Nothing is saved until you tap Keep in Memory > Suggestions.",
                s.learnWhileChatting, { save(s.copy(learnWhileChatting = it)) },
            )
        }
        Panel {
            Text("Dreaming", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Text(
                "Looks over recent chats and notes, proposes emoji meanings and wiki pages for you to review, and tidies duplicate scratch notes (undo stays possible).",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            PillSegments(
                DreamMode.entries, s.mode,
                { when (it) { DreamMode.OFF -> "Off"; DreamMode.NIGHTLY -> "Nightly"; DreamMode.MANUAL -> "Manual" } },
                { save(s.copy(mode = it)) }, Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            ToggleRow("Only while charging", "Nightly runs wait for the charger.", s.requireCharging, { save(s.copy(requireCharging = it)) })
            ToggleRow("Only while idle", "Nightly runs wait until the phone is not in use.", s.requireIdle, { save(s.copy(requireIdle = it)) })
            Spacer(Modifier.height(10.dp))
            Readout("Last run", recent.firstOrNull()?.let { r -> fmt(r.startedAt) + " · " + DreamRunLabel.describe(r.outcome, r.errorText, ended = r.endedAt != null) } ?: "never")
            Readout("Last completed", lastCompleted?.let(::fmt) ?: "never")
            Spacer(Modifier.height(8.dp))
            PillButton("Dream now", { DreamWorker.dreamNow(ctx, s) }, enabled = s.mode != DreamMode.OFF)
        }
        Panel {
            Text("Dream engine", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Spacer(Modifier.height(8.dp))
            PillSegments(
                DreamEngineChoice.entries, s.engine,
                { if (it == DreamEngineChoice.ON_DEVICE) "On-device" else "Open WebUI" },
                { save(s.copy(engine = it)) }, Modifier.fillMaxWidth(),
            )
            Text(
                if (s.engine == DreamEngineChoice.ON_DEVICE) {
                    "Gemma on this phone. Skipped when another on-device model is active. A chat message stops a dream at once."
                } else {
                    "Runs only on Wi-Fi or another unmetered network. Private notes, Private-mode chats, on-device-only replies and local-only memories are never sent."
                },
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            ToggleRow("Allow dreaming on Open WebUI", "Off: an Open WebUI pick never runs.", s.allowOpenWebUi, { save(s.copy(allowOpenWebUi = it)) })
        }
        Panel {
            Text("Limits", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            IntSlider("Proposals per run", s.maxProposals, 1, 50) { save(s.copy(maxProposals = it)) }
            IntSlider("Passes per run", s.maxPasses, 1, 20) { save(s.copy(maxPasses = it)) }
            IntSlider("Minutes per run", s.maxMinutes, 1, 60) { save(s.copy(maxMinutes = it)) }
            IntSlider("Keep the journal (days)", s.journalDays, DreamSettings.MIN_JOURNAL_DAYS, DreamSettings.MAX_JOURNAL_DAYS) { save(s.copy(journalDays = it)) }
        }
        Panel {
            var prompt by remember(s.prompt) { mutableStateOf(s.effectivePrompt) }
            Text("Dream prompt", style = MaterialTheme.typography.titleSmall, color = cs.onSurface)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                prompt, { prompt = it.take(DreamSettings.MAX_PROMPT_CHARS) }, Modifier.fillMaxWidth(),
                minLines = 3, maxLines = 8, shape = MaterialTheme.shapes.medium,
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = wellColor(), focusedContainerColor = wellColor()),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep the line format, or replies are discarded.", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.weight(1f))
                TextButton(onClick = { prompt = DreamSettings.DEFAULT_PROMPT; save(s.copy(prompt = "")) }) { Text("Reset") }
                TextButton(onClick = { save(s.copy(prompt = if (prompt.trim() == DreamSettings.DEFAULT_PROMPT) "" else prompt)) }) { Text("Save") }
            }
        }
    }
}

@Composable
private fun IntSlider(label: String, value: Int, min: Int, max: Int, onDone: (Int) -> Unit) {
    var v by remember(value) { mutableStateOf(value.toFloat()) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        Text("${v.roundToInt()}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
    if (isColdOccult()) {
        ColdOccultSlider(
            value = v, onValueChange = { v = it }, valueRange = min.toFloat()..max.toFloat(),
            onValueChangeFinished = { onDone(v.roundToInt().coerceIn(min, max)) },
        )
    } else {
        Slider(
            value = v, onValueChange = { v = it }, valueRange = min.toFloat()..max.toFloat(),
            onValueChangeFinished = { onDone(v.roundToInt().coerceIn(min, max)) },
        )
    }
}

private fun fmt(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))
