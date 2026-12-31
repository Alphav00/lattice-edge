package dev.lattice.edge.agent

import android.net.Uri
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The state of the agent screen, kept outside the Composable so it survives recomposition and
 * rotation. Plain Kotlin: no AndroidX dependency is added for it.
 */
class AgentViewModel(
    val deps: AgentDeps,
    private val scope: CoroutineScope,
    val sessionId: String = "default",
) {
    private val _task = MutableStateFlow(AgentTask.SUMMARY)
    val task: StateFlow<AgentTask> = _task.asStateFlow()

    private val _input = MutableStateFlow("")
    val input: StateFlow<String> = _input.asStateFlow()

    private val _picked = MutableStateFlow<PickedText?>(null)
    val picked: StateFlow<PickedText?> = _picked.asStateFlow()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _reply = MutableStateFlow("")
    val reply: StateFlow<String> = _reply.asStateFlow()

    private val _failure = MutableStateFlow<String?>(null)
    val failure: StateFlow<String?> = _failure.asStateFlow()

    private val _pendingApproval = MutableStateFlow<PendingApproval?>(null)
    val pendingApproval: StateFlow<PendingApproval?> = _pendingApproval.asStateFlow()

    private val _steps = MutableStateFlow<List<String>>(emptyList())
    val steps: StateFlow<List<String>> = _steps.asStateFlow()

    private val _history = MutableStateFlow<List<ChatMsg>>(emptyList())
    val history: StateFlow<List<ChatMsg>> = _history.asStateFlow()

    private var job: Job? = null

    private fun supersedePending() {
        val pending = _pendingApproval.value
        if (pending != null && !pending.superseded) {
            deps.broker?.supersede(pending.requestId, sessionId)
        }
        _pendingApproval.value = null
    }

    fun selectTask(t: AgentTask) {
        supersedePending()
        _task.value = t
        _input.value = ""
        _picked.value = null
        _steps.value = emptyList()
        _reply.value = ""
        _failure.value = null
        _history.value = emptyList()
    }

    fun setInput(s: String) {
        _input.value = s
    }

    fun pick(uri: Uri) {
        scope.launch {
            val read = withContext(Dispatchers.IO) { AgentFiles.readPicked(deps.context, uri) }
            when (read) {
                is ReadResult.Ok -> {
                    _picked.value = read.picked
                    _failure.value = null
                    _steps.value = emptyList()
                    _steps.value = listOf("picked ${read.picked.name} (${read.picked.text.length} characters)" + if (read.picked.truncated) " (truncated)" else "")
                }
                is ReadResult.Refused -> {
                    _picked.value = null
                    _failure.value = read.reason
                }
            }
        }
    }

    fun clear() {
        supersedePending()
        job?.cancel()
        job = null
        _steps.value = emptyList()
        _reply.value = ""
        _failure.value = null
        _running.value = false
        _picked.value = null
        _input.value = ""
        _history.value = emptyList()
    }

    fun cancel() {
        supersedePending()
        job?.cancel()
    }

    fun approvePending() {
        val pending = _pendingApproval.value ?: return
        if (pending.superseded) return
        val rid = pending.requestId
        val broker = deps.broker
        if (broker != null && rid != null) {
            val stillQueued = broker.queuedRequests.value.any { it.id == rid }
            if (!stillQueued) {
                _pendingApproval.value = null
                _steps.value = _steps.value.filterNot { it.startsWith("Waiting for your approval") } +
                    "No longer waiting for a tap: ${pending.tool}"
                return
            }
            broker.answer(rid, allow = true)
        }
        _pendingApproval.value = null
        _steps.value = _steps.value.filterNot { it.startsWith("Waiting for your approval") } + "Allowed ${pending.tool}"
        val args = pending.argumentsJson
        if (args.isBlank() || _running.value) return
        _running.value = true
        job = scope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    deps.runner.runOnDevice(pending.tool, args)
                }
                val lower = output.lowercase()
                val stillPending = output.trimStart().startsWith("PENDING_APPROVAL", ignoreCase = true)
                val refusedOrFailed = stillPending ||
                    "not done" in lower || "did not approve" in lower ||
                    "was not saved" in lower || "not saved" in lower || "blocked:" in lower ||
                    lower.contains(" failed") || lower.contains("denied") || lower.contains("refused") ||
                    output.trimStart().startsWith("REFUSED (", ignoreCase = true)
                if (refusedOrFailed) {
                    _failure.value = if (stillPending) {
                        "Approval expired or was superseded before ${pending.tool} could run."
                    } else {
                        output.ifBlank { "Tool ${pending.tool} failed." }
                    }
                    _steps.value = _steps.value + "Declined ${pending.tool}: ${output.take(120)}"
                } else {
                    _steps.value = _steps.value + "Finished ${pending.tool}: ${output.take(120)}"
                    _steps.value = _steps.value + "done"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _failure.value = e.message?.ifBlank { null } ?: "Tool ${pending.tool} failed."
                _steps.value = _steps.value + "${pending.step}: stopped"
            } finally {
                _running.value = false
            }
        }
    }

    fun denyPending() {
        val pending = _pendingApproval.value ?: return
        if (pending.superseded) return
        pending.requestId?.let { deps.broker?.answer(it, allow = false) }
        _pendingApproval.value = null
        _steps.value = _steps.value.filterNot { it.startsWith("Waiting for your approval") } + "Denied ${pending.tool}"
    }

    fun run() {
        if (_running.value) return
        val task = _task.value
        val chain = AgentTasks.chain(task)
        val compiled = ChainCompiler.compile(chain, deps.templates, AgentTasks.tools)
        _steps.value = emptyList()
        _reply.value = ""
        _failure.value = null
        _pendingApproval.value = null
        _running.value = true
        job = scope.launch {
            try {
                val retriever = if (task == AgentTask.SUMMARY) {
                    val source = _picked.value
                    if (source == null) {
                        _failure.value = "Pick a file first."
                        return@launch
                    }
                    _steps.value = _steps.value + "reading ${source.name}"
                    val r = Retriever(deps.embedder, allowBm25Fallback = true)
                    val indexed = withContext(Dispatchers.IO) {
                        r.indexDocuments(listOf(Document(id = "picked", name = source.name, text = source.text)))
                    }
                    if (indexed == 0) {
                        _failure.value = "This phone has no embedding model, so the file cannot be searched. Nothing was sent."
                        return@launch
                    }
                    val modeSuffix = if (r.usedBm25Fallback) " (BM25 fallback: lexical; no embedding model)" else ""
                    val truncSuffix = if (r.truncated) " (truncated)" else ""
                    _steps.value = _steps.value + "indexed $indexed passages$modeSuffix$truncSuffix"
                    r
                } else {
                    null
                }
                val questionText = when (task) {
                    AgentTask.SUMMARY -> _input.value.ifBlank { "Summarise this document." }
                    AgentTask.NOTES -> _input.value
                    AgentTask.DRAFT -> _input.value
                }
                val start = when (task) {
                    AgentTask.SUMMARY -> mapOf("question" to questionText)
                    AgentTask.NOTES -> mapOf("question" to questionText)
                    AgentTask.DRAFT -> mapOf("topic" to questionText)
                }
                if (task != AgentTask.SUMMARY && _input.value.isBlank()) {
                    _failure.value = "Type the words the step needs first."
                    return@launch
                }
                val loop = AgentLoop(
                    engine = deps.engine,
                    tools = AgentTasks.tools,
                    runner = deps.runner,
                    retriever = retriever,
                )
                loop.run(compiled, deps.templates, start, conversation = _history.value.toList()).collect { event ->
                    when (event) {
                        is AgentEvent.StepStarted -> _steps.value = _steps.value + "Starting ${event.step}"
                        is AgentEvent.Retrieved -> _steps.value = _steps.value + "Found ${event.count} matching passages"
                        is AgentEvent.ToolAsked -> _steps.value = _steps.value + "Requesting approval for ${event.name}"
                        is AgentEvent.ToolRan -> _steps.value = _steps.value + "Finished ${event.name}: ${event.output.take(120)}"
                        is AgentEvent.ToolRefused -> _steps.value = _steps.value + "Declined ${event.name}: ${event.output.take(120)}"
                        is AgentEvent.PendingApproval -> {
                            _pendingApproval.value = PendingApproval(
                                step = event.step,
                                tool = event.name,
                                requestId = event.requestId,
                                argumentsJson = event.arguments,
                                superseded = false,
                            )
                            _steps.value = _steps.value + "Waiting for your approval to save (${event.name})"
                        }
                        is AgentEvent.Token -> _reply.value = _reply.value + event.text
                        is AgentEvent.Failed -> {
                            val hadPartial = _reply.value.isNotEmpty()
                            _failure.value = event.message.ifBlank { "Something went wrong. Try again." }
                            val suffix = if (hadPartial) " (partial output preserved)" else ""
                            _steps.value = _steps.value + "${event.step}: stopped$suffix"
                        }
                        AgentEvent.Done -> {
                            _steps.value = _steps.value + "done"
                            _history.value = _history.value + ChatMsg(Role.USER, questionText)
                            val r = _reply.value
                            if (r.isNotBlank()) _history.value = _history.value + ChatMsg(Role.ASSISTANT, r)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _failure.value = e.message?.ifBlank { null } ?: "Something went wrong. Try again."
            } finally {
                _running.value = false
            }
        }
    }
}

data class PendingApproval(
    val step: String,
    val tool: String,
    val requestId: Long?,
    val argumentsJson: String = "",
    val superseded: Boolean = false,
)
