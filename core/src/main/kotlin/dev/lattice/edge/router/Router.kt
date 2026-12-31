package dev.lattice.edge.router

import dev.lattice.edge.tools.LocalTools

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.ContextCompressor
import dev.lattice.edge.engine.ContextPrune
import dev.lattice.edge.engine.GenerationOptions
import dev.lattice.edge.engine.NanoPolicy
import dev.lattice.edge.engine.PromptParts
import dev.lattice.edge.engine.PromptSized
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.memory.MemorySearch
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolCallBudget
import dev.lattice.edge.screen.ScreenContextBlock
import dev.lattice.edge.screen.ScreenContextBlocks
import dev.lattice.edge.vision.ImageGate
import dev.lattice.edge.vision.ImageInput
import dev.lattice.edge.vision.VisionSupport
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

fun interface NetworkMonitor {
    fun isOnline(): Boolean
}

data class RouterConfig(
    val nanoTokenLimit: Int = 1200,
    val nanoMaxTurnChars: Int = NanoPolicy.MAX_WHOLE_TURN_CHARS,
    val probeTimeoutMs: Long = 2_000L,
    val probeCooldownMs: Long = 60_000L,
)

data class FallbackPolicy(
    val enabled: Boolean = true,
    val pin: EngineId? = null,
    val waitMillis: Long = DEFAULT_WAIT_MILLIS,
    val engineWaitMillis: Map<EngineId, Long> = emptyMap(),
    val totalWaitMillis: Long? = null,
) {
    fun waitFor(id: EngineId): Long = engineWaitMillis[id] ?: waitMillis
    fun turnBudget(watched: List<EngineId>): Long =
        totalWaitMillis ?: ((watched.maxOfOrNull { waitFor(it) } ?: waitMillis) * TOTAL_WAIT_FACTOR).toLong()
    companion object {
        const val DEFAULT_WAIT_MILLIS = 20_000L
        const val TOTAL_WAIT_FACTOR = 1.5
        const val MIN_USEFUL_WAIT_MILLIS = 5_000L
    }
}

data class RouteRequest(
    val history: List<ChatMsg>,
    val mode: RouteMode = RouteMode.AUTO,
    val private: Boolean = false,
    val toolsEnabled: Boolean = true,
    val choice: ModelChoice = ModelChoice.Auto,
    val fallback: FallbackPolicy = FallbackPolicy(),
    val ephemeral: Boolean = false,
    val memory: MemoryContextBlocks? = null,
    val screen: ScreenContextBlocks? = null,
    val frame: String? = null,
    val conversationId: String? = null,
    val maxTokens: Int? = null,
    val thinking: Boolean? = null,
    val options: GenerationOptions? = null,
    val contextTokens: Int? = null,
    val toolsWanted: Boolean = false,
)

data class RouteDecision(
    val order: List<EngineId>,
    val reason: String,
    val needsTools: Boolean,
    val atMillis: Long = System.currentTimeMillis(),
)

sealed interface RouterEvent {
    data class Started(val engine: EngineId, val decision: RouteDecision, val prompt: PromptSized? = null) : RouterEvent
    data class FellBack(val from: EngineId, val to: EngineId, val reason: String, val prompt: PromptSized? = null) : RouterEvent
    data class Event(val engine: EngineId?, val event: ChatEvent) : RouterEvent
    data class ContextTrimmed(val engine: EngineId, val turns: Int, val summarised: Int = 0) : RouterEvent
}

