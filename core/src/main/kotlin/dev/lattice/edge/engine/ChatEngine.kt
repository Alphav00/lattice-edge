package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow

/**
 * Per-turn facts for [ChatEngine.stream]. [conversationId] names the chat the turn belongs to (null:
 * a one-off turn such as the keyboard's, which must never reuse a conversation). [trimmed]: the Router
 * left part of the history out to fit [ChatEngine.contextTokens] (#143).
 */
data class TurnContext(val conversationId: String? = null, val trimmed: Boolean = false, val maxTokens: Int? = null)

interface ChatEngine {
    val id: EngineId

    /** Cheap readiness check. Must not throw. */
    suspend fun available(): Boolean

    /**
     * Streams a reply to the last USER message in [history].
     * Ends with [ChatEvent.Done] on success or [ChatEvent.Error] on failure.
     * [tools] is empty when the router decided tools are not wanted for this engine.
     */
    fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent>

    /** Input + output tokens the engine's context window holds; null = the Router fits nothing (#143). */
    val contextTokens: Int? get() = null

    /** Exact token count from the engine's real tokenizer, or null to fall back to [ContextBudget.estimate]. */
    fun countTokens(text: String): Int? = null

    /**
     * Reads facts that affect the context fit before the router calls [contextTokens] (#285).
     * The default does nothing. An engine that cannot read its window must leave [contextTokens] as is.
     */
    suspend fun prepareContextWindow() {}

    /** The reply length the engine asks for (Generation > Max tokens), or null for the default reserve. */
    val replyTokens: Int? get() = null

    /** How long the engine took to load its model for the latest turn, or null when it did not load or does not say (#144). */
    val lastLoadMs: Long? get() = null

    /** A short backend word for stats, such as GPU or CPU, or null (#144). */
    val backendLabel: String? get() = null

    /** The loaded model file's name for stats, never a path, or null when the engine does not say (#144). */
    val modelFileLabel: String? get() = null

    /** [stream] with the turn's context; engines that keep no state between turns ignore it. */
    fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = stream(history, tools)
}
