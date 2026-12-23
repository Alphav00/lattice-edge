package dev.lattice.edge.engine

import android.content.Context
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Parsed GGUF binary header (magic "GGUF", version 1..3, tensor count, metadata KV count). */
data class GgufHeader(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
)

/** Abstraction over the native llama.cpp JNI runtime so lifecycle and streaming are testable on JVM. */
interface GgufBackend {
    fun isNativeAvailable(): Boolean
    suspend fun load(modelPath: String, threads: Int)
    suspend fun generate(prompt: String, onToken: suspend (String) -> Unit)
    suspend fun unload()

    /** Like [generate], with sampling settings (#52); backends that cannot apply them ignore them. */
    suspend fun generate(prompt: String, options: GenerationOptions, onToken: suspend (String) -> Unit) =
        generate(prompt, onToken)

    /** Formats (role, content) turns with the loaded model's own chat template; null = use the generic prompt. */
    suspend fun formatChat(turns: List<Pair<String, String>>): String? = null

    /** n_ctx of the loaded context, or null when unknown (not loaded, or a backend that cannot tell). */
    fun contextTokens(): Int? = null

    /** Exact token count using the loaded model's tokenizer, or null when unavailable. */
    fun countTokens(text: String): Int? = null

    /**
     * One timed run on a synthetic prompt (#144): [prefill ms, first-token ms, decode ms, decoded tokens, prompt tokens],
     * or null when the backend cannot benchmark or the run failed.
     */
    suspend fun bench(prefillTokens: Int, decodeTokens: Int): DoubleArray? = null
}

/** Called from native code for each decoded UTF-8 chunk; return false to stop generation. */
interface GgufTokenSink {
    fun onBytes(bytes: ByteArray): Boolean
    fun onTruncated(droppedTokens: Int) {}
}

/** The prompt was [droppedTokens] tokens over the native window; nothing was generated (#297). */
class GgufPromptTooLong(val droppedTokens: Int) :
    IllegalStateException(LlamaCppJniBackend.errorText(LlamaCppJniBackend.ERR_PROMPT_TOO_LONG, droppedTokens))

/**
 * Default JNI bridge to `liblattice_gguf.so` (llama.cpp).
 * Fails cleanly with a diagnostic message if the native `.so` is not packaged for the current ABI.
 */
class LlamaCppJniBackend : GgufBackend {
    private val nativeLoaded: Boolean by lazy {
        runCatching { System.loadLibrary("lattice_gguf") }.isSuccess
    }

    override fun isNativeAvailable(): Boolean = nativeLoaded

    override suspend fun load(modelPath: String, threads: Int) {
        if (!nativeLoaded) {
            throw IllegalStateException(GgufEngine.NATIVE_UNAVAILABLE_MSG)
        }
        loadedContext = null
        val ok = withContext(Dispatchers.IO) { nativeLoad(modelPath.encodeToByteArray(), threads) }
        check(ok) { "Failed to initialize GGUF model at $modelPath" }
        loadedContext = withContext(Dispatchers.IO) { nativeContextTokens() }.takeIf { it > 0 }
    }

    @Volatile private var loadedContext: Int? = null

    /** The window lattice_gguf.cpp opened: 8192, or the model's n_ctx_train when that is smaller. */
    override fun contextTokens(): Int? = loadedContext

    override fun countTokens(text: String): Int? {
        if (!nativeLoaded) return null
        if (text.isEmpty()) return 0
        return runCatching { nativeCountTokens(text.encodeToByteArray()) }.getOrNull()?.takeIf { it >= 0 }
    }

    override suspend fun formatChat(turns: List<Pair<String, String>>): String? {
        if (!nativeLoaded || turns.isEmpty()) return null
        val roles = Array(turns.size) { turns[it].first.encodeToByteArray() }
        val contents = Array(turns.size) { turns[it].second.encodeToByteArray() }
        return withContext(Dispatchers.IO) { nativeFormatChat(roles, contents) }?.decodeToString()
    }

