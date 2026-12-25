package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.ToolCallBudget
import kotlinx.coroutines.flow.Flow

/**
 * Per-turn facts for [ChatEngine.stream]. [conversationId] names the chat the turn belongs to (null:
 * a one-off turn such as the keyboard's, which must never reuse a conversation). [trimmed]: the Router
 * left part of the history out to fit [ChatEngine.contextTokens] (#143).
 */
data class TurnContext(
    val conversationId: String? = null,
    val trimmed: Boolean = false,
    val maxTokens: Int? = null,
    /** Shared by every engine stream in one turn; a fallback must not reset it. */
    val toolBudget: ToolCallBudget = ToolCallBudget(),
    /**
     * Called by an engine that had to drop more messages itself, after the Router's fit, because its
     * real token count was over the window (GGUF re-fit, #297). The argument is how many messages it
     * dropped; the Router adds them to the "trimmed: N" notice. Not part of equality.
     */
    val onRefit: (droppedMessages: Int) -> Unit = {},
    /** Thinking for this turn, over the engine's setting; null keeps the setting. */
    val thinking: Boolean? = null,
    /** Sampling options for this turn, over the engine's provider; null keeps the chat's settings. */
    val options: GenerationOptions? = null,
) {
    /** The budget is per-turn state, not turn identity; keep the pre-budget equality contract. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is TurnContext &&
            conversationId == other.conversationId &&
            trimmed == other.trimmed &&
            maxTokens == other.maxTokens &&
            thinking == other.thinking &&
            options == other.options)

    override fun hashCode(): Int {
        var result = conversationId?.hashCode() ?: 0
        result = 31 * result + trimmed.hashCode()
        result = 31 * result + (maxTokens ?: 0)
        result = 31 * result + (thinking?.hashCode() ?: 0)
        result = 31 * result + (options?.hashCode() ?: 0)
        return result
    }
}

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

    /**
     * System text this engine adds after the Router's fit: the identity line when [history] has no
     * non-blank plain SYSTEM message, and any tool rule when [tools] is not empty. The fit counts
     * this text as fixed overhead. Empty by default.
     */
    fun systemOverhead(history: List<ChatMsg>, tools: List<ToolSpec>): String = ""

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
