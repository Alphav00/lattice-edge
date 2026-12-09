package dev.lattice.edge.engine

import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.GemmaToolSet
import dev.lattice.edge.tools.ToolBinding
import dev.lattice.edge.tools.ToolDispatch
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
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
) : ChatEngine {
    /** Paths and settings from the platform, so the engine holds no Context or SettingsRepository. */
    class Runtime(
        /** The active .litertlm file, read on each load and check, so a model switch takes effect (#113). */
        val modelFile: suspend () -> File,
        val cacheDir: String,
        val nativeLibraryDir: String,
        /** Read each time the engine (re)loads, so a backend change in Settings takes effect. */
        val backend: suspend () -> GemmaBackend,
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
    private var engine: Engine? = null
    /** Backend the loaded engine runs on; null when it is on the internal CPU safety fallback. */
    private var engineBackend: GemmaBackend? = null
    private var requestedBackend: GemmaBackend? = null
    /** Absolute path of the file [engine] was loaded from; a different active file forces a reload. */
    private var loadedPath: String? = null
    @Volatile private var fallbackReason: String? = null

    /**
     * True while the loaded engine runs on the internal CPU safety fallback (GPU or NPU failed to
     * initialise). A plain volatile read: no lock, so the Router's decide step never blocks on it.
     * False before the first load and after a reload; the wait for such a run is set by [dev.lattice.edge.router.FallbackWaits].
     */
    val onCpuFallback: Boolean get() = fallbackReason != null

    private val _state = MutableStateFlow("Not loaded")
    val state: StateFlow<String> = _state.asStateFlow()

    override suspend fun available(): Boolean = isValidModelFile(activeModelFile())

    /** Loads the model (up to ~10 s) off the main thread so the first reply is fast. */
    suspend fun warmUp() {
        val file = activeModelFile()
        val invalid = validateModelFile(file)
        if (invalid != null) {
            _state.value = if (!file.isFile) "No model file" else "Invalid model: $invalid"
            return
        }
        try {
            runtime.beforeLoad()
            convLock.withLock { lock.withLock { ensureEngine() } }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _state.value = "Load failed: ${friendlyError(t, null)}"
        }
    }

    /** Frees native memory; also required before replacing the model file. */
    suspend fun release() = convLock.withLock { lock.withLock {
        closeEngine()
        _state.value = "Not loaded"
    } }

    /**
     * Releases native resources and deletes [file] (plus any partial download) from disk. Only that
     * one file is removed; the caller clears or moves the active path afterwards.
     */
    suspend fun deleteModel(file: File): Boolean = convLock.withLock { lock.withLock {
        closeEngine()
        val partFile = File(file.parentFile, "${file.name}.part")
        if (partFile.exists()) runCatching { partFile.delete() }
        val deleted = if (file.exists()) runCatching { file.delete() }.getOrDefault(false) else true
        _state.value = if (!file.exists()) "Not loaded" else "Delete failed"
        deleted && !file.exists()
    } }

    /** Closes the loaded engine, if any. Callers hold [convLock] and [lock]. */
    private fun closeEngine() {
        engine?.let { runCatching { it.close() } }
        engine = null
        engineBackend = null
        requestedBackend = null
        loadedPath = null
        fallbackReason = null
    }

    private suspend fun ensureEngine(): Engine {
        val file = activeModelFile()
        validateModelFile(file)?.let { throw IllegalStateException(it) }
        val wanted = runtime.backend()
        val path = file.absolutePath
        engine?.let {
            // Same backend and same file: keep it. Otherwise release before loading the new one (#113).
            if (requestedBackend == wanted && loadedPath == path) return it
            closeEngine()
        }
        // NPU init failures are remembered per file and system build (#146): skip straight to GPU.
        val npuKey = if (wanted == GemmaBackend.NPU) GemmaNpu.failureKey(file.name, file.length(), runtime.buildFingerprint) else null
        val storedNpuKey = if (npuKey != null) runCatching { runtime.npuFailedKey() }.getOrNull() else null
        val skipNpu = npuKey != null && GemmaNpu.skipNpu(wanted, storedNpuKey, npuKey)
        val first = if (skipNpu) GemmaBackend.GPU else wanted
        _state.value = "Loading ${file.name} on $first..."
        var npuFailed = false
        val result = try {
            withContext(Dispatchers.Default) {
                try {
                    Loaded(initEngine(file, backendFor(first)), first, null, if (skipNpu) GemmaNpu.SKIPPED_NOTE else null)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    var reason = friendlyError(t, first)
                    var gpuLoaded: Loaded? = null
                    if (first == GemmaBackend.NPU) {
                        // An NPU failure tries GPU first; that is not the slow CPU path [onCpuFallback] reports.
                        npuFailed = true
                        _state.value = "Loading on GPU (NPU failed: $reason)"
                        try {
                            gpuLoaded = Loaded(initEngine(file, backendFor(GemmaBackend.GPU)), GemmaBackend.GPU, null, "fallback from NPU: $reason")
                        } catch (gpuErr: Throwable) {
                            if (gpuErr is CancellationException) throw gpuErr
                            reason = "$reason; GPU: ${friendlyError(gpuErr, GemmaBackend.GPU)}"
                        }
                    }
                    // CPU is no longer a user choice (#68), but a GPU/NPU init failure is still recoverable:
                    // load on CPU rather than turn it into a hard error, so the Router's fallback is not needed.
                    gpuLoaded ?: run {
                        _state.value = "Loading on CPU ($first failed: $reason)..."
                        try {
                            Loaded(initEngine(file, Backend.CPU()), null, reason, null)
                        } catch (cpuErr: Throwable) {
                            if (cpuErr is CancellationException) throw cpuErr
                            throw IllegalStateException(
                                "Gemma failed on $first ($reason) and CPU fallback (${friendlyError(cpuErr, null)})",
                                cpuErr,
                            )
                        }
                    }
                }
            }
        } finally {
            if (npuFailed && npuKey != null) runCatching { runtime.setNpuFailedKey(npuKey) }
        }
        // NPU worked: a key left from another file or system build is stale.
        if (result.backend == GemmaBackend.NPU && storedNpuKey != null) runCatching { runtime.setNpuFailedKey(null) }
        engine = result.engine
        engineBackend = result.backend
        requestedBackend = wanted
        loadedPath = path
        fallbackReason = result.cpuReason
        _state.value = GemmaNpu.readyState(wanted, result.backend, result.cpuReason, result.note)
        return result.engine
    }

    /**
     * One load's outcome. [backend] null = the CPU safety fallback, with [cpuReason]; [note] says why
     * a GPU engine runs instead of the NPU one asked for (skipped or failed).
     */
    private class Loaded(val engine: Engine, val backend: GemmaBackend?, val cpuReason: String?, val note: String?)

    private fun initEngine(file: File, backend: Backend): Engine {
        val candidate = Engine(
            EngineConfig(
                modelPath = file.absolutePath,
                backend = backend,
                // Caps input + output tokens so the KV cache cannot grow past what the phone can hold (#33).
                maxNumTokens = MAX_NUM_TOKENS,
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

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = channelFlow {
        val lastUserIdx = history.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) { send(ChatEvent.Error("Gemma: no user message")); return@channelFlow }
        val prior = history.subList(0, lastUserIdx).mapNotNull {
            when (it.role) {
                Role.USER -> Message.user(it.content)
                Role.ASSISTANT -> Message.model(it.content)
                else -> null
            }
        }
        val binding = ToolBinding.forGemma(tools)
        // LiteRT-LM runs tool calls itself (automatic tool calling) and does not stream them back,
        // so the dispatch reports each call and its result as ChatEvent.ToolCall / ToolResult.
        // The tool thread checks the stream job, so no tool starts after Stop.
        val streamJob = coroutineContext.job
        val dispatch = ToolDispatch(binding, toolRunner, onEvent = { send(it) }, idPrefix = "gemma", isActive = { streamJob.isActive })
        // Mutual exclusion with GGUF before any load, outside this engine's locks (see [Runtime.beforeLoad]).
        runtime.beforeLoad()
        // One conversation per native Engine, held through the cleanup below (see [convLock]). A user
        // cancel while waiting here exits before any conversation exists, so nothing is cancelled twice.
        convLock.withLock {
            val (eng, loadedOn) = lock.withLock { ensureEngine() to engineBackend }
            val options = optionsProvider().clamped()
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemText(history, binding.bound)),
                initialMessages = prior,
                tools = GemmaToolSet.providers(binding, dispatch),
                // NPU-compiled models use their built-in sampler (#146); GPU and CPU take the chat's settings.
                samplerConfig = if (GemmaNpu.samplerAllowed(loadedOn)) samplerConfigFor(options) else null,
                maxOutputToken = options.maxTokens,
                thinkingConfig = options.thinking?.let { ThinkingConfig(enableThinking = it) },
            )
            val conversation = eng.createConversation(config)
            var finished = false
            try {
                conversation.sendMessageAsync(history[lastUserIdx].content)
                    .stallGuard(FIRST_TEXT_TIMEOUT_MS, IDLE_TIMEOUT_MS, TOTAL_TIMEOUT_MS, SystemClock::elapsedRealtime)
                    .collect { msg ->
                        currentCoroutineContext().ensureActive()
                        val text = msg.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                        for (event in LocalStream.events(text, msg.channels)) send(event)
                    }
                finished = true
            } catch (t: StreamStalledException) {
                currentCoroutineContext().ensureActive()
                send(ChatEvent.Error(stallMessage(t), t))
                return@channelFlow
            } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                    // The Flow form of sendMessageAsync ends with awaitClose {}, which does not stop native
                    // decoding. Stop it before close() on timeout, cancel or error (#33).
                    if (!finished) runCatching { conversation.cancelProcess() }
                    runCatching { conversation.close() }
                }
            }
        }
        send(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error("Gemma: ${friendlyError(e, requestedBackend ?: runCatching { runtime.backend() }.getOrNull())}", e))
    }.flowOn(Dispatchers.Default)

    /** A SYSTEM message replaces the identity line; the tool rule stays whenever tools are offered. */
    private fun systemText(history: List<ChatMsg>, tools: List<ToolSpec>): String {
        val base = LocalPrompt.system(history, IDENTITY)
        return if (tools.isEmpty()) base else "$base\n\n$TOOL_RULE"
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
        const val IDENTITY = "You are Lattice Edge, Chi's personal assistant running on her phone. Be concise."
        const val TOOL_RULE = "Use the provided tools when they help; never claim a tool ran if it was declined."
        const val MIN_MODEL_BYTES = 1_000_000L
        /** A reply may run as long as it keeps producing text (#68, #83); these only catch a stall. */
        const val FIRST_TEXT_TIMEOUT_MS = 90_000L
        /** Longer than the 60 s a tool call may wait for the user's Allow, when the stream is silent. */
        const val IDLE_TIMEOUT_MS = 75_000L
        const val TOTAL_TIMEOUT_MS = 300_000L
        /** EngineConfig.maxNumTokens: input + output tokens per conversation (LiteRT-LM 0.20.0). */
        const val MAX_NUM_TOKENS = 4096
        private val LITERTLM_MAGIC = byteArrayOf(0x4C, 0x49, 0x54, 0x45, 0x52, 0x54, 0x4C, 0x4D) // "LITERTLM"

        fun stallMessage(e: StreamStalledException): String = when (e.kind) {
            StreamStalledException.Kind.FIRST -> "Gemma: no output within ${FIRST_TEXT_TIMEOUT_MS / 1000} s"
            StreamStalledException.Kind.IDLE ->
                "Gemma: no new output for ${IDLE_TIMEOUT_MS / 1000} s (after ${e.afterMs / 1000} s)"
            StreamStalledException.Kind.TOTAL -> "Gemma: stopped at the ${TOTAL_TIMEOUT_MS / 60_000} min limit"
        }

        fun isValidModelFile(file: File): Boolean = validateModelFile(file) == null

        fun validateModelFile(file: File): String? {
            if (!file.isFile) return "Model file not found"
            if (!file.canRead()) return "Model file is not readable"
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

        fun friendlyError(t: Throwable, backend: GemmaBackend?): String {
            val raw = generateSequence(t) { it.cause }
                .mapNotNull { it.message?.takeIf(String::isNotBlank) ?: it.javaClass.simpleName }
                .joinToString(" | ")
            val lower = raw.lowercase()
            return when {
                t is OutOfMemoryError || "bad_alloc" in lower || "cannot allocate memory" in lower || "out of memory" in lower || "enomem" in lower ->
                    "Not enough memory to load model"
                "opencl" in lower || "cl_device" in lower || "cl_out_of" in lower || "libopencl" in lower ||
                    (backend == GemmaBackend.GPU && (t is UnsatisfiedLinkError || "dlopen" in lower || "jni" in lower || "gpu" in lower)) ->
                    "GPU/OpenCL is unavailable or unsupported on this device"
                // Before the generic NPU branch: an NPU model built for newer EdgeTPU firmware (#146).
                GemmaNpu.isFirmwareMismatch(raw) -> GemmaNpu.FIRMWARE_MESSAGE
                "npu" in lower || "htp" in lower || "qnn" in lower || "hexagon" in lower || "neuron" in lower ||
                    "literttops" in lower || "plugin" in lower ||
                    (backend == GemmaBackend.NPU && (t is UnsatisfiedLinkError || "dlopen" in lower || "jni" in lower || "delegate" in lower)) ->
                    "NPU plugin or driver is unavailable on this device"
                t is UnsatisfiedLinkError || "dlopen failed" in lower || "unsatisfiedlinkerror" in lower ->
                    "Native runtime library failed to load on this device"
                "unsupported or unknown file format" in lower || "invalid_argument" in lower || "flatbuffer" in lower ||
                    "magic" in lower || "corrupt" in lower || "truncated" in lower ->
                    "Model file is corrupt or unsupported; re-download or import a valid .litertlm file"
                "no such file" in lower || "enoent" in lower ->
                    "Model file not found"
                else -> t.message?.takeIf(String::isNotBlank) ?: t.javaClass.simpleName
            }
        }
    }
}