    /**
     * Runs the blocking native decode loop on [Dispatchers.IO] and hands each UTF-8 chunk to [onToken]
     * through a channel. When the collector is cancelled, [stop] makes the next native sink call return
     * false, so llama.cpp stops within one token (or one prompt batch) and the engine lock is released.
     */
    override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) =
        generate(prompt, GenerationOptions(), onToken)

    override suspend fun generate(prompt: String, options: GenerationOptions, onToken: suspend (String) -> Unit) {
        val o = options.clamped()
        if (!nativeLoaded) {
            throw IllegalStateException(GgufEngine.NATIVE_UNAVAILABLE_MSG)
        }
        coroutineScope {
            val chunks = Channel<ByteArray>(Channel.UNLIMITED)
            val stop = AtomicBoolean(false)
            // Set from the native thread before generation returns; read after it returns.
            val truncatedBy = AtomicInteger(0)
            val sink = object : GgufTokenSink {
                override fun onBytes(bytes: ByteArray): Boolean {
                    if (stop.get()) return false
                    if (bytes.isNotEmpty()) chunks.trySend(bytes)
                    return true
                }

                override fun onTruncated(droppedTokens: Int) {
                    truncatedBy.set(droppedTokens)
                }
            }
            launch(Dispatchers.IO) {
                try {
                    val rc = nativeGenerate(
                        prompt.encodeToByteArray(),
                        o.maxTokens ?: MAX_NEW_TOKENS,
                        (o.temperature ?: DEFAULT_TEMPERATURE).toFloat(),
                        (o.topP ?: DEFAULT_TOP_P).toFloat(),
                        o.topK ?: DEFAULT_TOP_K,
                        (o.repeatPenalty ?: 1.0).toFloat(),
                        o.seed ?: -1,
                        sink,
                    )
                    chunks.close(
                        when {
                            rc == ERR_PROMPT_TOO_LONG -> GgufPromptTooLong(truncatedBy.get())
                            rc < 0 -> IllegalStateException(errorText(rc))
                            else -> null
                        },
                    )
                } catch (t: Throwable) {
                    chunks.close(t)
                }
            }
            try {
                for (bytes in chunks) onToken(bytes.decodeToString())
            } finally {
                stop.set(true)
            }
        }
    }

    override suspend fun bench(prefillTokens: Int, decodeTokens: Int): DoubleArray? {
        if (!nativeLoaded) return null
        return withContext(Dispatchers.IO) { nativeBench(prefillTokens, decodeTokens) }
    }

    override suspend fun unload() {
        loadedContext = null
        if (nativeLoaded) runCatching { withContext(Dispatchers.IO) { nativeUnload() } }
    }

    private external fun nativeLoad(modelPathUtf8: ByteArray, threads: Int): Boolean
    private external fun nativeFormatChat(roles: Array<ByteArray>, contents: Array<ByteArray>): ByteArray?
    private external fun nativeGenerate(
        promptUtf8: ByteArray, maxTokens: Int,
        temperature: Float, topP: Float, topK: Int, repeatPenalty: Float, seed: Int,
        sink: GgufTokenSink,
    ): Int
    private external fun nativeUnload()
    private external fun nativeContextTokens(): Int
    private external fun nativeCountTokens(textUtf8: ByteArray): Int
    private external fun nativeBench(prefillTokens: Int, decodeTokens: Int): DoubleArray?

    companion object {
        const val MAX_NEW_TOKENS = 4096
        const val DEFAULT_TEMPERATURE = 0.7
        const val DEFAULT_TOP_P = 0.95
        const val DEFAULT_TOP_K = 40

        /** kErrPromptTooLong in lattice_gguf.cpp: the prompt did not fit; nothing was generated. */
        const val ERR_PROMPT_TOO_LONG = -5

        /** Mirrors the kErr* codes in app/src/main/cpp/lattice_gguf.cpp. */
        fun errorText(rc: Int, truncatedBy: Int = 0): String = when (rc) {
            -1 -> "GGUF model is not loaded"
            -2 -> "GGUF prompt could not be tokenized"
            -3 -> "GGUF decode failed (context full or out of memory)"
            -4 -> "GGUF native token callback is missing"
            -5 -> if (truncatedBy > 0) {
                "GGUF prompt exceeds context window (truncated by $truncatedBy tokens)"
            } else {
                "GGUF prompt exceeds context window"
            }
            else -> "GGUF generation failed (code $rc)"
        }
    }
}