class Router(
    private val engines: Map<EngineId, ChatEngine>,
    @Suppress("unused") private val network: NetworkMonitor,
    private val tools: List<ToolSpec>,
    private val config: RouterConfig = RouterConfig(),
    private val onLateFailure: (EngineId, String) -> Unit = { _, _ -> },
    private val gemmaSupportsTools: suspend () -> Boolean = { true },
    private val gemmaVision: suspend () -> VisionSupport = { VisionSupport.Supported },
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val slow: SlowEngines = SlowEngines(),
    private val tokenDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val extraTools: () -> List<ToolSpec> = { emptyList() },
    private val onProbe: (EngineId, Long, Boolean) -> Unit = { _, _, _ -> },
    private val probeDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
    private val pruneEmbed: (suspend (String) -> FloatArray?)? = null,
    private val pruneDuplicateAt: suspend () -> Float? = { null },
    private val pruneRelevantAt: suspend () -> Float? = { null },
    private val onPrune: (EngineId, Int, Int, Int) -> Unit = { _, _, _, _ -> },
    private val compressor: ContextCompressor? = null,
    private val summarise: (suspend (String) -> String?)? = null,
    private val compressScope: CoroutineScope? = null,
    private val onCompress: (EngineId, Int) -> Unit = { _, _ -> },
    private val recorder: dev.lattice.edge.debug.RequestRecorder? = null,
    private val onToolsOffered: (ToolOffer) -> Unit = {},
) {
    private val probeCooldown = java.util.concurrent.ConcurrentHashMap<EngineId, Long>()
    private val probeScope = kotlinx.coroutines.CoroutineScope(probeDispatcher + kotlinx.coroutines.SupervisorJob())
    private val _last = MutableStateFlow<RouteDecision?>(null)
    val lastDecision: StateFlow<RouteDecision?> = _last.asStateFlow()

    suspend fun imageGate(req: RouteRequest): ImageGate {
        if (!ImageInput.isImageTurn(req.history)) return ImageGate.Allowed
        val gemma = engines[EngineId.GEMMA]
        val budget = gemma?.contextTokens?.let { ContextBudget.windowFor(it, gemma.replyTokens).inputBudget }
        return ImageInput.gate(req.history, gemmaVision(), budget)
    }

    suspend fun decide(req: RouteRequest): RouteDecision {
        val lastUser = req.history.lastOrNull { it.role == Role.USER }?.content.orEmpty()
        val needsTools = req.toolsEnabled && (req.toolsWanted || ToolIntent.matches(lastUser))
        val tokens = estimateTokens(req.history)
        val memoryTokens = (req.memory?.let { it.nano.text.length / 4 } ?: 0) +
            (req.screen?.let { it.nano.text.length / 4 } ?: 0) +
            ((req.frame?.length ?: 0) / 4)
        val screenLocalOnly = screenLocalOnly(req)
        val imageTurn = ImageInput.isImageTurn(req.history)
        val blocked = if (imageTurn) imageGate(req) as? ImageGate.Blocked else null
        val preferredLocal = (req.choice as? ModelChoice.Local)?.engine
        val localOverride = req.mode == RouteMode.LOCAL || preferredLocal != null
        val gemmaForTools = needsTools && gemmaSupportsTools()
        val screenText = req.screen?.let { !it.local.isEmpty } == true
        val nanoAllowed = !screenText || preferredLocal == EngineId.NANO
        val local = localChain(gemmaForTools, tokens + memoryTokens, preferredLocal, nanoFits(req.history), nanoAllowed)
        fun localOnly(reason: String) = RouteDecision(local, reason, needsTools)
        val nanoToolsNote = if (preferredLocal == EngineId.NANO && needsTools) {
            " (Nano binds no tools; NANO_BINDABLE is empty, decide/tools unavailable on Nano)"
        } else ""
        val toolsReason = when {
            gemmaForTools -> "tools needed: LiteRT-LM"
            needsTools && preferredLocal == EngineId.NANO ->
                "tools needed, unavailable on Nano (NANO_BINDABLE is empty)"
            needsTools -> "tools needed, but the active LiteRT-LM model takes none: on-device"
            else -> null
        }
        val decision = when {
            blocked != null -> RouteDecision(emptyList(), "image: blocked (${blocked.cause.name.lowercase()})", needsTools)
            imageTurn -> RouteDecision(local.filter { it == EngineId.GEMMA }, "image: on-device only", needsTools)
            req.private -> localOnly("private: on-device only")
            screenLocalOnly -> localOnly("screen context: on-device only")
            localOverride -> localOnly(
                when {
                    needsTools && gemmaForTools ->
                        "tools needed: LiteRT-LM" +
                            if (preferredLocal != null && preferredLocal != EngineId.GEMMA) {
                                " (picked ${preferredLocal.label} cannot use tools" +
                                    (if (preferredLocal == EngineId.NANO) "; NANO_BINDABLE is empty" else "") +
                                    ")"
                            } else ""
                    needsTools && preferredLocal == EngineId.NANO ->
                        "user override: Local$nanoToolsNote"
                    else -> "user override: Local"
                },
            )
            else -> localOnly(toolsReason ?: "short plain chat: on-device")
        }
        val final = applyFallback(decision, req)
        _last.value = final
        return final
    }

    private fun applyFallback(d: RouteDecision, req: RouteRequest): RouteDecision {
        val f = req.fallback
        var order = d.order
        var reason = d.reason
        val pin = f.pin
        val imageTurn = ImageInput.isImageTurn(req.history)
        if (pin != null) {
            if (pin != EngineId.GEMMA && imageTurn) {
                reason += "; pin ${pin.label} ignored: image needs LiteRT-LM"
            } else if (imageTurn && order.isEmpty()) {
                reason += "; pin ${pin.label} ignored: image turn not runnable"
            } else {
                order = listOf(pin) + order.filter { it != pin }
                reason = "pinned: ${pin.label}; $reason"
            }
        }
        if (!f.enabled && order.size > 1) {
            order = order.take(1)
            reason += "; fallback off"
        }
        return d.copy(order = order, reason = reason)
    }

    private fun demoteSlow(d: RouteDecision, req: RouteRequest): RouteDecision {
        val auto = req.mode == RouteMode.AUTO && req.choice is ModelChoice.Auto &&
            req.fallback.enabled && req.fallback.pin == null
        if (!auto || d.order.size < 2) return d
        val keep = if (d.needsTools && EngineId.GEMMA in d.order.take(1)) setOf(EngineId.GEMMA) else emptySet()
        val (order, moved) = slow.reorder(slowKey(req), d.order, keep)
        if (moved.isEmpty()) return d
        val out = d.copy(order = order, reason = d.reason + "; slow last time: " + moved.joinToString { it.label })
        _last.value = out
        return out
    }

    private fun slowKey(req: RouteRequest): String = req.conversationId ?: ""

    fun run(req: RouteRequest): Flow<RouterEvent> {
        val allowed = req.offDeviceToolsAllowed()
        val masks = if (!PrivacyFilter.TOOLS_BLOCKED) emptySet() else req.memory?.localOnlyValues.orEmpty() +
            if (allowed) PhoneOnlyWords.from(PhoneOnlyWords.earlierPhoneOnlyRows(req.history)) else emptySet()
        return runTurn(req)
            .onStart {
                if (!allowed) OffDeviceToolGate.enter()
                if (masks.isNotEmpty()) OffDeviceToolGate.mask(masks)
            }
            .onCompletion {
                if (!allowed) OffDeviceToolGate.exit()
                if (masks.isNotEmpty()) OffDeviceToolGate.unmask(masks)
            }
    }

    private fun runTurn(req: RouteRequest): Flow<RouterEvent> = flow {
        val offDeviceTools = if (req.private && PrivacyFilter.TOOLS_BLOCKED) emptyList() else extraTools()
        val localTools = if (req.private && PrivacyFilter.TOOLS_BLOCKED) tools.filter { it.name != LocalTools.OPEN_URL } else tools
        val turnTools = localTools + if (offDeviceToolsAllowed(req)) offDeviceTools else emptyList()
        val d = demoteSlow(decide(req), req)
        if (d.order.isEmpty() && ImageInput.isImageTurn(req.history)) {
            val gate = imageGate(req)
            val msg = if (gate is ImageGate.Blocked) gate.notice
            else "No on-device model with vision is ready for this image. Download or select a Gemma model in Settings. Images never leave the phone."
            emit(RouterEvent.Event(null, ChatEvent.Error(msg)))
            return@flow
        }
        if (d.order.isEmpty()) {
            emit(RouterEvent.Event(null, ChatEvent.Error(noEngineMessage())))
            return@flow
        }
        var previous: EngineId? = null
        var lastError = ""
        val turnToolBudget = ToolCallBudget()
        val budget = req.fallback.turnBudget(d.order.dropLast(1))
        var spent = 0L
        val streamsJob = SupervisorJob()
        val streams = CoroutineScope(currentCoroutineContext().minusKey(Job) + streamsJob)
        try {
            for (id in d.order) {
                val engine = engines[id] ?: continue
                val watch = req.fallback.enabled && id != d.order.last()
                val fullWait = req.fallback.waitFor(id)
                val left = budget - spent
                val floor = minOf(FallbackPolicy.MIN_USEFUL_WAIT_MILLIS, fullWait / 2)
                val later = d.order.drop(d.order.indexOf(id) + 1).filter { engines[it] != null }
                val laterLocal = later.isNotEmpty()
                val fallbackAfter = laterLocal
                if (watch && previous != null && left < floor && laterLocal) {
                    lastError += " (${id.label} skipped: turn wait used up)"
                    continue
                }
                val waitMs = if (!fallbackAfter) fullWait else if (left < floor) floor else minOf(fullWait, left)
                try {
                    engine.prepareContextWindow()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                val history = historyFor(id, req)
                val engineTools = when {
                    id == EngineId.NANO || id == EngineId.GGUF -> emptyList()
                    id == EngineId.GEMMA && !gemmaSupportsTools() -> emptyList()
                    req.toolsEnabled && turnTools.isNotEmpty() -> turnTools
                    else -> emptyList()
                }
                val (fit, summarised) = withContext(tokenDispatcher) { fitFor(engine, history, req.contextTokens, engineTools) }
                val sized = runCatching { promptSized(engine, fit, req.contextTokens) }.getOrNull()
                if (previous == null) emit(RouterEvent.Started(id, d, sized))
                else emit(RouterEvent.FellBack(previous, id, lastError, sized))
                runCatching {
                    onToolsOffered(
                        if (req.private) ToolOffer.privateTurn(id, engineTools.map { it.name })
                        else ToolOffer.of(id, req, tools.map { it.name }, offDeviceTools.map { it.name }, id != EngineId.GEMMA || gemmaSupportsTools())
                            .copy(offered = engineTools.map { it.name }),
                    )
                }
                if (fit.overBudget && ImageInput.isImageTurn(req.history)) {
                    emit(RouterEvent.Event(id, ChatEvent.Error("The images do not fit the model window (about ${fit.estTokens} tokens). Send the text only, or attach fewer.")))
                    return@flow
                }
                if (fit.trimmed) emit(RouterEvent.ContextTrimmed(id, fit.noticeCount, summarised))
                val refit = AtomicInteger(0)
                var refitShown = 0
                val turn = TurnContext(req.conversationId, fit.trimmed, req.maxTokens, turnToolBudget,
                    onRefit = { n -> if (n > 0) refit.addAndGet(n) }, thinking = req.thinking, options = req.options)
                var failure: String? = null
                var timedOut = false
                val abandoned = AtomicBoolean(false)
                val rec = runCatching { recorder?.begin(id, fit.history, engineTools) }.getOrNull()
                val ch = Channel<ChatEvent>(Channel.UNLIMITED)
                val producer = streams.launch {
                    try {
                        engine.stream(fit.history, engineTools, turn)
                            .collect { ev -> rec?.let { r -> runCatching { r.onEvent(ev) } }; ch.trySend(ev) }
                        ch.close()
                    } catch (e: CancellationException) {
                        if (!isActive) {
                            ch.close()
                            throw e
                        }
                        ch.close(IllegalStateException(e.message ?: "engine was cancelled", e))
                    } catch (e: Throwable) {
                        if (abandoned.get() && !isCancelInduced(e)) {
                            runCatching { onLateFailure(id, e.message ?: e.javaClass.simpleName) }
                        }
                        ch.close(if (e is Exception) e else IllegalStateException(e.message ?: e.javaClass.simpleName, e))
                    }
                }
                try {
                    var first = true
                    while (true) {
                        val r = if (first && watch) {
                            val t0 = nowMillis()
                            val got = withTimeoutOrNull(waitMs) { ch.receiveCatching() }
                            spent += if (got == null) waitMs else (nowMillis() - t0).coerceIn(0, waitMs)
                            got
                        } else ch.receiveCatching()
                        if (r == null) {
                            failure = "no reply within ${waitText(waitMs)}"
                            timedOut = true
                            break
                        }
                        r.exceptionOrNull()?.let { throw it }
                        val ev = r.getOrNull() ?: break
                        first = false
                        if (ev is ChatEvent.Error) { failure = ev.message; break }
                        val dropped = refit.get()
                        if (dropped > refitShown) {
                            refitShown = dropped
                            emit(RouterEvent.ContextTrimmed(id, (if (fit.trimmed) fit.noticeCount else 0) + dropped, if (fit.trimmed) summarised else 0))
                        }
                        emit(RouterEvent.Event(id, ev))
                        if (ev is ChatEvent.Done) break
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    failure = failure ?: e.message ?: e.javaClass.simpleName
                } finally {
                    abandoned.set(true)
                    producer.cancel()
                    ch.cancel()
                    rec?.let { r -> runCatching { r.end(failure) } }
                }
                val f = failure
                if (f == null) {
                    slow.answered(slowKey(req), id)
                    return@flow
                }
                if (timedOut && waitMs >= fullWait) slow.timedOut(slowKey(req), id)
                previous = id
                lastError = "${id.label} failed: $f"
            }
            emit(
                RouterEvent.Event(
                    previous,
                    ChatEvent.Error(if (d.order.size == 1) lastError else "All engines failed. Last: $lastError"),
                ),
            )
        } finally {
            streamsJob.cancel()
        }
    }

    private fun isCancelInduced(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any {
        it is CancellationException || (it is java.io.IOException && it.message?.contains("cancel", ignoreCase = true) == true)
    }

    private fun historyFor(id: EngineId, req: RouteRequest): List<ChatMsg> {
        val mem = req.memory
        val history = ImageInput.replay(req.history)
        val blocks = listOfNotNull(
            mem?.forEngine(id)?.takeIf { !it.isEmpty }?.let { ChatMsg(Role.SYSTEM, it.text, memory = true) },
            screenBlockFor(id, req)?.let { ChatMsg(Role.SYSTEM, it.text, screen = true) },
            frameBlockFor(req.frame)?.let { ChatMsg(Role.SYSTEM, it) },
        )
        if (blocks.isEmpty()) return history
        val at = history.indexOfFirst { it.role != Role.SYSTEM }.let { if (it < 0) history.size else it }
        return history.take(at) + blocks + history.drop(at)
    }

    private fun offDeviceToolsAllowed(req: RouteRequest): Boolean = req.offDeviceToolsAllowed()

    private fun screenLocalOnly(req: RouteRequest): Boolean = req.screen != null

    private fun screenBlockFor(id: EngineId, req: RouteRequest): ScreenContextBlock? {
        val screen = req.screen ?: return null
        return screen.forEngine(id).takeIf { !it.isEmpty }
    }

    private suspend fun fitFor(
        engine: ChatEngine,
        history: List<ChatMsg>,
        cap: Int? = null,
        tools: List<ToolSpec> = emptyList(),
    ): Pair<ContextBudget.Fit, Int> {
        val counter = RealTokenCounter(engine)
        val window = engine.contextTokens?.let { if (cap == null) it else minOf(it, cap) }
        if (window == null) {
            val total = ContextBudget.estimate(history, tokenCounter = counter::count)
            return ContextBudget.Fit(history, 0, 0, 0, if (counter.failed) ContextBudget.estimate(history) else total) to 0
        }
        val w = ContextBudget.windowFor(window, engine.replyTokens)
        val toolTokens = ContextBudget.toolSchemaTokens(tools, counter::count)
        val toolTokensEst = ContextBudget.toolSchemaTokens(tools)
        val overheadText = engine.systemOverhead(history, tools)
        val systemTokensEst = ContextBudget.estimate(overheadText)
        val systemTokens = if (overheadText.isEmpty()) 0 else counter.count(overheadText) ?: systemTokensEst
        var (source, keepFirst) = pruned(engine.id, history, w)
        var summarised = 0
        val c = compressor
        if (c != null && ContextBudget.estimate(history) + toolTokens + systemTokens > w.inputBudget) {
            val summaryChars = minOf(w.inputBudget * 4 / 5, ContextBudget.summaryMaxChars(w))
            c.summaryMessage(history, maxChars = summaryChars)?.let { (msg, n) ->
                val at = source.indexOfFirst { it.role != Role.SYSTEM }.let { if (it < 0) source.size else it }
                source = c.withSummary(source, msg)
                keepFirst = keepFirst.map { if (it >= at) it + 1 else it }
                summarised = n
            }
        }
        val fit = ContextBudget.fit(source, w, tokenCounter = counter::count, keepFirst = keepFirst, toolTokens = toolTokens, systemTokens = systemTokens)
        val out = if (counter.failed) ContextBudget.fit(source, w, keepFirst = keepFirst, toolTokens = toolTokensEst, systemTokens = systemTokensEst) else fit
        if (c != null) scheduleSummaries(c, engine.id, history, out.history)
        return out to (if (out.history.any { it.summary }) summarised else 0)
    }

    private val summarising = AtomicBoolean(false)

    private fun scheduleSummaries(c: ContextCompressor, id: EngineId, history: List<ChatMsg>, kept: List<ChatMsg>) {
        val run = summarise ?: return
        val scope = compressScope ?: return
        val todo = c.blocksToSummarise(history, kept)
        if (todo.isEmpty() || !summarising.compareAndSet(false, true)) return
        scope.launch {
            try {
                for (b in todo.take(MAX_SUMMARIES_PER_TURN)) {
                    val text = try {
                        run(ContextCompressor.prompt(b))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    } ?: break
                    c.remember(b, text)
                    onCompress(id, b.groups)
                }
            } finally {
                summarising.set(false)
            }
        }
    }

    private suspend fun pruned(id: EngineId, history: List<ChatMsg>, w: ContextBudget.Window): Pair<List<ChatMsg>, List<Int>> {
        val none = history to emptyList<Int>()
        val embed = pruneEmbed ?: return none
        val dupAt = runCatching { pruneDuplicateAt() }.getOrNull()?.takeIf { it > 0f && it <= 1f }
        val relAt = runCatching { pruneRelevantAt() }.getOrNull()?.takeIf { it > 0f && it <= 1f }
        if (dupAt == null && relAt == null) return none
        if (ContextBudget.estimate(history) <= w.inputBudget) return none
        val candidates = ContextPrune.candidates(history)
        if (candidates.isEmpty()) return none
        suspend fun vectorFor(text: String): FloatArray? =
            synchronized(pruneVectors) { pruneVectors[text] } ?: embed(text)?.also { synchronized(pruneVectors) { pruneVectors[text] = it } }
        val vectors = HashMap<String, FloatArray>()
        var query: FloatArray? = null
        try {
            for (g in candidates) {
                val text = ContextPrune.groupText(history, g)
                vectorFor(text)?.let { vectors[text] = it }
            }
            if (relAt != null) {
                val lastUser = history.indexOfLast { it.role == Role.USER }
                query = vectorFor(MemorySearch.cutText(history[lastUser].content))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return none
        }
        if (vectors.isEmpty()) return none
        val r = if (dupAt != null && vectors.size >= 2) {
            ContextPrune.dropDuplicates(history, { g -> vectors[ContextPrune.groupText(history, g)] }, dupAt)
        } else {
            ContextPrune.Result(history, 0, 0)
        }
        val out = r.history
        val keepFirst = if (relAt != null && query != null) {
            ContextPrune.relevant(out, { g -> vectors[ContextPrune.groupText(out, g)] }, query, relAt).map { it.first }
        } else {
            emptyList()
        }
        if (r.pruned || keepFirst.isNotEmpty()) onPrune(id, r.removedGroups, r.removedMessages, keepFirst.size)
        return out to keepFirst
    }

    private val pruneVectors = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > PRUNE_CACHE_MAX
    }

    private class RealTokenCounter(private val engine: ChatEngine) {
        private val seen = HashMap<String, Int>()
        var failed = false
            private set
        fun count(text: String): Int? {
            if (failed) return null
            seen[text]?.let { return it }
            val n = runCatching { engine.countTokens(text) }.getOrNull()
            if (n == null) {
                failed = true
                return null
            }
            seen[text] = n
            return n
        }
    }

    private fun promptSized(engine: ChatEngine, fit: ContextBudget.Fit, cap: Int? = null): PromptSized {
        val parts = PromptParts.of(fit.history).mapValues { it.value.tokens }
        val backend = runCatching { engine.backendLabel }.getOrNull()
        val file = runCatching { engine.modelFileLabel }.getOrNull()?.let(TurnStats::fileWord)?.takeIf { it.isNotEmpty() }
        val window = engine.contextTokens?.let { if (cap == null) it else minOf(it, cap) }
        return PromptSized(parts, parts.values.sum(), window, fit.noticeCount, backend, file)
    }

    private fun waitText(ms: Long): String = if (ms >= 1000 && ms % 1000 == 0L) "${ms / 1000} s" else "$ms ms"

    private suspend fun isAvailable(id: EngineId): Boolean {
        val engine = engines[id] ?: return false
        val start = nowMillis()
        probeCooldown[id]?.let { until -> if (start < until) return false else probeCooldown.remove(id) }
        val probe = probeScope.async {
            try {
                engine.available()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                false
            }
        }
        val answer: Boolean? = try {
            withTimeoutOrNull(config.probeTimeoutMs) { probe.await() }
        } catch (e: CancellationException) {
            probe.cancel()
            throw e
        }
        if (answer == null) probe.cancel()
        val took = nowMillis() - start
        if (answer == null) {
            probeCooldown[id] = nowMillis() + config.probeCooldownMs
            runCatching { onProbe(id, took, true) }
            return false
        }
        if (took >= SLOW_PROBE_LOG_MS) runCatching { onProbe(id, took, false) }
        return answer
    }

    private fun nanoFits(history: List<ChatMsg>): Boolean =
        history.none { it.role != Role.SYSTEM && it.content.length > config.nanoMaxTurnChars }

    private suspend fun localChain(gemmaForTools: Boolean, tokens: Int, preferred: EngineId?, nanoFits: Boolean, nanoAllowed: Boolean): List<EngineId> {
        val nanoOk = nanoAllowed && nanoFits && isAvailable(EngineId.NANO)
        val gemmaOk = isAvailable(EngineId.GEMMA)
        val ggufOk = isAvailable(EngineId.GGUF)
        val base = when {
            gemmaForTools -> listOf(EngineId.GEMMA)
            preferred != null -> listOf(preferred) + listOf(EngineId.GEMMA, EngineId.NANO, EngineId.GGUF).filter { it != preferred }
            tokens <= config.nanoTokenLimit -> listOf(EngineId.NANO, EngineId.GEMMA, EngineId.GGUF)
            else -> listOf(EngineId.GEMMA, EngineId.NANO, EngineId.GGUF)
        }
        return base.filter {
            (it == EngineId.NANO && nanoOk) ||
                (it == EngineId.GEMMA && gemmaOk) ||
                (it == EngineId.GGUF && ggufOk)
        }
    }

    companion object {
        internal fun noEngineMessage(): String =
            "No on-device model is ready. Download or pick one in Settings > Models."
        const val SLOW_PROBE_LOG_MS = 500L
        const val MAX_SUMMARIES_PER_TURN = 2
        const val PRUNE_CACHE_MAX = 512
        fun estimateTokens(history: List<ChatMsg>): Int = history.sumOf { it.content.length } / 4 + 1
    }
}

internal fun frameBlockFor(frame: String?): String? = frame?.takeIf { it.isNotBlank() }

internal fun RouteRequest.offDeviceToolsAllowed(): Boolean =
    !PrivacyFilter.TOOLS_BLOCKED || !private && screen == null &&
        PhoneOnlyWords.currentTurn(history).none { with(PhoneOnlyWords) { it.isPhoneOnly() } }

object OffDeviceToolGate {
    private val closedBy = java.util.concurrent.atomic.AtomicInteger(0)
    fun enter() { closedBy.incrementAndGet() }
    fun exit() { closedBy.updateAndGet { (it - 1).coerceAtLeast(0) } }
    val open: Boolean get() = closedBy.get() == 0
    private val masked = java.util.concurrent.CopyOnWriteArrayList<Set<String>>()
    fun mask(values: Set<String>) { masked.add(values) }
    fun unmask(values: Set<String>) { masked.remove(values) }
    fun carriesLocalOnly(arguments: String): Boolean = LocalOnlyMatch.carries(masked.flatten(), arguments)
}
