package dev.lattice.edge.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lattice.edge.AppGraph
import dev.lattice.edge.dream.BackgroundEval
import dev.lattice.edge.ui.components.Panel
import dev.lattice.edge.ui.components.PillButton
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.launch

/** Status > Debug: what the background model did last, and the Nano vs Gemma measurement. */
@Composable
fun BackgroundModelPanel(graph: AppGraph) {
    val cs = MaterialTheme.colorScheme
    val status by graph.backgroundModel.status.collectAsStateWithLifecycle()
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    Panel(Modifier.padding(top = InstrumentSpacing.sm)) {
        Text("Background model", style = MaterialTheme.typography.titleSmall, color = cs.onSurface, modifier = Modifier.semantics { heading() })
        Text(
            "Summaries of older messages and memory suggestions run between turns on the chat model's own weights (a second conversation), or on Gemini Nano when that is not possible. $status",
            style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(vertical = InstrumentSpacing.xs),
        )
        PillButton(if (running) "Measuring…" else "Measure Nano vs LiteRT-LM (10 prompts)", onClick = {
            if (running) return@PillButton
            running = true
            graph.appScope.launch {
                try {
                    result = BackgroundEval(graph.app, graph.gemma, graph.backgroundModel).run { result = it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    result = "Measurement failed: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    // Always, also when the app scope cancels the run (Gemini audit finding 6).
                    running = false
                }
            }
        }, enabled = !running)
        PillButton(if (running) "Measuring…" else "Measure two models at once (LiteRT-LM + GGUF)", onClick = {
            if (running) return@PillButton
            running = true
            graph.appScope.launch {
                try {
                    result = dev.lattice.edge.dream.TwoModelEval(graph.app, graph.gemma, graph.gguf).run { result = it }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    result = "Measurement failed: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    running = false
                }
            }
        }, enabled = !running)
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, modifier = Modifier.padding(top = InstrumentSpacing.xs)) }
    }
}
