package dev.lattice.edge.ime.ai

import dev.lattice.edge.AppGraph
import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.OwuiConfig
import dev.lattice.edge.engine.OwuiEngine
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
 *
 * [backgroundBlocked] = true (issue #34): AICore rejects every Prompt API call made from an
 * InputMethodService with "[ErrorCode 30] Background usage is blocked", so Nano starts BLOCKED,
 * stays BLOCKED across [newSession], and is never called. The Router goes straight to Gemma/OWUI
 * instead of spending the first call of each keyboard session on a guaranteed failure.
 */
class SessionNano(
    private val inner: ChatEngine,
    private val backgroundBlocked: Boolean = false,
) : ChatEngine {
    override val id = EngineId.NANO
    var state = if (backgroundBlocked) NanoState.BLOCKED else NanoState.READY; private set
    fun newSession() {
        if (backgroundBlocked) { state = NanoState.BLOCKED; return }
        if (state != NanoState.UNAVAILABLE) state = NanoState.READY
    }
    override suspend fun available(): Boolean {
        if (backgroundBlocked || state == NanoState.BLOCKED || state == NanoState.QUOTA) return false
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
    // The keyboard is always an InputMethodService with no foreground Activity: AICore blocks Nano there.
    val nano = SessionNano(graph.nano, backgroundBlocked = true)
    val gemma = graph.gemma

    /**
     * The Open WebUI model the keyboard picked for the current run, or null for the app's default.
     * Set from the run's request before it streams. The app's own engine and default are untouched.
     */
    @Volatile var owuiModel: String? = null

    /** Same server and credentials as the app's engine, with the keyboard's model pick. No tools. */
    private val owui = OwuiEngine(
        configProvider = {
            val c = graph.owuiConfig()
            val m = owuiModel?.takeIf { it.isNotBlank() }
            if (m == null) c else OwuiConfig(c.baseUrl, c.cfClientId, c.cfClientSecret, c.apiKey, m)
        },
        toolRunner = null,
        optionsProvider = { graph.currentGenOptions() },
        paused = graph::owuiPaused,
        pauseGeneration = { graph.owuiPauseGeneration },
    )

    val router = Router(
        engines = mapOf(
            EngineId.NANO to nano,
            EngineId.GEMMA to graph.gemma,
            EngineId.GGUF to graph.gguf,
            EngineId.OWUI to owui,
        ),
        network = graph.network,
        tools = emptyList(),
        onLateFailure = { engine, msg -> graph.debugLog.add("error", engine.name, detail = "after hand-over: " + msg.take(80)) },
        remotePaused = graph::owuiPaused,
    )
}