/**
 * GGUF local model runtime implementing [ChatEngine] with [Mutex]-guarded lifecycle,
 * `0x47 0x47 0x55 0x46` ("GGUF") magic-byte validation, [Flow] streaming, and [CancellationException] propagation.
 */
class GgufEngine(
    filesDir: File,
    private val modelPathProvider: suspend () -> String,
    private val backend: GgufBackend = LlamaCppJniBackend(),
    private val minModelBytes: Long = MIN_MODEL_BYTES,
    /** Sampling settings for the current chat (#52). */
    private val optionsProvider: () -> GenerationOptions = { GenerationOptions() },
    /**
     * Called before a load, with this engine's lock not held, so the EngineCoordinator can release
     * the LiteRT-LM engine first (also under Auto and fallback).
     */
    private val beforeLoad: suspend () -> Unit = {},
    /** The identity line from Settings, read for each reply; blank means none. */
    private val identityProvider: () -> String = { LocalPrompt.DEFAULT_IDENTITY },
) : ChatEngine {
    constructor(
        ctx: Context,
        settings: SettingsRepository,
        backend: GgufBackend = LlamaCppJniBackend(),
        minModelBytes: Long = MIN_MODEL_BYTES,
        optionsProvider: () -> GenerationOptions = { GenerationOptions() },
        beforeLoad: suspend () -> Unit = {},
        identityProvider: () -> String = { LocalPrompt.DEFAULT_IDENTITY },
    ) : this(
        filesDir = ctx.filesDir,
        modelPathProvider = { runCatching { settings.snapshot().ggufModelPath }.getOrDefault("") },
        backend = backend,
        minModelBytes = minModelBytes,
        optionsProvider = optionsProvider,
        beforeLoad = beforeLoad,
        identityProvider = identityProvider,
    )

    override val id: EngineId = EngineId.GGUF

    /**
     * n_ctx of the native context when loaded; otherwise the GGUF metadata value; otherwise the
     * conservative [UNKNOWN_CONTEXT_TOKENS]. The Router fits history to it (#143, #285).
     */
    override val contextTokens: Int get() = effectiveContext(
        runCatching { backend.contextTokens() }.getOrNull() ?: contextStamp?.value,
    )

    override fun countTokens(text: String): Int? = runCatching { backend.countTokens(text) }.getOrNull()

    override suspend fun prepareContextWindow() {
        if (backend.contextTokens() != null) return
        val file = activeModelFile()
        if (!file.isFile) return
        val stamp = ContextStamp(file.absolutePath, file.length(), file.lastModified(), null)
        val cached = contextStamp
        if (cached != null && cached.path == stamp.path && cached.length == stamp.length && cached.modified == stamp.modified) return
        val parsed = try {
            withContext(Dispatchers.IO) { GgufMetadata.contextLength(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
        contextStamp = stamp.copy(value = parsed?.takeIf { it > 0 }?.let { GgufEngine.contextFor(it) })
    }

    override val replyTokens: Int? get() = optionsProvider().clamped().maxTokens ?: LlamaCppJniBackend.MAX_NEW_TOKENS

    val defaultModelFile: File = File(filesDir, "models/model.gguf")

    private val lock = Mutex()
    @Volatile private var loadedPath: String? = null

    private data class ContextStamp(val path: String, val length: Long, val modified: Long, val value: Int?)
    @Volatile private var contextStamp: ContextStamp? = null

    /** True while a model is loaded (read without the engine lock, for the memory coordinator). */
    val isLoaded: Boolean get() = loadedPath != null

    private val _state = MutableStateFlow("Not loaded")
    val state: StateFlow<String> = _state.asStateFlow()

    suspend fun activeModelFile(): File {
        val configured = runCatching { modelPathProvider() }.getOrDefault("")
        return if (configured.isNotBlank()) File(configured) else defaultModelFile
    }

    fun isNativeAvailable(): Boolean = backend.isNativeAvailable()

    suspend fun validateRuntimeAndModel(): String? =
        if (!backend.isNativeAvailable()) NATIVE_UNAVAILABLE_MSG
        else validateModelFile(activeModelFile(), minModelBytes)

    override suspend fun available(): Boolean = runCatching {
        backend.isNativeAvailable() && isValidModelFile(activeModelFile(), minModelBytes)
    }.getOrDefault(false)

    suspend fun warmUp() {
        if (!backend.isNativeAvailable()) {
            _state.value = "Load failed: $NATIVE_UNAVAILABLE_MSG"
            return
        }
        val file = activeModelFile()
        val invalid = validateModelFile(file, minModelBytes)
        if (invalid != null) {
            _state.value = if (!file.isFile) "No model file" else "Invalid model: $invalid"
            return
        }
        try {
            beforeLoad()
            lock.withLock { ensureLoaded(file) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            _state.value = "Load failed: ${friendlyError(t)}"
        }
    }

    suspend fun release() = lock.withLock {
        if (loadedPath != null) {
            runCatching { backend.unload() }
            loadedPath = null
        }
        _state.value = "Not loaded"
    }

    suspend fun deleteModel(): Boolean = lock.withLock {
        if (loadedPath != null) {
            runCatching { backend.unload() }
            loadedPath = null
        }
        val file = activeModelFile()
        val part = File(file.parentFile, "${file.name}.part")
        if (part.exists()) runCatching { part.delete() }
        val deleted = if (file.exists()) runCatching { file.delete() }.getOrDefault(false) else true
        _state.value = if (!file.exists()) "No model file" else "Delete failed"
        deleted && !file.exists()
    }

    /** Load time of the latest turn's model load, or null when the turn reused the loaded model (#144). */
    @Volatile private var turnLoadMs: Long? = null
    override val lastLoadMs: Long? get() = turnLoadMs

    private suspend fun ensureLoaded(file: File): GgufHeader {
        validateModelFile(file, minModelBytes)?.let { throw IllegalStateException(it) }
        val header = parseHeader(file)
        val path = file.absolutePath
        if (loadedPath != path) {
            if (loadedPath != null) {
                runCatching { backend.unload() }
                loadedPath = null
            }
            _state.value = "Loading ${file.name}"
            val threads = CpuTopology.fromSysfs().decodeThreads(Runtime.getRuntime().availableProcessors())
            val loadStart = System.nanoTime()
            backend.load(path, threads)
            turnLoadMs = (System.nanoTime() - loadStart) / 1_000_000
            loadedPath = path
            _state.value = "Ready (${file.name}, v${header.version})"
        }
        return header
    }

    /**
     * Times [runs] synthetic runs on the active model (#144), loading it first if needed. Null when the
     * model is missing or invalid, or the backend cannot benchmark. Stops early when cancelled.
     */
    suspend fun benchmark(
        runs: Int = EngineBench.DEFAULT_RUNS,
        prefillTokens: Int = EngineBench.DEFAULT_PREFILL_TOKENS,
        decodeTokens: Int = EngineBench.DEFAULT_DECODE_TOKENS,
    ): List<BenchRun>? {
        if (!backend.isNativeAvailable()) return null
        val file = activeModelFile()
        if (validateModelFile(file, minModelBytes) != null) return null
        beforeLoad()
        return lock.withLock {
            ensureLoaded(file)
            val out = mutableListOf<BenchRun>()
            repeat(runs.coerceAtLeast(1)) {
                currentCoroutineContext().ensureActive()
                val r = backend.bench(prefillTokens, decodeTokens) ?: return@withLock out.takeIf { it.isNotEmpty() }
                EngineBench.fromTimings(r)?.let(out::add)
            }
            out.takeIf { it.isNotEmpty() }
        }
    }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
        stream(history, tools, TurnContext())

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
        val lastUserIdx = history.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) {
            emit(ChatEvent.Error("GGUF: no user message"))
            return@flow
        }
        beforeLoad()
        lock.withLock {
            turnLoadMs = null
            val file = activeModelFile()
            ensureLoaded(file)
            val sys = LocalPrompt.system(history, identityProvider())
            val options = (turn.options ?: optionsProvider()).cappedAt(turn.maxTokens).withThinking(turn.thinking)
            val filter = TurnMarkerFilter(TurnMarkerFilter.DEFAULT_MARKERS + options.clamped().stop)
            val thinkStripper = if (options.thinking == false) ThinkBlockStripper() else null
            var turns = history
            var attempt = 0
            while (true) {
                val prompt = backend.formatChat(chatTurns(sys, turns)) ?: buildPrompt(sys, turns)
                try {
                    backend.generate(prompt, options) { raw ->
                        val token = thinkStripper?.push(raw) ?: raw
                        val text = filter.push(token)
                        if (text.isNotEmpty()) emit(ChatEvent.Token(text))
                        if (filter.reachedMarker) throw TurnMarkerReached()
                    }
                } catch (_: TurnMarkerReached) {
                    // The model wrote a turn marker as text: the reply is complete (#47).
                } catch (e: GgufPromptTooLong) {
                    // The Router's estimate undershot the real token count. The system prompt is
                    // already in [sys]; drop the oldest turns and try again rather than fail (#297).
                    val shorter = dropOldestTurns(turns, e.droppedTokens)
                    if (shorter == null || ++attempt > MAX_FIT_RETRIES) throw e
                    turn.onRefit(turns.size - shorter.size)
                    turns = shorter
                    continue
                }
                break
            }
            val held = thinkStripper?.finish().orEmpty()
            if (held.isNotEmpty() && !filter.reachedMarker) {
                val t = filter.push(held)
                if (t.isNotEmpty()) emit(ChatEvent.Token(t))
            }
            val tail = filter.finish()
            if (tail.isNotEmpty()) emit(ChatEvent.Token(tail))
        }
        emit(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error(errorText(e), e))
    }.flowOn(Dispatchers.Default)

    /**
     * [history] without its oldest user/assistant turns, enough to remove about [overTokens]
     * tokens (counted as [CHARS_PER_DROPPED_TOKEN] characters each, so dense text drops more than
     * needed rather than less). A dropped user turn takes its assistant reply with it. SYSTEM
     * messages and the last user message stay. Null when there is nothing left to drop.
     */
    private fun dropOldestTurns(history: List<ChatMsg>, overTokens: Int): List<ChatMsg>? {
        val lastUser = history.indexOfLast { it.role == Role.USER }
        val target = overTokens.coerceAtLeast(1).toLong() * CHARS_PER_DROPPED_TOKEN
        val drop = mutableSetOf<Int>()
        var removed = 0L
        var i = 0
        while (i < lastUser && removed < target) {
            val msg = history[i]
            if (msg.role == Role.USER || msg.role == Role.ASSISTANT) {
                drop += i
                removed += msg.content.length
                val next = i + 1
                if (msg.role == Role.USER && next < lastUser && history[next].role == Role.ASSISTANT) {
                    drop += next
                    removed += history[next].content.length
                    i = next
                }
            }
            i++
        }
        if (drop.isEmpty()) return null
        return history.filterIndexed { index, _ -> index !in drop }
    }

    /**
     * System turn first, then user/assistant turns in order, as (role, content) for the model's chat template.
     * An empty [sys] (blank identity line, no SYSTEM messages or memory) sends no system turn.
     */
    private fun chatTurns(sys: String, history: List<ChatMsg>): List<Pair<String, String>> =
        (if (sys.isEmpty()) emptyList() else listOf("system" to sys)) +
            history.filter { it.role == Role.USER || it.role == Role.ASSISTANT }.map { msg ->
                (if (msg.role == Role.USER) "user" else "assistant") to msg.content
            }

    private fun buildPrompt(sys: String, history: List<ChatMsg>): String = buildString {
        if (sys.isNotEmpty()) append("<|system|>\n").append(sys).append("\n")
        history.filter { it.role == Role.USER || it.role == Role.ASSISTANT }.forEach { msg ->
            val tag = if (msg.role == Role.USER) "user" else "assistant"
            append("<|$tag|>\n").append(msg.content).append("\n")
        }
        append("<|assistant|>\n")
    }

    /** Thrown from the token callback to stop generation once a turn marker was seen. */
    private class TurnMarkerReached : RuntimeException()

    companion object {
        const val NATIVE_UNAVAILABLE_MSG = "GGUF native runtime (liblattice_gguf.so) is not available on this device"
        const val MIN_MODEL_BYTES = 1_000_000L
        /** Re-fits after a too-long prompt before the turn fails (#297). */
        private const val MAX_FIT_RETRIES = 3
        /** Characters counted per token when dropping turns; high, so a retry rarely falls short. */
        private const val CHARS_PER_DROPPED_TOKEN = 5L
        /** Must match kContextTokens in lattice_gguf.cpp. */
        const val CONTEXT_TOKENS = 8192
        /** Window used until the real one is known. Keeps a first turn from losing its system prompt. */
        const val UNKNOWN_CONTEXT_TOKENS = 2048

        /** The window to report: the backend's loaded n_ctx when known and positive, never above [CONTEXT_TOKENS]. */
        fun effectiveContext(loaded: Int?): Int = loaded?.takeIf { it > 0 }?.coerceAtMost(CONTEXT_TOKENS) ?: UNKNOWN_CONTEXT_TOKENS

        /** Mirrors the guard in lattice_gguf.cpp nativeLoad: n_ctx is min(8192, n_ctx_train) when that is known. */
        fun contextFor(nCtxTrain: Int): Int = if (nCtxTrain in 1 until CONTEXT_TOKENS) nCtxTrain else CONTEXT_TOKENS
        /** ASCII "GGUF": 0x47 0x47 0x55 0x46 */
        val GGUF_MAGIC = byteArrayOf(0x47, 0x47, 0x55, 0x46)
        private const val HEADER_BYTES = 24

        fun isValidModelFile(file: File, minBytes: Long = MIN_MODEL_BYTES): Boolean =
            validateModelFile(file, minBytes) == null

        fun validateModelFile(file: File, minBytes: Long = MIN_MODEL_BYTES): String? {
            if (!file.isFile) return "GGUF model file not found"
            if (!file.canRead()) return "GGUF model file is not readable"
            val len = file.length()
            if (len < minBytes) return "GGUF model file is empty or truncated ($len bytes)"
            val header = ByteArray(HEADER_BYTES)
            val read = try {
                FileInputStream(file).use { it.read(header) }
            } catch (e: Exception) {
                return "Cannot read GGUF header: ${e.message ?: e.javaClass.simpleName}"
            }
            if (read < GGUF_MAGIC.size) return "GGUF file header is truncated"
            val magic = header.copyOfRange(0, GGUF_MAGIC.size)
            if (!magic.contentEquals(GGUF_MAGIC)) {
                val first = header[0].toInt().toChar()
                return if (first == '<' || first == '{') {
                    "File is not a .gguf model (looks like HTML/JSON)"
                } else {
                    "Invalid .gguf file header (expected GGUF magic bytes)"
                }
            }
            if (read < HEADER_BYTES) return "GGUF header is incomplete ($read bytes)"
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            buf.position(4)
            val version = buf.int
            if (version !in 1..3) return "Unsupported GGUF version: $version"
            return null
        }

        fun parseHeader(file: File): GgufHeader {
            val header = ByteArray(HEADER_BYTES)
            FileInputStream(file).use { input ->
                val n = input.read(header)
                require(n == HEADER_BYTES) { "GGUF header truncated ($n bytes)" }
            }
            val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { buf.get(it) }
            require(magic.contentEquals(GGUF_MAGIC)) { "Invalid GGUF magic bytes" }
            val version = buf.int
            require(version in 1..3) { "Unsupported GGUF version: $version" }
            val tensorCount = buf.long
            val kvCount = buf.long
            return GgufHeader(version = version, tensorCount = tensorCount, kvCount = kvCount)
        }

        /**
         * The chat error for [t]: [friendlyError] with one "GGUF: " in front. Most of the engine's own
         * messages already start with "GGUF" (such as "GGUF decode failed"), so they are not prefixed again.
         */
        fun errorText(t: Throwable): String {
            val text = friendlyError(t)
            return if (text.startsWith("GGUF", ignoreCase = true)) text else "GGUF: $text"
        }

        fun friendlyError(t: Throwable): String {
            val msg = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            val lower = msg.lowercase()
            return when {
                t is OutOfMemoryError || "enomem" in lower || "bad_alloc" in lower ->
                    "Not enough memory to load GGUF model"
                "no such file" in lower || "enoent" in lower ->
                    "GGUF model file not found"
                else -> msg
            }
        }
    }
}
