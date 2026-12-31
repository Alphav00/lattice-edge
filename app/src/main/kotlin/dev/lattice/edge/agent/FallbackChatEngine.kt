package dev.lattice.edge.agent

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.engine.TurnContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * A [ChatEngine] that runs [primary] first and, if it fails, runs [fallback] once. The two engines
 * are tried in order; only one answer is delivered.
 *
 * Tokens from the primary stream pass through as they arrive. A real failure (an error event, a
 * missing Done, or an exception) hands the turn to the fallback; cancellation is re-thrown so a
 * stop or a timeout never starts the fallback.
 */
class FallbackChatEngine(
    private val primary: ChatEngine,
    private val fallback: ChatEngine,
) : ChatEngine {
    override val id
        get() = if (usedFallback) fallback.id else primary.id

    @Volatile
    private var usedFallback: Boolean = false

    override suspend fun available(): Boolean =
        primary.available() || fallback.available()

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
        stream(history, tools, TurnContext())

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
        var failed = false
        var sawDone = false
        try {
            primary.stream(history, tools, turn).collect { ev ->
                when (ev) {
                    is ChatEvent.Error -> failed = true
                    is ChatEvent.Done -> sawDone = true
                    else -> Unit
                }
                if (ev !is ChatEvent.Error) emit(ev)
            }
            if (!sawDone) failed = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
        }
        if (!failed) {
            usedFallback = false
        } else {
            usedFallback = true
            fallback.stream(history, tools, turn).collect { emit(it) }
        }
    }

    override val contextTokens: Int?
        get() = if (usedFallback) (fallback.contextTokens ?: primary.contextTokens) else (primary.contextTokens ?: fallback.contextTokens)

    override val replyTokens: Int?
        get() = if (usedFallback) (fallback.replyTokens ?: primary.replyTokens) else (primary.replyTokens ?: fallback.replyTokens)

    override suspend fun prepareContextWindow() {
        if (usedFallback) fallback.prepareContextWindow() else primary.prepareContextWindow()
    }
}