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
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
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
    /** Sampling settings for the current chat (#52). */
    private val optionsProvider: () -> GenerationOptions = { GenerationOptions() },
    /** The identity line from Settings, read for each reply; blank means none. */
    private val identityProvider: () -> String = { LocalPrompt.DEFAULT_IDENTITY },
) : ChatEngine {
    /** Paths and settings from the platform, so the engine holds no Context or SettingsRepository. */
    class Runtime(
        /** The active .litertlm file, read on each load and check, so a model switch takes effect (#113). */
        val modelFile: suspend () -> File,
        val cacheDir: String,
        val nativeLibraryDir: String,
        /** Read each time the engine (re)loads, so a backend change in Settings takes effect. */
        val backend: suspend () -> GemmaBackend,
        /** Speculative decoding setting (#148), read on each load; a change forces a reload. */
        val speculative: suspend () -> SpeculativeMode = { SpeculativeMode.DEFAULT },
        /**
         * Called before a load, with none of this engine's locks held, so the EngineCoordinator can
         * release the other heavy local engine first (also under Auto and fallback).
         */
        val beforeLoad: suspend () -> Unit = {},
        /** The stored NPU failure key (#146), or null; see [GemmaNpu.failureKey]. */
        val npuFailedKey: suspend () -> String? = { null },
        /** Stores (or with null clears) the NPU failure key. */
        val setNpuFailedKey: suspend (String?) -> Unit = {},
        /** Build.FINGERPRINT, part of the NPU failure key, so an OS update tries NPU again. */
        val buildFingerprint: String = "",
    )

    override val id: EngineId = EngineId.GEMMA

    /** The .litertlm file the next load uses (it may not exist). */
    suspend fun activeModelFile(): File = runtime.modelFile()

    /**
     * Guards [engine], [engineBackend] and the other load state.
     *
     * [convLock] allows at most one conversation per native Engine and is held until that
     * conversation's non-cancellable cleanup has finished (#86: the Router no longer waits for an
     * abandoned stream to shut down). Anything that closes the Engine takes it too, so the Engine is
     * never closed under a live conversation.
     *
     * Lock order: [convLock] first, then [lock]. [lock] is never held while waiting for [convLock].
     * Waiting for [convLock] is cancellable.
     */
    private val convLock = Mutex()
    private val lock = Mutex()
    @Volatile private var engine: Engine? = null
    /** Backend the loaded engine runs on; null when it is on the internal CPU safety fallback. */
    private var engineBackend: GemmaBackend? = null
    private var requestedBackend: GemmaBackend? = null
    /** The speculative setting [engine] was loaded for; a different setting forces a reload (#148). */
    private var requestedSpeculative: SpeculativeMode? = null
    /** Speculative mode actually applied to the loaded engine; part of the reuse key. */
    private var loadedSpeculative: SpeculativeMode = SpeculativeMode.OFF
    private val speculativeFailures = SpeculativeFailureMemory()
    /** Absolute path of the file [engine] was loaded from; a different active file forces a reload. */
    private var loadedPath: String? = null
    @Volatile private var fallbackReason: String? = null
    /** The chat conversation kept between turns (#142); guarded by [convLock]. */
    private var live: Live? = null
    private var reuseCount = 0
    private var rebuildCount = 0

    /**
     * True while the loaded engine runs on the internal CPU safety fallback (GPU or NPU failed to
     * initialise). A plain volatile read: no lock, so the Router's decide step never blocks on it.
     * False before the first load and after a reload; the wait for such a run is set by [dev.lattice.edge.router.FallbackWaits].
     */
    val onCpuFallback: Boolean get() = fallbackReason != null

    /** True while a model is loaded (a hint read outside the locks; dreaming releases only what it loaded). */
    val isLoaded: Boolean get() = engine != null

    private val _state = MutableStateFlow("Not loaded")
    val state: StateFlow<String> = _state.asStateFlow()

    /** Window the last init used: [GemmaWindow.FULL], or [GemmaWindow.REDUCED] after a retry (PR 249 M1). */
    @Volatile private var lastInitWindow = MAX_NUM_TOKENS
    /**
     * Window of the loaded engine. Before the first load, and after every close, it is the smaller rung:
     * the Router fits the prompt before the load, so it must not assume a window the engine may not hold.
     */
    @Volatile private var loadedWindow = GemmaWindow.UNLOADED

    /** The window the Router fits history to (#143): the one that actually loaded. */
    override val contextTokens: Int get() = loadedWindow

    /** Load time of the latest turn's model load, or null when the turn reused a loaded engine (#144). */
    @Volatile private var turnLoadMs: Long? = null
    override val lastLoadMs: Long? get() = turnLoadMs

    override val replyTokens: Int? get() = optionsProvider().clamped().maxTokens

    override suspend fun available(): Boolean = isValidModelFile(activeModelFile())

    /** Loads the model (up to ~10 s) off the main thread so the first reply is fast. */
    suspend fun warmUp() {
        load()
    }

    /**
     * Loads the active model like [warmUp] and returns null when it is loaded, or the reason it is
     * not (also shown in [state]), so a model switch can go back to the last working model (#263).
     */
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

    /**
     * Times [runs] runs of LiteRT-LM's own benchmark on the active model and backend (#144). The chat
     * engine is closed first because the benchmark loads its own copy of the model. Null when the
     * model file is missing or invalid. Stops early when cancelled; a failed run throws.
     */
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

    /** Frees native memory; also required before replacing the model file. */
    suspend fun release() = foregroundLock { lock.withLock {
        closeEngine()
        _state.value = "Not loaded"
    } }

    /**
     * Releases native resources and deletes [file] (plus any partial download) from disk. Only that
     * one file is removed; the caller clears or moves the active path afterwards.
     */
    suspend fun deleteModel(file: File): Boolean = foregroundLock { lock.withLock {
        closeEngine()
        val partFile = File(file.parentFile, "${file.name}.part")
        if (partFile.exists()) runCatching { partFile.delete() }
        val deleted = if (file.exists()) runCatching { file.delete() }.getOrDefault(false) else true
        _state.value = if (!file.exists()) "Not loaded" else "Delete failed"
        deleted && !file.exists()
    } }

    /** Closes the loaded engine, if any. Callers hold [convLock] and [lock]. */
    private fun closeEngine() {
        // Never close the Engine under a live conversation.
        closeLive()
        engine?.let { runCatching { it.close() } }
        engine = null
        engineBackend = null
        requestedBackend = null
        requestedSpeculative = null
        loadedSpeculative = SpeculativeMode.OFF
        loadedPath = null
        // A later load may fall back to the smaller window; until it reports, budget for the smaller one.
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
            // Same backend and same file: keep it. Otherwise release before loading the new one (#113).
            if (requestedBackend == wanted && loadedPath == path && !SpeculativePolicy.needsReload(requestedSpeculative, wantedSpec)) return it
            closeEngine()
        }
        // NPU init failures are remembered per file and system build (#146): skip straight to GPU.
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
                    val init = initEngine(file, backendFor(first), first, wantedSpec)
                    Loaded(init.engine, first, null, if (skipNpu) GemmaNpu.SKIPPED_NOTE else null, init.speculative)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    var reason = friendlyError(t, first)
                    var gpuLoaded: Loaded? = null
                    if (first == GemmaBackend.NPU) {
                        // An NPU failure tries GPU first; that is not the slow CPU path [onCpuFallback] reports.
                        // Only a lasting failure (firmware, plugin, driver, unsupported) is remembered;
                        // out of memory and other errors may pass, so NPU is tried again next load.
                        npuFailed = GemmaFailure.classify(t, first).rememberForNpu
                        _state.value = "Loading on GPU (NPU failed: $reason)"
                        try {
                            val init = initEngine(file, backendFor(GemmaBackend.GPU), GemmaBackend.GPU, wantedSpec)
                            gpuLoaded = Loaded(init.engine, GemmaBackend.GPU, null, "fallback from NPU: $reason", init.speculative)
                        } catch (gpuErr: Throwable) {
                            if (gpuErr is CancellationException) throw gpuErr
                            reason = "$reason; GPU: ${friendlyError(gpuErr, GemmaBackend.GPU)}"
                        }
                    }
                    // CPU is no longer a user choice (#68), but a GPU/NPU init failure is still recoverable:
                    // load on CPU rather than turn it into a hard error, so the Router's fallback is not needed.
                    gpuLoaded ?: run {
                        _state.value = "Loading on CPU ($first failed: $reason)..."
                        // Keep the "NPU skipped" note when GPU was only tried because of it.
                        val cpuReason = if (skipNpu) "${GemmaNpu.SKIPPED_NOTE}; GPU: $reason" else reason
                        try {
                            val init = initEngine(file, Backend.CPU(), null, wantedSpec)
                            Loaded(init.engine, null, cpuReason, null, init.speculative)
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
            // NonCancellable: a load cancelled after NPU failed still records the failure.
            if (npuFailed && npuKey != null) withContext(NonCancellable) { settingsCall { runtime.setNpuFailedKey(npuKey) } }
        }
        // NPU worked: a key left from another file or system build is stale.
        if (result.backend == GemmaBackend.NPU && storedNpuKey != null) settingsCall { runtime.setNpuFailedKey(null) }
        engine = result.engine
        engineBackend = result.backend
        requestedBackend = wanted
        requestedSpeculative = wantedSpec
        loadedSpeculative = result.speculative
        loadedPath = path
        loadedWindow = lastInitWindow
        fallbackReason = result.cpuReason
        _state.value = GemmaNpu.readyState(wanted, result.backend, result.cpuReason, result.note, loadedSpeculative)
        turnLoadMs = (System.nanoTime() - loadStart) / 1_000_000
        return result.engine
    }

    /** Runs a settings read or write; a failure gives null, a cancellation is rethrown. */
    private suspend fun <T> settingsCall(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * One load's outcome. [backend] null = the CPU safety fallback, with [cpuReason]; [note] says why
     * a GPU engine runs instead of the NPU one asked for (skipped or failed).
     */
    private data class InitResult(val engine: Engine, val speculative: SpeculativeMode)

    private class Loaded(
        val engine: Engine,
        val backend: GemmaBackend?,
        val cpuReason: String?,
        val note: String?,
        val speculative: SpeculativeMode,
    )

    /**
     * Builds and initialises an Engine. Speculative decoding is passed through EngineConfig, per
     * LiteRT-LM 0.21.0 (the old process-global flag is deprecated). A failed attempt with speculation
     * on is retried once with it off unless the failure is a memory/KV-cache OOM, so the window
     * ladder tries the smaller window with speculation still enabled before poisoning this pair.
     */
    private fun initEngine(file: File, backend: Backend, on: GemmaBackend?, mode: SpeculativeMode): InitResult {
        // Retry once at the smaller window on this backend before the caller moves on (PR 249 M1).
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

    private fun initEngineAt(file: File, backend: Backend, on: GemmaBackend?, mode: SpeculativeMode, window: Int): InitResult {
        val decision = SpeculativePolicy.effective(mode, on)
        val skipped = decision.enabled && speculativeFailures.blocked(mode, file.absolutePath, on)
        val applied = if (decision.enabled && !skipped) decision.mode else SpeculativeMode.OFF
        Log.d(TAG, "speculative decoding ${applied.name.lowercase()} (${if (skipped) "unavailable for this model and backend" else decision.reason})")
        try {
            val engine = buildEngine(file, backend, window, applied)
            return InitResult(engine, applied)
        } catch (t: Throwable) {
            if (t is CancellationException || t is VirtualMachineError || !SpeculativePolicy.retryWithoutSpeculation(applied, t, on)) throw t
            Log.w(TAG, "speculative decoding unavailable (${t.message}); retrying without it and not trying again for this model and backend")
            speculativeFailures.remember(file.absolutePath, on)
            val engine = buildEngine(file, backend, window, SpeculativeMode.OFF)
            return InitResult(engine, SpeculativeMode.OFF)
        }
    }

    private fun buildEngine(file: File, backend: Backend, window: Int, speculative: SpeculativeMode): Engine {
        val candidate = Engine(
            EngineConfig(
                modelPath = file.absolutePath,
                backend = backend,
                // Caps input + output tokens so the KV cache cannot grow past what the phone can hold (#33).
                maxNumTokens = window,
                cacheDir = runtime.cacheDir,
                speculativeDecodingConfig = speculativeConfig(speculative),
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

    /**
     * Streams one reply. With a [TurnContext.conversationId] the conversation is kept after a clean
     * finish and the next turn of that chat sends only its new USER message when
     * [ConversationReuse.decide] allows it (#142); otherwise a new conversation is built from the whole
     * history, as before. Any other turn (keyboard, another chat, changed settings) closes the kept one
     * first: one conversation per native Engine.
     */
    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = channelFlow {
        val lastUserIdx = history.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) { send(ChatEvent.Error("LiteRT-LM: no user message")); return@channelFlow }
        val binding = ToolBinding.forGemma(tools)
        // The tool thread checks the stream job, so no tool starts after Stop.
        val streamJob = coroutineContext.job
        // Mutual exclusion with GGUF before any load, outside this engine's locks (see [Runtime.beforeLoad]).
        runtime.beforeLoad()
        // One chat conversation per native Engine, held through the cleanup below (see [convLock]). A user
        // cancel while waiting here exits before any conversation is touched, so nothing is cancelled twice.
        // [foregroundLock] also tells a running background job ([background]) to step aside at once.
        foregroundLock {
            turnLoadMs = null
            val (eng, loadedOn, modelPath) = lock.withLock { Triple(ensureEngine(), engineBackend, loadedPath) }
            val options = (turn.options ?: optionsProvider()).cappedAt(turn.maxTokens).withThinking(turn.thinking).clamped()
            // The window this engine actually loaded, not the full ladder value: after a 4096 fallback,
            // the reuse check and the output cap must fit 4096.
            val window = GemmaWindow.turnWindow(loadedWindow, options.maxTokens)
            val sysText = systemText(history, binding.bound)
            val key = turn.conversationId?.let {
                ConversationReuse.Key(it, modelPath.orEmpty(), loadedOn?.name ?: "CPU", sysText, binding.bound.map { t -> t.name }, options.toString(), loadedSpeculative)
            }
            // NPU rebuilds every turn until a device check shows reuse is safe there.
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
            // A kept conversation keeps its tool provider, so give its dispatcher this turn's shared budget.
            conv.dispatch.useBudget(turn.toolBudget)
            // Tool calls in this turn report to this stream (the conversation's tools outlive it).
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
            // Thinking text is decoded into the conversation too, so it counts toward what a kept one holds.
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
                        // Kept for the chat's next turn: what it has seen is the stored history plus this reply.
                        conv.seen = conv.seen + ConversationReuse.fingerprint(history[lastUserIdx]) +
                            ConversationReuse.fingerprint(ChatMsg(Role.ASSISTANT, replyText))
                        conv.tokens += ConversationReuse.turnTokens(history[lastUserIdx], replyText, thinkingText)
                        conv.turnsSinceBuild++
                        live = conv
                    } else {
                        // The Flow form of sendMessageAsync ends with awaitClose {}, which does not stop native
                        // decoding. Stop it before close() on timeout, cancel or error (#33).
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

    /**
     * Diagnostic for the phone gate (#148): logcat tag GemmaEngine, one line per turn with the
     * estimated decode speed (from the first thinking or reply event) and time to first reply token, tagged with the speculative setting, so on and
     * off runs compare without any UI. Token counts are estimates ([ContextBudget.estimate]).
     */
    private fun logSpeed(reply: String, thinking: String, start: Long, firstEventAt: Long, firstTokenAt: Long, loadedOn: GemmaBackend?) {
        if (firstEventAt == 0L) return
        val end = SystemClock.elapsedRealtime()
        val replyTokens = ContextBudget.estimate(reply)
        val thinkingTokens = ContextBudget.estimate(thinking)
        // The clock starts at the first event, thinking included, so thinking tokens in the count are timed too.
        val rate = SpeculativePolicy.tokensPerSecond(replyTokens + thinkingTokens, end - firstEventAt)
        val rateText = rate?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "n/a"
        val ttft = if (firstTokenAt == 0L) "n/a" else "${firstTokenAt - start} ms"
        Log.d(TAG, "turn speed: ~$replyTokens reply + ~$thinkingTokens thinking tokens, $rateText tok/s, first token $ttft, total ${end - start} ms, backend ${loadedOn?.name ?: "CPU"}, speculative ${loadedSpeculative.name.lowercase()}")
    }

    /** A new conversation from the whole (already fitted) history; the caller holds [convLock] and closed the kept one. */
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
        // LiteRT-LM runs tool calls itself (automatic tool calling) and does not stream them back,
        // so the dispatch reports each call and its result as ChatEvent.ToolCall / ToolResult, through
        // the relay to whichever stream is using the conversation at the time.
        val relay = ToolRelay()
        val dispatch = ToolDispatch(binding, toolRunner, onEvent = { relay.onEvent(it) }, idPrefix = "gemma", isActive = { relay.active() }, turnBudget = toolBudget)
        val toolProviders = GemmaToolSet.providers(binding, dispatch)
        // NPU-compiled models use their built-in sampler (#146); GPU and CPU take the chat's settings.
        val sampler = if (GemmaNpu.samplerAllowed(loadedOn)) samplerConfigFor(options) else null
        val thinking = options.thinking?.let { ThinkingConfig(enableThinking = it) }
        // A set Max tokens is held to at most half the window, and never raised above the user's value.
        val maxOut = ContextBudget.outputCap(options.maxTokens, window.totalTokens)
        // A blank identity line with no SYSTEM text, memory or tools means no system instruction, so
        // the argument is left out (it has a default) instead of sending an empty Contents.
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

    /** Chat turns, loads and releases waiting for [convLock]; a background job stops generating as soon as this is above 0. */
    // A flow, not a counter, so a background job in native prefill (no token yet) is cancelled the moment one
    // arrives (Gemini audit 2026-12-17 finding 2), not only when its next token is emitted.
    private val foregroundWaiting = MutableStateFlow(0)

    /** [convLock] for a chat turn, a load or a release: counted in [foregroundWaiting] while it waits, so background work yields. */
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

    /** Why the last background job could not open its conversation, for the Debug measurement; null after one that could. */
    @Volatile var backgroundRefusal: String? = null
        private set

    /**
     * Background work on the weights already loaded for chat (Chi 2026-12-17: one model for chatting, one in
     * the background for compression and memory formation). Opens a second, tool-free Conversation on the same
     * Engine, so the weights are shared and only its own KV cache is added; the kept chat conversation stays.
     * LiteRT-LM decodes one conversation at a time per Engine, so this runs under [convLock], in the gaps
     * between turns, and steps aside (cancelProcess, null) the moment a chat turn asks for the lock.
     *
     * Null when no model is loaded (this never loads one, so #145's load check and idle unload are untouched:
     * background work never marks the model as used), a chat turn is waiting, [admit] says the second
     * conversation's memory does not fit, the second conversation is refused ([backgroundRefusal] says why),
     * or it fails. The caller falls back to Gemini Nano. A release (idle unload, memory-pressure shed, model
     * switch or delete) waits through [foregroundLock] like a chat turn, so the job steps aside for it too.
     */
    suspend fun background(prompt: String, maxTokens: Int, admit: (contextTokens: Int) -> String? = { null }): String? {
        if (engine == null || foregroundWaiting.value > 0) return null
        if (!convLock.tryLock()) return null
        try {
            val eng = lock.withLock { engine } ?: return null
            if (foregroundWaiting.value > 0) return null
            // #145: the second conversation's KV cache is new memory; refused when it does not fit (Nano instead).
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
                    // Steps aside at once, in prefill too: cancelProcess as soon as anything waits for the lock.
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
                // A stream ended by our own cancelProcess may surface as a cancellation: that is a yield, not ours.
                if (yielded.get() && currentCoroutineContext().isActive) return null
                throw e
            } catch (t: Throwable) {
                // Gemini audit finding 7: a failure after the conversation opened is recorded, not silent.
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

    /** Closes the kept conversation, if any. Callers hold [convLock]. */
    private fun closeLive() {
        live?.let { runCatching { it.close() } }
        live = null
    }

    /** Where a kept conversation's tool calls report; swapped for each turn's stream. */
    private class ToolRelay {
        @Volatile var onEvent: suspend (ChatEvent) -> Unit = {}
        @Volatile var active: () -> Boolean = { false }
    }

    /** One LiteRT-LM conversation and what it has seen; guarded by [convLock]. */
    private class Live(
        val key: ConversationReuse.Key?,
        val relay: ToolRelay,
        val dispatch: ToolDispatch,
        val send: (String) -> Flow<List<ChatEvent>>,
        val cancel: () -> Unit,
        val close: () -> Unit,
    ) {
        var seen: List<Long> = emptyList()
        /** What this conversation was built with, for Status > Debug "What the model got" (Chi 2026-12-19). */
        var build: LastTurn.Build? = null
        var turnsSinceBuild: Int = 0
        /** Written on the LiteRT tool thread for tool results, read on the stream coroutine. */
        @Volatile var tokens: Int = 0
    }

    /**
     * A SYSTEM message replaces the identity line; the tool rule stays whenever tools are offered.
     * With a blank identity line and no SYSTEM messages or memory, the text is empty (or the tool rule alone).
     */
    private fun systemText(history: List<ChatMsg>, tools: List<ToolSpec>): String {
        val base = LocalPrompt.system(history, identityProvider())
        val web = tools.any { it.name == LocalTools.WEB_SEARCH || it.name == LocalTools.FETCH_URL }
        return LocalPrompt.withToolRule(base, if (web) TOOL_RULE else "$TOOL_RULE $NO_WEB_RULE", toolsOffered = tools.isNotEmpty())
    }

    /**
     * LiteRT-LM needs topK, topP and temperature together, so unset ones take Gemma's published
     * defaults; null when nothing was set keeps the model's own sampler. Repeat penalty and stop
     * strings have no LiteRT-LM setting and are not applied here.
     */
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
        /**
         * Chi 2026-12-19 phone run: "Remember that I'm your creator" got "I remember" with no remember call.
         * The rule now says a remember request must call the tool, and that saying it was saved without a call is wrong.
         */
        const val TOOL_RULE = "Use the provided tools when they help; never claim a tool ran if it was declined or was never called. " +
            "Call the remember tool only when the user tells you something to save (for example, phrases starting with \"remember that\"), and never say it is saved unless the tool ran. " +
            "To answer what you know about the user, use the notes above or the recall tool; never call remember to answer a question."
        /**
         * RCA #5 (Pixel capture 2026-12-19): the model said "I found a search tool but it has an error" with 0 tool calls.
         * When no web tool is offered (Private mode, or search not set up) it must say the web is off, not that a search failed.
         */
        const val NO_WEB_RULE = "You have no web access in this chat. If asked to search or look something up online, say the web is off here " +
            "(Private mode turns it off) and answer from what you know. Never say you tried a search or that a search tool failed."
        const val MIN_MODEL_BYTES = 1_000_000L
        private const val TAG = "GemmaEngine"
        /** A reply may run as long as it keeps producing text (#68, #83); these only catch a stall. */
        const val FIRST_TEXT_TIMEOUT_MS = 90_000L
        /** Longer than the 60 s a tool call may wait for the user's Allow, when the stream is silent. */
        const val IDLE_TIMEOUT_MS = 75_000L
        const val TOTAL_TIMEOUT_MS = 300_000L
        /** EngineConfig.maxNumTokens: input + output tokens per conversation (LiteRT-LM 0.20.1). */
        const val MAX_NUM_TOKENS = GemmaWindow.FULL
        private val LITERTLM_MAGIC = byteArrayOf(0x4C, 0x49, 0x54, 0x45, 0x52, 0x54, 0x4C, 0x4D) // "LITERTLM"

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

        /** The user-facing message for [t]; the classification and its order live in [GemmaFailure] (#146). */
        fun friendlyError(t: Throwable, backend: GemmaBackend?): String = GemmaFailure.message(t, backend)

        /**
         * LiteRT-LM 0.21.0 EngineConfig speculative decoding (MTP) for [mode]. Lenience stays 0,
         * the lossless setting: emitted tokens follow the same distribution as no speculation.
         * OFF returns null so the model and engine use their default (no drafter).
         */
        internal fun speculativeConfig(mode: SpeculativeMode): SpeculativeDecodingConfig? =
            SpeculativePolicy.speculativeConfigSpec(mode)?.let { spec ->
                val litertMode = when (spec.mode) {
                    SpeculativeMode.ON -> SpeculativeDecodingMode.ON
                    SpeculativeMode.ADAPTIVE -> SpeculativeDecodingMode.ADAPTIVE
                    SpeculativeMode.OFF -> return null
                }
                SpeculativeDecodingConfig(mode = litertMode, lenience = spec.lenience)
            }
    }
}
