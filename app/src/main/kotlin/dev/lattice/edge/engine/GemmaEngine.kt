package dev.lattice.edge.engine

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.ToolSet
import com.google.ai.edge.litertlm.tool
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
import kotlinx.coroutines.withContext
import java.io.File
import dev.lattice.edge.data.Backend as BackendChoice

/**
 * Gemma 4 E2B on LiteRT-LM. The .litertlm file is downloaded/imported at runtime into
 * app-specific storage ([modelFile]); it is never bundled. Tools are native LiteRT-LM tools
 * (automatic tool calling) backed by [toolSet].
 */
class GemmaEngine(
    private val ctx: Context,
    private val settings: SettingsRepository,
    private val toolSet: ToolSet,
) : ChatEngine {
    override val id: EngineId = EngineId.GEMMA

    val modelFile: File = File(ctx.filesDir, "models/gemma.litertlm")

    private val lock = Mutex()
    private var engine: Engine? = null
    private var engineBackend: BackendChoice? = null

    private val _state = MutableStateFlow("Not loaded")
    val state: StateFlow<String> = _state.asStateFlow()

    override suspend fun available(): Boolean = modelFile.isFile && modelFile.length() > 0

    /** Loads the model (up to ~10 s) off the main thread so the first reply is fast. */
    suspend fun warmUp() {
        if (!available()) { _state.value = "No model file"; return }
        runCatching { lock.withLock { ensureEngine() } }
            .onFailure { _state.value = "Load failed: ${it.message}" }
    }

    /** Frees native memory; also required before replacing the model file. */
    suspend fun release() = lock.withLock {
        engine?.close(); engine = null; engineBackend = null
        _state.value = "Not loaded"
    }

    private suspend fun ensureEngine(): Engine {
        val wanted = settings.snapshot().backend
        engine?.let { if (engineBackend == wanted) return it; it.close(); engine = null }
        _state.value = "Loading on $wanted..."
        val e = withContext(Dispatchers.Default) {
            Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backendFor(wanted),
                    cacheDir = ctx.cacheDir.absolutePath,
                ),
            ).also { it.initialize() }
        }
        engine = e; engineBackend = wanted
        _state.value = "Ready on $wanted"
        return e
    }

    private fun backendFor(b: BackendChoice): Backend = when (b) {
        BackendChoice.CPU -> Backend.CPU()
        BackendChoice.GPU -> Backend.GPU()
        BackendChoice.NPU -> Backend.NPU(nativeLibraryDir = ctx.applicationInfo.nativeLibraryDir)
    }

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
        val lastUserIdx = history.indexOfLast { it.role == Role.USER }
        if (lastUserIdx < 0) { emit(ChatEvent.Error("Gemma: no user message")); return@flow }
        val prior = history.subList(0, lastUserIdx).mapNotNull {
            when (it.role) {
                Role.USER -> Message.user(it.content)
                Role.ASSISTANT -> Message.model(it.content)
                else -> null
            }
        }
        lock.withLock {
            val eng = ensureEngine()
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemText(history, tools)),
                initialMessages = prior,
                tools = if (tools.isEmpty()) emptyList() else listOf(tool(toolSet)),
            )
            eng.createConversation(config).use { conversation ->
                conversation.sendMessageAsync(history[lastUserIdx].content).collect { msg ->
                    val text = msg.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                    if (text.isNotEmpty()) emit(ChatEvent.Token(text))
                }
            }
        }
        emit(ChatEvent.Done)
    }.catch { e ->
        if (e is CancellationException) throw e
        emit(ChatEvent.Error("Gemma: ${e.message ?: e.javaClass.simpleName}", e))
    }.flowOn(Dispatchers.Default)

    /** A SYSTEM message replaces the identity line; the tool rule stays whenever tools are offered. */
    private fun systemText(history: List<ChatMsg>, tools: List<ToolSpec>): String {
        val base = LocalPrompt.system(history, IDENTITY)
        return if (tools.isEmpty()) base else "$base\n\n$TOOL_RULE"
    }

    private companion object {
        const val IDENTITY = "You are Lattice Edge, Chi's personal assistant running on her phone. Be concise."
        const val TOOL_RULE = "Use the provided tools when they help; never claim a tool ran if it was declined."
    }
}
