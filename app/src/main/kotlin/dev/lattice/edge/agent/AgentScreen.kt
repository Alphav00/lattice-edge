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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.tools.ToolRunner
import dev.lattice.edge.ui.theme.InstrumentSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything the screen needs from the app, given by [dev.lattice.edge.AppGraph.agentDeps]. */
class AgentDeps(
    val context: Context,
    val engine: ChatEngine,
    val runner: ToolRunner,
    val templates: TemplateStore,
    val embedder: AicoreEmbedder = AicoreEmbedder(),
)

/**
 * The one agent screen (docs/AGENT_UI.md). Three tasks, one text field, one run button, and a step
 * list that shows what the chain did. A failure shows its own sentence and never a made-up answer.
 *
 * Nothing typed here is stored. A picked file is held in memory for the session only, and the save
 * step still asks for the user's yes through [ToolRunner] before it writes.
 */
@Composable
fun AgentScreen(deps: AgentDeps, onBack: () -> Unit) {
    var task by remember { mutableStateOf(AgentTask.SUMMARY) }
    var input by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<PickedText?>(null) }
    var running by remember { mutableStateOf(false) }
    var reply by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<String?>(null) }
    val steps = remember { mutableStateListOf<String>() }
    val scope = rememberCoroutineScope()
    // The running job, so Back and Clear stop it instead of leaving a model working for a screen
    // nobody is looking at.
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Turns kept across runs so a follow-up question sees the earlier answer. In memory only.
    val history = remember { mutableStateListOf<ChatMsg>() }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            // Reading and (for a PDF) inflating the content streams happen off the main thread.
            val read = withContext(Dispatchers.IO) { AgentFiles.readPicked(deps.context, uri) }
            when (read) {
                is ReadResult.Ok -> {
                    picked = read.picked
                    failure = null
                    steps.clear()
                    steps += "picked ${read.picked.name} (${read.picked.text.length} characters)"
                }
                is ReadResult.Refused -> {
                    // The old file must not stay behind a refusal: Run would silently summarise it.
                    picked = null
                    failure = read.reason
                }
            }
        }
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
                TextButton(onClick = { job?.cancel(); onBack() }) { Text("Back") }
                Text("Agent", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                TextButton(onClick = { job?.cancel(); steps.clear(); reply = ""; failure = null; running = false; picked = null; input = "" }) {
                    Text("Clear")
                }
            }

            for (option in AgentTask.entries) {
                TaskRow(
                    title = option.title,
                    selected = option == task,
                    enabled = !running,
                    onPick = {
                        task = option
                        steps.clear()
                        reply = ""
                        failure = null
                    },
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
                        onValueChange = { input = it },
                        label = { Text("Question about it (optional)") },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !running,
                    )
                }

                AgentTask.NOTES -> OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Your question") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !running,
                )

                AgentTask.DRAFT -> OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("What the note is about") },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !running,
                )
            }

            Button(
                onClick = {
                    val chain = AgentTasks.chain(task)
                    val compiled = ChainCompiler.compile(chain, deps.templates, AgentTasks.tools)
                    steps.clear()
                    reply = ""
                    failure = null
                    running = true
                    job = scope.launch {
                        try {
                            val retriever = if (task == AgentTask.SUMMARY) {
                                val source = picked
                                if (source == null) {
                                    failure = "Pick a file first."
                                    return@launch
                                }
                                steps += "reading ${source.name}"
                                val r = Retriever(deps.embedder)
                                val indexed = withContext(Dispatchers.IO) {
                                    r.indexDocuments(
                                        listOf(Document(id = "picked", name = source.name, text = source.text)),
                                    )
                                }
                                if (indexed == 0) {
                                    failure = "This phone has no embedding model, so the file cannot be searched. Nothing was sent."
                                    return@launch
                                }
                                steps += "indexed $indexed passages"
                                r
                            } else {
                                null
                            }
                            val questionText = when (task) {
                                AgentTask.SUMMARY -> input.ifBlank { "Summarise this document." }
                                AgentTask.NOTES -> input
                                AgentTask.DRAFT -> input
                            }
                            val start = when (task) {
                                AgentTask.SUMMARY -> mapOf("question" to questionText)
                                AgentTask.NOTES -> mapOf("question" to questionText)
                                AgentTask.DRAFT -> mapOf("topic" to questionText)
                            }
                            if (task != AgentTask.SUMMARY && input.isBlank()) {
                                failure = "Type the words the step needs first."
                                return@launch
                            }
                            val loop = AgentLoop(
                                engine = deps.engine,
                                tools = AgentTasks.tools,
                                runner = deps.runner,
                                retriever = retriever,
                            )
                            loop.run(compiled, deps.templates, start, conversation = history.toList()).collect { event ->
                                when (event) {
                                    is AgentEvent.StepStarted -> steps += "${event.step} (${event.kind}) started"
                                    is AgentEvent.Retrieved -> steps += "${event.step}: ${event.count} passages"
                                    is AgentEvent.ToolAsked -> steps += "${event.step}: asks the user for ${event.name}"
                                    is AgentEvent.ToolRan -> steps += "${event.step}: ${event.name} says ${event.output.take(120)}"
                                    is AgentEvent.ToolRefused -> steps += "${event.step}: ${event.name} refused: ${event.output.take(120)}"
                                    is AgentEvent.Token -> reply += event.text
                                    is AgentEvent.Failed -> {
                                        reply = ""
                                        failure = event.message
                                        steps += "${event.step}: stopped"
                                    }
                                    AgentEvent.Done -> {
                                        steps += "done"
                                        history += ChatMsg(Role.USER, questionText)
                                        if (reply.isNotBlank()) history += ChatMsg(Role.ASSISTANT, reply)
                                    }
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure = e.message ?: e.javaClass.simpleName
                        } finally {
                            running = false
                        }
                    }
                },
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (running) "Working" else "Run")
            }

            if (running) CircularProgressIndicator()

            failure?.let {
                Text("! $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyLarge)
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
