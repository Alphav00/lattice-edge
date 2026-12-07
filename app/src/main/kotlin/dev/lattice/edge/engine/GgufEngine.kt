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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
}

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
        check(nativeLoad(modelPath, threads)) { "Failed to initialize GGUF model at $modelPath" }
    }

    override suspend fun generate(prompt: String, onToken: suspend (String) -> Unit) {
        if (!nativeLoaded) {
            throw IllegalStateException(GgufEngine.NATIVE_UNAVAILABLE_MSG)
        }
        val output = nativeGenerate(prompt)
        if (output.isNotEmpty()) onToken(output)
    }

    override suspend fun unload() {
        if (nativeLoaded) runCatching { nativeUnload() }
    }

    private external fun nativeLoad(modelPath: String, threads: Int): Boolean
    private external fun nativeGenerate(prompt: String): String
    private external fun nativeUnload()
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
) : ChatEngine {
    constructor(
        ctx: Context,
        settings: SettingsRepository,
        backend: GgufBackend = LlamaCppJniBackend(),
        minModelBytes: Long = MIN_MODEL_BYTES,
    ) : this(
        filesDir = ctx.filesDir,
        modelPathProvider = { runCatching { settings.snapshot().ggufModelPath }.getOrDefault("") },
        backend = backend,
        minModelBytes = minModelBytes,
    )

    override val id: EngineId = EngineId.GGUF

    val defaultModelFile: File = File(filesDir, "models/model.gguf")

    private val lock = Mutex()
    private var loadedPath: String? = null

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
            val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
            backend.load(path, threads)
            loadedPath = path
            _state.value = "Ready (${file.name}, v${header.version})"
        }
        return header
    }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
        val lastUserIdx = history.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) {
            emit(ChatEvent.Error("GGUF: no user message"))
            return@flow
        }
        val prompt = buildPrompt(history)
        lock.withLock {
            val file = activeModelFile()
            ensureLoaded(file)
            backend.generate(prompt) { token ->
                if (token.isNotEmpty()) emit(ChatEvent.Token(token))
            }
        }
        emit(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error("GGUF: ${friendlyError(e)}", e))
    }.flowOn(Dispatchers.Default)

    private fun buildPrompt(history: List<ChatMsg>): String = buildString {
        val sys = LocalPrompt.system(history, IDENTITY)
        append("<|system|>\n").append(sys).append("\n")
        history.filter { it.role == Role.USER || it.role == Role.ASSISTANT }.forEach { msg ->
            val tag = if (msg.role == Role.USER) "user" else "assistant"
            append("<|$tag|>\n").append(msg.content).append("\n")
        }
        append("<|assistant|>\n")
    }

    companion object {
        const val IDENTITY = "You are Lattice Edge, running locally via GGUF. Be concise."
        const val NATIVE_UNAVAILABLE_MSG = "GGUF native runtime (liblattice_gguf.so) is not available on this device"
        const val MIN_MODEL_BYTES = 1_000_000L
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
