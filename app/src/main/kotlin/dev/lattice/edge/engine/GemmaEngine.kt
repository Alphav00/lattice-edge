package dev.lattice.edge.engine

import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.benchmark as litertBenchmark
import dev.lattice.edge.debug.LastTurn
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.GemmaToolSet
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolBinding
import dev.lattice.edge.tools.ToolCallBudget
import dev.lattice.edge.tools.ToolDispatch
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * LiteRT-LM runtime (EngineId.GEMMA). Loads whichever .litertlm file is active (#113), read from
 * [Runtime.modelFile] on each load; files are downloaded/imported at runtime into app-specific
 * storage and never bundled. Platform inputs arrive as a [Runtime]
 * resolved by the caller. Tools are native LiteRT-LM tools (automatic tool calling): each call binds
 * only the requested tools ([ToolBinding.forGemma]) and runs them through [toolRunner] via [ToolDispatch].
 */
class GemmaEngine(
    private val runtime: Runtime,
    private val toolRunner: ToolRunner,
    private val optionsProvider: () -> GenerationOptions = { GenerationOptions() },
    private val identityProvider: () -> String = { LocalPrompt.DEFAULT_IDENTITY },
) : ChatEngine {
    class Runtime(
        val modelFile: suspend () -> File,
        val cacheDir: String,
        val nativeLibraryDir: String,
        val backend: suspend () -> GemmaBackend,
        val speculative: suspend () -> SpeculativeMode = { SpeculativeMode.OFF },
        val beforeLoad: suspend () -> Unit = {},
        val npuFailedKey: suspend () -> String? = { null },
        val setNpuFailedKey: suspend (String?) -> Unit = {},
        val buildFingerprint: String = "",
    )

    override val id: EngineId = EngineId.GEMMA

    suspend fun activeModelFile(): File = runtime.modelFile()

    private val convLock = Mutex()
    private val lock = Mutex()
    @Volatile private var engine: Engine? = null
    private var engineBackend: GemmaBackend? = null
    private var requestedBackend: GemmaBackend? = null
    private var requestedSpeculative: SpeculativeMode? = null
    private var loadedSpeculative = false
    @Volatile private var lastInitSpeculative = false
    private val speculativeFailures = SpeculativeFailureMemory()
    private var loadedPath: String? = null
    @Volatile private var fallbackReason: String? = null
    private var live: Live? = null
    private var reuseCount = 0
    private var rebuildCount = 0

    val onCpuFallback: Boolean get() = fallbackReason != null
    val isLoaded: Boolean get() = engine != null

    private val _state = MutableStateFlow("Not loaded")
    val state: StateFlow<String> = _state.asStateFlow()

    @Volatile private var lastInitWindow = MAX_NUM_TOKENS
    @Volatile private var loadedWindow = GemmaWindow.UNLOADED

    override val contextTokens: Int get() = loadedWindow

    @Volatile private var turnLoadMs: Long? = null
    override val lastLoadMs: Long? get() = turnLoadMs

    override val replyTokens: Int? get() = optionsProvider().clamped().maxTokens

    override suspend fun available(): Boolean = isValidModelFile(activeModelFile())

    suspend fun warmUp() {
        load()
    }

    suspend fun load(): String? {
        val file = activeModelFile()
        val invalid = validateModelFile(file)
        if (invalid != null) {
            _state.value = if (!file.isFile) "No model file" else "Invalid model: $invalid"
            return invalid
        }
        return try {
            runtime.beforeLoad()
            foregroundLock { lock.withLock { ensureEngine() } }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val reason = friendlyError(t, null)
            _state.value = "Load failed: $reason"
            reason
        }
    }

    @OptIn(ExperimentalApi::class)
    suspend fun benchmark(
        runs: Int = EngineBench.DEFAULT_RUNS,
        prefillTokens: Int = EngineBench.DEFAULT_PREFILL_TOKENS,
        decodeTokens: Int = EngineBench.DEFAULT_DECODE_TOKENS,
    ): List<BenchRun>? {
        val file = activeModelFile()
        if (validateModelFile(file) != null) return null
        runtime.beforeLoad()
        return foregroundLock { lock.withLock {
            closeEngine()
            _state.value = "Not loaded"
            val backend = backendFor(runtime.backend())
            val out = mutableListOf<BenchRun>()
            repeat(runs.coerceAtLeast(1)) {
                currentCoroutineContext().ensureActive()
                val info = withContext(Dispatchers.IO) {
                    litertBenchmark(file.absolutePath, backend, null, null, prefillTokens, decodeTokens, runtime.cacheDir)
                }
                out += BenchRun(
                    initMs = info.initTimeInSecond * 1000.0,
                    ttftMs = info.timeToFirstTokenInSecond * 1000.0,
                    prefillTokens = info.lastPrefillTokenCount,
                    decodeTokens = info.lastDecodeTokenCount,
                    prefillTps = info.lastPrefillTokensPerSecond,
                    decodeTps = info.lastDecodeTokensPerSecond,
                )
            }
            out
        } }
    }

    suspend fun release() = foregroundLock { lock.withLock {
        closeEngine()
        _state.value = "Not loaded"
    } }

    suspend fun deleteModel(file: File): Boolean = foregroundLock { lock.withLock {
        closeEngine()
        val partFile = File(file.parentFile, "${file.name}.part")
        if (partFile.exists()) runCatching { partFile.delete() }
        val deleted = if (file.exists()) runCatching { file.delete() }.getOrDefault(false) else true
        _state.value = if (!file.exists()) "Not loaded" else "Delete failed"
        deleted && !file.exists()
    } }

    private fun closeEngine() {
        closeLive()
        engine?.let { runCatching { it.close() } }
        engine = null
        engineBackend = null
        requestedBackend = null
        requestedSpeculative = null
        loadedSpeculative = false
        loadedPath = null
        loadedWindow = GemmaWindow.UNLOADED
        fallbackReason = null
    }

    private suspend fun ensureEngine(): Engine {
        val file = activeModelFile()
        validateModelFile(file)?.let { throw IllegalStateException(it) }
        val wanted = runtime.backend()
        val path = file.absolutePath
        val wantedSpec = settingsCall { runtime.speculative() } ?: SpeculativeMode.OFF
        engine?.let {
            if (requestedBackend == wanted && loadedPath == path && !SpeculativePolicy.needsReload(requestedSpeculative, wantedSpec)) return it
            closeEngine()
        }
        val npuKey = if (wanted == GemmaBackend.NPU) GemmaNpu.failureKey(file.name, file.length(), runtime.buildFingerprint) else null
        val storedNpuKey = if (npuKey != null) settingsCall { runtime.npuFailedKey() } else null
        val skipNpu = npuKey != null && GemmaNpu.skipNpu(wanted, storedNpuKey, npuKey)
        val first = if (skipNpu) GemmaBackend.GPU else wanted
        val loadStart = System.nanoTime()
        _state.value = "Loading ${file.name} on $first..."
        var npuFailed = false
        val result = try {
            withContext(Dispatchers.Default) {
                try {
                    Loaded(initEngine(file, backendFor(first), first, wantedSpec), first, null, if (skipNpu) GemmaNpu.SKIPPED_NOTE else null)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    var reason = friendlyError(t, first)
                    var gpuLoaded: Loaded? = null
                    if (first == GemmaBackend.NPU) {
                        npuFailed = GemmaFailure.classify(t, first).rememberForNpu
                        _state.value = "Loading on GPU (NPU failed: $reason)"
                        try {
                            gpuLoaded = Loaded(initEngine(file, backendFor(GemmaBackend.GPU), GemmaBackend.GPU, wantedSpec), GemmaBackend.GPU, null, "fallback from NPU: $reason")
                        } catch (gpuErr: Throwable) {
                            if (gpuErr is CancellationException) throw gpuErr
                            reason = "$reason; GPU: ${friendlyError(gpuErr, GemmaBackend.GPU)}"
                        }
                    }
                    gpuLoaded ?: run {
                        _state.value = "Loading on CPU ($first failed: $reason)..."
                        val cpuReason = if (skipNpu) "${GemmaNpu.SKIPPED_NOTE}; GPU: $reason" else reason
                        try {
                            Loaded(initEngine(file, Backend.CPU(), null, wantedSpec), null, cpuReason, null)
                        } catch (cpuErr: Throwable) {
                            if (cpuErr is CancellationException) throw cpuErr
                            throw IllegalStateException(
                                "LiteRT-LM failed on $first ($reason) and CPU fallback (${friendlyError(cpuErr, null)})",
                                cpuErr,
                            )
                        }
                    }
                }
            }
        } finally {
            if (npuFailed && npuKey != null) withContext(NonCancellable) { settingsCall { runtime.setNpuFailedKey(npuKey) } }
        }
        if (result.backend == GemmaBackend.NPU && storedNpuKey != null) settingsCall { runtime.setNpuFailedKey(null) }
        engine = result.engine
        engineBackend = result.backend
        requestedBackend = wanted
        requestedSpeculative = wantedSpec
        loadedSpeculative = lastInitSpeculative
        loadedPath = path
        loadedWindow = lastInitWindow
        fallbackReason = result.cpuReason
        _state.value = GemmaNpu.readyState(wanted, result.backend, result.cpuReason, result.note, loadedSpeculative)
        turnLoadMs = (System.nanoTime() - loadStart) / 1_000_000
        return result.engine
    }

    private suspend fun <T> settingsCall(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private class Loaded(val engine: Engine, val backend: GemmaBackend?, val cpuReason: String?, val note: String?)

    private fun initEngine(file: File, backend: Backend, on: GemmaBackend?, mode: SpeculativeMode): Engine {
        val loaded = GemmaWindow.load { window ->
            if (window != GemmaWindow.FULL) {
                Log.w(TAG, "init at ${GemmaWindow.FULL} tokens failed on ${on ?: "CPU"}; retrying at $window")
                _state.value = "Retrying ${file.name} on ${on ?: "CPU"} at $window tokens"
            }
            initEngineAt(file, backend, on, mode, window)
        }
        lastInitWindow = loaded.window
        return loaded.value
    }

    private fun initEngineAt(file: File, backend: Backend, on: GemmaBackend?, mode: SpeculativeMode, window: Int): Engine {
        val decision = SpeculativePolicy.effective(mode, on)
        val skipped = decision.enabled && speculativeFailures.blocked(mode, file.absolutePath, on)
        val flagOn = decision.enabled && !skipped && GemmaSpeculativeFlag.apply(true)
        if (!flagOn) GemmaSpeculativeFlag.apply(false)
        Log.d(TAG, "speculative decoding ${if (flagOn) "on" else "off"} (${if (skipped) "unavailable for this model and backend" else if (decision.enabled && !flagOn) "flag unavailable" else decision.reason})")
        try {
            val engine = buildEngine(file, backend, window)
            lastInitSpeculative = flagOn
            return engine
        } catch (t: Throwable) {
            if (t is CancellationException || !SpeculativePolicy.retryWithoutFlag(flagOn)) throw t
            Log.w(TAG, "speculative decoding unavailable (${t.message}); retrying without it and not trying again for this model and backend")
            speculativeFailures.remember(file.absolutePath, on)
            GemmaSpeculativeFlag.apply(false)
            val engine = buildEngine(file, backend, window)
            lastInitSpeculative = false
            return engine
        }
    }

    private fun buildEngine(file: File, backend: Backend, window: Int): Engine {
        val candidate = Engine(
            EngineConfig(
                modelPath = file.absolutePath,
                backend = backend,
                maxNumTokens = window,
                cacheDir = runtime.cacheDir,
            ),
        )
        try {
            candidate.initialize()
            return candidate
        } catch (t: Throwable) {
            runCatching { candidate.close() }
            throw t
        }
    }

    private fun backendFor(b: GemmaBackend): Backend = when (b) {
        GemmaBackend.GPU -> Backend.GPU()
        GemmaBackend.NPU -> Backend.NPU(nativeLibraryDir = runtime.nativeLibraryDir)
    }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = stream(history, tools, TurnContext())

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = channelFlow {
        val lastUserIdx = history.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) { send(ChatEvent.Error("LiteRT-LM: no user message")); return@channelFlow }
        val binding = ToolBinding.forGemma(tools)
        val streamJob = coroutineContext.job
        runtime.beforeLoad()
        foregroundLock {
            turnLoadMs = null
            val (eng, loadedOn, modelPath) = lock.withLock { Triple(ensureEngine(), engineBackend, loadedPath) }
            val options = (turn.options ?: optionsProvider()).cappedAt(turn.maxTokens).withThinking(turn.thinking).clamped()
            val window = GemmaWindow.turnWindow(loadedWindow, options.maxTokens)
            val sysText = systemText(history, binding.bound)
            val key = turn.conversationId?.let {
                ConversationReuse.Key(it, modelPath.orEmpty(), loadedOn?.name ?: "CPU", sysText, binding.bound.map { t -> t.name }, options.toString(), loadedSpeculative)
            }
            val backendAllowsReuse = loadedOn != GemmaBackend.NPU
            val kept = live
            val decision = ConversationReuse.decide(
                liveKey = kept?.key,
                liveSeen = kept?.seen.orEmpty(),
                liveTokens = kept?.tokens ?: 0,
                key = key,
                history = history,
                trimmed = turn.trimmed,
                backendAllowsReuse = backendAllowsReuse,
                inputBudget = window.inputBudget,
            )
            val conv: Live
            if (decision is ConversationReuse.Decision.Continue && kept != null) {
                conv = kept
                reuseCount++
            } else {
                closeLive()
                rebuildCount++
                conv = openConversation(eng, history, lastUserIdx, sysText, binding, options, window, loadedOn, key, turn.toolBudget)
            }
            Log.d(TAG, "conversation ${if (conv === kept) "reused" else "rebuilt"} (reused $reuseCount, rebuilt $rebuildCount)")
            conv.dispatch.useBudget(turn.toolBudget)
            conv.relay.onEvent = { ev ->
                if (ev is ChatEvent.ToolCall) LastTurn.update { r -> r.copy(toolCalls = r.toolCalls + "${ev.name} ${ev.argumentsJson}") }
                if (ev is ChatEvent.ToolResult) conv.tokens += ContextBudget.estimate(ContextBudget.capToolResult(ev.output))
                send(ev)
            }
            conv.relay.active = { streamJob.isActive }
            val userText = history[lastUserIdx].content
            conv.build?.let { b ->
                LastTurn.put(LastTurn.Record("LiteRT-LM", modelPath?.substringAfterLast('/').orEmpty(), loadedOn?.name ?: "CPU", conv === kept, conv.turnsSinceBuild, b, userText))
            }
            val turnStart = SystemClock.elapsedRealtime()
            var firstTokenAt = 0L
            var firstEventAt = 0L
            val reply = StringBuilder()
            val thinking = StringBuilder()
            var finished = false
            try {
                conv.send(userText)
                    .stallGuard(FIRST_TEXT_TIMEOUT_MS, IDLE_TIMEOUT_MS, TOTAL_TIMEOUT_MS, SystemClock::elapsedRealtime)
                    .collect { events ->
                        currentCoroutineContext().ensureActive()
                        for (event in events) {
                            when (event) {
                                is ChatEvent.Token -> {
                                    if (firstTokenAt == 0L) firstTokenAt = SystemClock.elapsedRealtime()
                                    if (firstEventAt == 0L) firstEventAt = firstTokenAt
                                    reply.append(event.text)
                                }
                                is ChatEvent.Thinking -> {
                                    if (firstEventAt == 0L) firstEventAt = SystemClock.elapsedRealtime()
                                    thinking.append(event.text)
                                }
                                else -> {}
                            }
                            send(event)
                        }
                    }
                finished = true
            } catch (t: StreamStalledException) {
                currentCoroutineContext().ensureActive()
                send(ChatEvent.Error(stallMessage(t), t))
                return@channelFlow
            } finally {
                conv.relay.active = { false }
                conv.relay.onEvent = {}
                withContext(NonCancellable + Dispatchers.IO) {
                    val replyText = reply.toString()
                    val thinkingText = thinking.toString()
                    LastTurn.update { r -> r.copy(reply = replyText, thinkingText = thinkingText, finished = finished) }
                    logSpeed(replyText, thinkingText, turnStart, firstEventAt, firstTokenAt, loadedOn)
                    val keep = ConversationReuse.keepAfterTurn(
                        hasConversationId = key != null,
                        backendAllowsReuse = backendAllowsReuse,
                        trimmed = turn.trimmed,
                        finished = finished,
                        reply = replyText,
                        outputTokens = ContextBudget.estimate(replyText) + ContextBudget.estimate(thinkingText),
                        outputCap = ContextBudget.outputCap(options.maxTokens, window.totalTokens),
                    )
                    if (keep) {
                        conv.seen = conv.seen + ConversationReuse.fingerprint(history[lastUserIdx]) +
                            ConversationReuse.fingerprint(ChatMsg(Role.ASSISTANT, replyText))
                        conv.tokens += ConversationReuse.turnTokens(history[lastUserIdx], replyText, thinkingText)
                        conv.turnsSinceBuild++
                        live = conv
                    } else {
                        if (!finished) runCatching { conv.cancel() }
                        runCatching { conv.close() }
                        if (live === conv) live = null
                    }
                }
            }
        }
        send(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error("LiteRT-LM: ${friendlyError(e, requestedBackend ?: runCatching { runtime.backend() }.getOrNull())}", e))
    }.flowOn(Dispatchers.Default)

    private fun logSpeed(reply: String, thinking: String, start: Long, firstEventAt: Long, firstTokenAt: Long, loadedOn: GemmaBackend?) {
        if (firstEventAt == 0L) return
        val end = SystemClock.elapsedRealtime()
        val replyTokens = ContextBudget.estimate(reply)
        val thinkingTokens = ContextBudget.estimate(thinking)
        val rate = SpeculativePolicy.tokensPerSecond(replyTokens + thinkingTokens, end - firstEventAt)
        val rateText = rate?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "n/a"
        val ttft = if (firstTokenAt == 0L) "n/a" else "${firstTokenAt - start} ms"
        Log.d(TAG, "turn speed: ~$replyTokens reply + ~$thinkingTokens thinking tokens, $rateText tok/s, first token $ttft, total ${end - start} ms, backend ${loadedOn?.name ?: "CPU"}, speculative $loadedSpeculative")
    }

    private fun openConversation(
        eng: Engine,
        history: List<ChatMsg>,
        lastUserIdx: Int,
        sysText: String,
        binding: ToolBinding,
        options: GenerationOptions,
        window: ContextBudget.Window,
        loadedOn: GemmaBackend?,
        key: ConversationReuse.Key?,
        toolBudget: ToolCallBudget,
    ): Live {
        val priorTurns = ConversationReuse.turns(history.subList(0, lastUserIdx))
        val prior = priorTurns.map { if (it.role == Role.USER) Message.user(it.content) else Message.model(it.content) }
        val relay = ToolRelay()
        val dispatch = ToolDispatch(binding, toolRunner, onEvent = { relay.onEvent(it) }, idPrefix = "gemma", isActive = { relay.active() }, turnBudget = toolBudget)
        val toolProviders = GemmaToolSet.providers(binding, dispatch)
        val sampler = if (GemmaNpu.samplerAllowed(loadedOn)) samplerConfigFor(options) else null
        val thinking = options.thinking?.let { ThinkingConfig(enableThinking = it) }
        val maxOut = ContextBudget.outputCap(options.maxTokens, window.totalTokens)
        val config = if (sysText.isEmpty()) {
            ConversationConfig(
                initialMessages = prior,
                tools = toolProviders,
                samplerConfig = sampler,
                maxOutputToken = maxOut,
                thinkingConfig = thinking,
            )
        } else {
            ConversationConfig(
                systemInstruction = Contents.of(sysText),
                initialMessages = prior,
                tools = toolProviders,
                samplerConfig = sampler,
                maxOutputToken = maxOut,
                thinkingConfig = thinking,
            )
        }
        val conversation = eng.createConversation(config)
        val built = LastTurn.Build(
            systemText = sysText,
            earlier = priorTurns.map { (if (it.role == Role.USER) "user" else "model") to it.content },
            tools = binding.bound.map { it.name },
            thinking = options.thinking,
            maxOutputTokens = maxOut,
            sampler = if (sampler == null) "model default"
            else "topK ${options.topK ?: GEMMA_TOP_K}, topP ${options.topP ?: GEMMA_TOP_P}, temperature ${options.temperature ?: GEMMA_TEMPERATURE}, seed ${options.seed ?: 0}",
        )
        return Live(
            key = key,
            relay = relay,
            dispatch = dispatch,
            send = { text ->
                conversation.sendMessageAsync(text).map { msg ->
                    val t = msg.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    LocalStream.events(t, msg.channels)
                }
            },
            cancel = { conversation.cancelProcess() },
            close = { conversation.close() },
        ).also {
            it.seen = priorTurns.map(ConversationReuse::fingerprint)
            it.build = built
            it.tokens = ContextBudget.estimate(sysText) + ContextBudget.MESSAGE_OVERHEAD + ContextBudget.estimate(priorTurns)
        }
    }

    private val foregroundWaiting = MutableStateFlow(0)

    private suspend inline fun <T> foregroundLock(action: () -> T): T {
        foregroundWaiting.update { it + 1 }
        try {
            convLock.lock()
        } finally {
            foregroundWaiting.update { it - 1 }
        }
        try {
            return action()
        } finally {
            convLock.unlock()
        }
    }

    @Volatile var backgroundRefusal: String? = null
        private set

    suspend fun background(prompt: String, maxTokens: Int, admit: (contextTokens: Int) -> String? = { null }): String? {
        if (engine == null || foregroundWaiting.value > 0) return null
        if (!convLock.tryLock()) return null
        try {
            val eng = lock.withLock { engine } ?: return null
            if (foregroundWaiting.value > 0) return null
            val memory = runCatching { admit(contextTokens) }.getOrElse { "check failed: ${it.javaClass.simpleName}" }
            if (memory != null) {
                backgroundRefusal = "memory: $memory"
                return null
            }
            val conv = try {
                eng.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of("You are a careful note-taker. Answer only in the format asked."),
                        maxOutputToken = maxTokens,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                backgroundRefusal = t.message ?: t.javaClass.simpleName
                return null
            }
            backgroundRefusal = null
            val out = StringBuilder()
            val yielded = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                coroutineScope {
                    val watcher = launch {
                        foregroundWaiting.first { it > 0 }
                        yielded.set(true)
                        runCatching { conv.cancelProcess() }
                    }
                    try {
                        withContext(Dispatchers.IO) {
                            conv.sendMessageAsync(prompt).collect { msg ->
                                out.append(msg.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text })
                            }
                        }
                    } finally {
                        watcher.cancel()
                    }
                }
            } catch (e: CancellationException) {
                runCatching { conv.cancelProcess() }
                if (yielded.get() && currentCoroutineContext().isActive) return null
                throw e
            } catch (t: Throwable) {
                if (!yielded.get()) backgroundRefusal = "failed: ${t.message?.take(80) ?: t.javaClass.simpleName}"
                return null
            } finally {
                withContext(NonCancellable) { runCatching { conv.close() } }
            }
            return if (yielded.get()) null else out.toString().trim().ifEmpty { null }
        } finally {
            convLock.unlock()
        }
    }

    private fun closeLive() {
        live?.let { runCatching { it.close() } }
        live = null
    }

    private class ToolRelay {
        @Volatile var onEvent: suspend (ChatEvent) -> Unit = {}
        @Volatile var active: () -> Boolean = { false }
    }

    private class Live(
        val key: ConversationReuse.Key?,
        val relay: ToolRelay,
        val dispatch: ToolDispatch,
        val send: (String) -> Flow<List<ChatEvent>>,
        val cancel: () -> Unit,
        val close: () -> Unit,
    ) {
        var seen: List<Long> = emptyList()
        var build: LastTurn.Build? = null
        var turnsSinceBuild: Int = 0
        @Volatile var tokens: Int = 0
    }

    override fun systemOverhead(history: List<ChatMsg>, tools: List<ToolSpec>): String =
        systemOverheadText(history, tools, identityProvider())

    private fun systemText(history: List<ChatMsg>, tools: List<ToolSpec>): String {
        val base = LocalPrompt.system(history, identityProvider())
        return LocalPrompt.withToolRule(base, toolRule(tools), toolsOffered = tools.isNotEmpty())
    }

    private fun samplerConfigFor(o: GenerationOptions): SamplerConfig? =
        if (o.temperature == null && o.topP == null && o.topK == null && o.seed == null) null
        else SamplerConfig(
            topK = o.topK ?: GEMMA_TOP_K,
            topP = o.topP ?: GEMMA_TOP_P,
            temperature = o.temperature ?: GEMMA_TEMPERATURE,
            seed = o.seed ?: 0,
        )

    internal companion object {
        const val GEMMA_TOP_K = 64
        const val GEMMA_TOP_P = 0.95
        const val GEMMA_TEMPERATURE = 1.0
        const val TOOL_RULE = "Use the provided tools when they help; never claim a tool ran if it was declined or was never called. " +
            "Call the remember tool only when the user tells you something to save (for example, phrases starting with \"remember that\"), and never say it is saved unless the tool ran. " +
            "To answer what you know about the user, use the notes above or the recall tool; never call remember to answer a question."
        const val NO_WEB_RULE = "You have no web access in this chat. If asked to search or look something up online, say the web is off here " +
            "(Private mode turns it off) and answer from what you know. Never say you tried a search or that a search tool failed."
        fun systemOverheadText(history: List<ChatMsg>, tools: List<ToolSpec>, identityLine: String): String =
            LocalPrompt.withToolRule(LocalPrompt.defaultSystem(history, identityLine), toolRule(tools), toolsOffered = tools.isNotEmpty())

        private fun toolRule(tools: List<ToolSpec>): String {
            if (tools.isEmpty()) return ""
            val web = tools.any { it.name == LocalTools.WEB_SEARCH || it.name == LocalTools.FETCH_URL }
            return if (web) TOOL_RULE else "$TOOL_RULE $NO_WEB_RULE"
        }

        const val MIN_MODEL_BYTES = 1_000_000L
        private const val TAG = "GemmaEngine"
        const val FIRST_TEXT_TIMEOUT_MS = 90_000L
        const val IDLE_TIMEOUT_MS = 75_000L
        const val TOTAL_TIMEOUT_MS = 300_000L
        const val MAX_NUM_TOKENS = GemmaWindow.FULL
        private val LITERTLM_MAGIC = byteArrayOf(0x4C, 0x49, 0x54, 0x45, 0x52, 0x54, 0x4C, 0x4D)

        fun stallMessage(e: StreamStalledException): String = when (e.kind) {
            StreamStalledException.Kind.FIRST -> "LiteRT-LM: no output within ${FIRST_TEXT_TIMEOUT_MS / 1000} s"
            StreamStalledException.Kind.IDLE ->
                "LiteRT-LM: no new output for ${IDLE_TIMEOUT_MS / 1000} s (after ${e.afterMs / 1000} s)"
            StreamStalledException.Kind.TOTAL -> "LiteRT-LM: stopped at the ${TOTAL_TIMEOUT_MS / 60_000} min limit"
        }

        fun isValidModelFile(file: File): Boolean = validateModelFile(file) == null

        fun validateModelFile(file: File): String? {
            if (!file.isFile) return "Model file not found"
            if (!file.canRead()) return "Model file is not readable"
            if (LiteRtModels.isNonChatBundle(file)) return "File is a voice or decision bundle, not a chat model"
            val len = file.length()
            if (len < MIN_MODEL_BYTES) return "Model file is empty or truncated ($len bytes)"
            val header = ByteArray(LITERTLM_MAGIC.size)
            val read = try {
                FileInputStream(file).use { it.read(header) }
            } catch (e: Exception) {
                return "Cannot read model header: ${e.message ?: e.javaClass.simpleName}"
            }
            if (read < LITERTLM_MAGIC.size) return "Model file header is truncated"
            if (!header.contentEquals(LITERTLM_MAGIC)) {
                val first = header[0].toInt().toChar()
                return if (first == '<' || first == '{') {
                    "File is not a .litertlm model (looks like HTML/JSON)"
                } else {
                    "Invalid .litertlm file header (corrupt or unsupported format)"
                }
            }
            return null
        }

        fun friendlyError(t: Throwable, backend: GemmaBackend?): String = GemmaFailure.message(t, backend)
    }
}
