package dev.lattice.edge.agent

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolBinding
import dev.lattice.edge.tools.ToolCallBudget
import dev.lattice.edge.tools.ToolDispatch
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeout

sealed interface AgentEvent {
    data class StepStarted(val step: String, val kind: String) : AgentEvent
    data class Token(val step: String, val text: String) : AgentEvent
    data class ToolAsked(val step: String, val name: String, val arguments: String) : AgentEvent
    data class ToolRan(val step: String, val name: String, val output: String) : AgentEvent
    data class ToolRefused(val step: String, val name: String, val output: String) : AgentEvent
    data class PendingApproval(
        val step: String,
        val name: String,
        val requestId: Long?,
        val arguments: String = "",
    ) : AgentEvent
    data class Retrieved(val step: String, val count: Int) : AgentEvent
    data class Failed(val step: String, val message: String) : AgentEvent
    data object Done : AgentEvent
}

class AgentLoop(
    private val engine: ChatEngine,
    private val tools: List<ToolSpec>,
    private val runner: ToolRunner,
    private val retriever: Retriever? = null,
    private val conversationPolicy: ConversationPolicy = ConversationPolicy(),
    private val budget: ToolCallBudget? = null,
) {
    fun run(
        compiled: CompiledChain,
        templates: TemplateStore,
        input: Map<String, String> = emptyMap(),
        conversation: List<ChatMsg> = emptyList(),
        systemPrefix: String = "",
        deadlineMs: Long = DEFAULT_DEADLINE_MS,
    ): Flow<AgentEvent> = flow {
        var activeStepId = compiled.chain.id
        var activeStepKind = "chain"
        var lastPromptTokens = estimateTokens(input["probe"] ?: input["question"] ?: "")
        var lastPromptChars = (input["probe"] ?: input["question"] ?: "").length
        var lastPromptScope = "probe_only_approx"
        try {
            withTimeout(deadlineMs) {
                if (!compiled.ok) {
                    this@flow.emit(AgentEvent.Failed(compiled.chain.id, compiled.errors.joinToString("; ")))
                    return@withTimeout
                }
                val chain = compiled.chain
                val runBudget = budget ?: ToolCallBudget()
                val window = ConversationMemory.window(conversation, conversationPolicy)
                var probe = input["probe"] ?: input["question"] ?: ""
                activeStepId = chain.id
                activeStepKind = "chain"
                val initialMessages = window.history(systemPrefix) + ChatMsg(Role.USER, probe)
                lastPromptChars = initialMessages.sumOf { it.content.length }
                lastPromptTokens = estimateMessagesTokens(initialMessages)
                lastPromptScope = "history_plus_probe_approx"
                for (step in chain.steps) {
                    activeStepId = step.id
                    activeStepKind = kindOf(step)
                    if (step is ChainStep.Model) {
                        val stepSystem = listOfNotNull(step.system.takeIf { it.isNotBlank() }?.let { ChatMsg(Role.SYSTEM, it) })
                        val fullMessages = window.history(systemPrefix) + stepSystem + ChatMsg(Role.USER, probe)
                        val boundToolsChars = tools.filter { it.name in step.tools }.sumOf { it.name.length + it.description.length }
                        lastPromptChars = fullMessages.sumOf { it.content.length } + boundToolsChars
                        lastPromptTokens = estimateMessagesTokens(fullMessages, boundToolsChars)
                        lastPromptScope = "full_prompt_approx"
                    } else {
                        lastPromptChars = probe.length
                        lastPromptTokens = estimateTokens(probe)
                        lastPromptScope = "probe_only_approx"
                    }
                    this@flow.emit(AgentEvent.StepStarted(step.id, activeStepKind))
                    val next = when (step) {
                        is ChainStep.Prompt -> {
                            val template = templates.get(step.templateId)
                            if (template == null) {
                                this@flow.emit(AgentEvent.Failed(step.id, "no template ${step.templateId}"))
                                return@withTimeout
                            }
                            val values = buildMap {
                                putAll(input)
                                put("probe", probe)
                                step.values.forEach { (key, value) -> put(key, value.replace(PROBE_HOLE, probe)) }
                            }
                            when (val rendered = TemplateSyntax.renderAll(template, values)) {
                                is Rendered.Ok -> rendered.text
                                is Rendered.Missing -> {
                                    this@flow.emit(AgentEvent.Failed(step.id, "missing ${rendered.names.joinToString()}"))
                                    return@withTimeout
                                }
                            }
                        }
                        is ChainStep.Retrieve -> {
                            val hits = retriever?.search(probe.ifBlank { input["question"].orEmpty() }, step.topK).orEmpty()
                            this@flow.emit(AgentEvent.Retrieved(step.id, hits.size))
                            val fenced = Retriever.fence(hits)
                            if (fenced.isEmpty()) {
                                val why = when {
                                    retriever == null -> "document search is not set up"
                                    retriever.indexedChunks == 0 -> "no file text is indexed; pick a file first"
                                    else -> "no passage in the picked file matched the question"
                                }
                                this@flow.emit(AgentEvent.Failed(step.id, why))
                                return@withTimeout
                            }
                            listOf(probe, fenced).filter { it.isNotBlank() }.joinToString("\n\n")
                        }
                        is ChainStep.Model -> {
                            val text = runModelStep(
                                step = step,
                                probe = probe,
                                history = window.history(systemPrefix),
                                runBudget = runBudget,
                                emitFn = { this@flow.emit(it) },
                            )
                            if (text == null) return@withTimeout
                            text
                        }
                        is ChainStep.Tool -> {
                            val args = buildMap {
                                for ((key, value) in step.arguments) put(key, value.replace(PROBE_HOLE, probe))
                            }
                            val json = toJson(args)
                            this@flow.emit(AgentEvent.ToolAsked(step.id, step.toolName, json))
                            val attempt = runBudget.nextAttempt()
                            val output = if (attempt > runBudget.maxCalls) {
                                "Tool call limit (${runBudget.maxCalls}) reached for this turn; ${step.toolName} was NOT run."
                            } else try {
                                runner.runOnDevice(step.toolName, json)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                "Tool ${step.toolName} failed."
                            }
                            if (isRefusal(output)) {
                                this@flow.emit(AgentEvent.ToolRefused(step.id, step.toolName, output))
                                return@withTimeout
                            } else if (isPendingApproval(output)) {
                                val rid = pendingRequestId(output)
                                if (rid == null) {
                                    this@flow.emit(AgentEvent.Failed(step.id, "pending approval missing request id"))
                                    return@withTimeout
                                }
                                this@flow.emit(AgentEvent.PendingApproval(step.id, step.toolName, rid, json))
                                return@withTimeout
                            } else {
                                this@flow.emit(AgentEvent.ToolRan(step.id, step.toolName, output))
                            }
                            output
                        }
                    }
                    probe = next
                }
                this@flow.emit(AgentEvent.Done)
            }
        } catch (e: TimeoutCancellationException) {
            emit(
                AgentEvent.Failed(
                    activeStepId,
                    "stage '$activeStepId' ($activeStepKind) timed out after $deadlineMs ms " +
                        "(deadline exceeded while running $activeStepKind; ~$lastPromptTokens tokens / $lastPromptChars chars [$lastPromptScope] before limit)",
                ),
            )
        } catch (e: CancellationException) {
            throw e
        }
    }

    private suspend fun runModelStep(
        step: ChainStep.Model,
        probe: String,
        history: List<ChatMsg>,
        runBudget: ToolCallBudget,
        emitFn: suspend (AgentEvent) -> Unit,
    ): String? {
        val requested = tools.filter { it.name in step.tools }
        val binding = ToolBinding.forGemma(requested)
        if (binding.unbound.isNotEmpty()) {
            emitFn(AgentEvent.ToolRan(step.id, binding.unbound.first(), "not offered: the model cannot bind it"))
        }
        var toolRefused: String? = null
        var toolPending: Pair<String, Long?>? = null
        var activeToolArgs = ""
        val dispatch = ToolDispatch(
            binding = binding,
            runner = runner,
            onEvent = { event ->
                when (event) {
                    is ChatEvent.ToolCall -> {
                        activeToolArgs = event.argumentsJson
                        emitFn(AgentEvent.ToolAsked(step.id, event.name, event.argumentsJson))
                    }
                    is ChatEvent.ToolResult -> if (toolPending != null) {
                        // pending already recorded: drop this and any later result
                    } else if (isRefusal(event.output)) {
                        toolRefused = event.output
                        emitFn(AgentEvent.ToolRefused(step.id, event.name, event.output))
                    } else if (isPendingApproval(event.output)) {
                        val rid = pendingRequestId(event.output)
                        toolPending = event.name to rid
                        if (rid != null) {
                            emitFn(AgentEvent.PendingApproval(step.id, event.name, rid, activeToolArgs))
                        }
                    } else emitFn(AgentEvent.ToolRan(step.id, event.name, event.output))
                    else -> Unit
                }
            },
            idPrefix = step.id,
            turnBudget = runBudget,
        )
        val system = listOfNotNull(
            step.system.takeIf { it.isNotBlank() }?.let { ChatMsg(Role.SYSTEM, it) },
        )
        val messages = history + system + ChatMsg(Role.USER, probe)
        val windowTokens = engine.contextTokens
        val fitted = if (windowTokens != null && windowTokens > 0) {
            ContextBudget.fit(messages, ContextBudget.windowFor(windowTokens, engine.replyTokens)).history
        } else {
            messages
        }
        val text = StringBuilder()
        var failure: String? = null
        engine.stream(fitted, binding.bound, TurnContext(toolBudget = runBudget)).takeWhile { toolPending == null }.collect { event ->
            when (event) {
                is ChatEvent.Token -> {
                    text.append(event.text)
                    emitFn(AgentEvent.Token(step.id, event.text))
                }
                is ChatEvent.ToolCall -> dispatch.call(event.name, event.argumentsJson)
                is ChatEvent.Error -> failure = event.message
                is ChatEvent.Thinking, is ChatEvent.Working, is ChatEvent.ToolResult, ChatEvent.Done -> Unit
            }
        }
        val error = failure
        if (error != null) {
            emitFn(AgentEvent.Failed(step.id, error))
            return null
        }
        val pending = toolPending
        if (pending != null) {
            if (pending.second == null) {
                emitFn(AgentEvent.Failed(step.id, "pending approval missing request id"))
            }
            return null
        }
        val refused = toolRefused
        if (refused != null) {
            emitFn(AgentEvent.Failed(step.id, refused))
            return null
        }
        if (text.isEmpty()) {
            emitFn(AgentEvent.Failed(step.id, "the model sent nothing"))
            return null
        }
        return text.toString()
    }

    private fun isPendingApproval(output: String): Boolean =
        output.trimStart().startsWith("PENDING_APPROVAL", ignoreCase = true)

    private fun pendingRequestId(output: String): Long? =
        Regex("requestId=(\\d+)").find(output)?.groupValues?.get(1)?.toLongOrNull()

    private fun isRefusal(output: String): Boolean {
        val lower = output.lowercase()
        return "not done" in lower || "did not approve" in lower ||
            "was not saved" in lower || "not saved" in lower || "blocked:" in lower ||
            lower.contains(" failed") || lower.contains("denied") || lower.contains("refused") ||
            output.trimStart().startsWith("REFUSED (", ignoreCase = true)
    }

    private fun kindOf(step: ChainStep): String = when (step) {
        is ChainStep.Prompt -> "prompt"
        is ChainStep.Retrieve -> "retrieve"
        is ChainStep.Model -> "model"
        is ChainStep.Tool -> "tool"
    }

    private fun toJson(args: Map<String, String>): String =
        args.entries.joinToString(prefix = "{", postfix = "}") { (key, value) ->
            "\"${escape(key)}\":\"${escape(value)}\""
        }

    private fun escape(text: String): String = buildString {
        for (c in text) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append(" ") else append(c)
            }
        }
    }

    private companion object {
        const val PROBE_HOLE = "[[probe]]"
        const val DEFAULT_DEADLINE_MS = 120_000L

        /**
         * Conservative char-based heuristic (~3 chars/token) to avoid silently understating
         * prompt size before/after model stages (zero extra tokenizer deps).
         */
        fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else (text.length + 2) / 3

        fun estimateMessagesTokens(messages: List<ChatMsg>, extraChars: Int = 0): Int {
            val chars = messages.sumOf { it.content.length } + extraChars
            val roleOverhead = messages.size * 4
            return if (chars == 0) 0 else ((chars + 2) / 3) + roleOverhead
        }
    }
}
