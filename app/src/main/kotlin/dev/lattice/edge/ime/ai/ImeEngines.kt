package dev.lattice.edge.ime.ai

import dev.lattice.edge.AppGraph
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach

/** Nano state for the keyboard session (spec 4.2). */
enum class NanoState { READY, BLOCKED, BUSY, QUOTA, UNAVAILABLE }

/**
 * Wraps Nano so BACKGROUND_USE_BLOCKED or quota errors turn it off for the rest of this IME session.
 * The Router then falls back to Gemma (F4).
 */
class SessionNano(private val inner: ChatEngine) : ChatEngine {
    override val id = EngineId.NANO
    var state = NanoState.READY; private set
    fun newSession() { if (state != NanoState.UNAVAILABLE) state = NanoState.READY }
    override suspend fun available(): Boolean {
        if (state == NanoState.BLOCKED || state == NanoState.QUOTA) return false
        return inner.available().also { if (!it) state = NanoState.UNAVAILABLE }
    }
    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
        inner.stream(history, emptyList()).onEach { ev ->
            if (ev is ChatEvent.Error) {
                val msg = ev.message
                state = when {
                    msg.contains("BACKGROUND_USE_BLOCKED", ignoreCase = true) ||
                        msg.contains("ErrorCode 30", ignoreCase = true) ||
                        msg.contains("Background usage is blocked", ignoreCase = true) -> NanoState.BLOCKED
                    msg.contains("QUOTA", ignoreCase = true) -> NanoState.QUOTA
                    msg.contains("BUSY", ignoreCase = true) -> NanoState.BUSY
                    else -> state
                }
            }
        }
}

/** Keyboard router: same engines and network monitor as the app, no tools ever. */
class ImeEngines(graph: AppGraph) {
    val nano = SessionNano(graph.nano)
    val gemma = graph.gemma
    val router = Router(
        engines = mapOf(
            EngineId.NANO to nano,
            EngineId.GEMMA to graph.gemma,
            EngineId.GGUF to graph.gguf,
            EngineId.OWUI to graph.owui,
        ),
        network = graph.network,
        tools = emptyList(),
    )
}
