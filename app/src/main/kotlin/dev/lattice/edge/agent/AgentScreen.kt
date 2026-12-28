package dev.lattice.edge.agent

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.tools.ToolRunner
import dev.lattice.edge.ui.theme.InstrumentSpacing

/** Everything the screen needs from the app, given by [dev.lattice.edge.AppGraph.agentDeps]. */
class AgentDeps(
    val context: Context,
    val engine: ChatEngine,
    val runner: ToolRunner,
    val templates: TemplateStore,
    val embedder: AicoreEmbedder = AicoreEmbedder(),
    val broker: dev.lattice.edge.tools.ConfirmationBroker? = null,
)

@Composable
fun AgentScreen(vm: AgentViewModel, onBack: () -> Unit) {
    val task by vm.task.collectAsState()
    val input by vm.input.collectAsState()
    val picked by vm.picked.collectAsState()
    val running by vm.running.collectAsState()
    val reply by vm.reply.collectAsState()
    val failure by vm.failure.collectAsState()
    val steps by vm.steps.collectAsState()
    val pendingApproval by vm.pendingApproval.collectAsState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pick(uri)
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(InstrumentSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(InstrumentSpacing.md),
        ) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { vm.cancel(); onBack() }) { Text("Back") }
                Text("Agent", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                if (running) {
                    TextButton(onClick = { vm.cancel() }) { Text("Stop") }
                } else {
                    TextButton(onClick = { vm.clear() }) { Text("Clear") }
                }
            }

            for (option in AgentTask.entries) {
                TaskRow(
                    title = option.title,
                    selected = option == task,
                    enabled = !running,
                    onPick = { vm.selectTask(option) },
                )
            }

            when (task) {
                AgentTask.SUMMARY -> {
                    Text(
                        picked?.let { "Source: ${it.name}" } ?: "Sources: none picked",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = { picker.launch(arrayOf("text/plain", "text/markdown", "application/pdf")) }, enabled = !running) {
                        Text("Pick a file")
                    }
                    OutlinedTextField(
                        value = input,
                        onValueChange = { vm.setInput(it) },
                        label = { Text("Question about it (optional)") },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !running,
                    )
                }

                AgentTask.NOTES -> OutlinedTextField(
                    value = input,
                    onValueChange = { vm.setInput(it) },
                    label = { Text("Your question") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !running,
                )

                AgentTask.DRAFT -> OutlinedTextField(
                    value = input,
                    onValueChange = { vm.setInput(it) },
                    label = { Text("What the note is about") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !running,
                )
            }

            Button(
                onClick = { vm.run() },
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (running) "Working" else "Run")
            }

            if (running) CircularProgressIndicator()

            failure?.let {
                Text("! $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
            }

            pendingApproval?.let {
                Text(
                    if (it.superseded) "No longer waiting for a tap: ${it.tool}" else "Waiting for your tap: ${it.tool}",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }

            if (reply.isNotBlank()) {
                Text("Reply", style = MaterialTheme.typography.titleMedium)
                Text(reply, style = MaterialTheme.typography.bodyLarge)
            }

            if (steps.isNotEmpty()) {
                Text("Steps", style = MaterialTheme.typography.titleMedium)
                steps.forEach { Text("- $it", style = MaterialTheme.typography.bodySmall) }
            }

            Text(
                "The model, the tools and the file stay on this phone. A save asks you first.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun TaskRow(title: String, selected: Boolean, enabled: Boolean, onPick: () -> Unit) {
    Button(onClick = onPick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(if (selected) "► $title" else title)
    }
}