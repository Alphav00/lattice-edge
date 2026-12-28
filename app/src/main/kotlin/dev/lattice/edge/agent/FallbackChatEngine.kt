package dev.lattice.edge.agent

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.engine.TurnContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * A [ChatEngine] that runs [primary] first and, if it fails, runs [fallback] once. The two engines
 * are tried in order; only one answer is delivered.
 */
class FallbackChatEngine(
    private val primary: ChatEngine,
    private val fallback: ChatEngine,
) : ChatEngine {
    override val id = primary.id

    override suspend fun available(): Boolean =
        primary.available() || fallback.available()

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
        stream(history, tools, TurnContext())

    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
        val primaryEvents = ArrayList<ChatEvent>()
        var failed = false
        try {
            primary.stream(history, tools, turn).collect { ev ->
                primaryEvents += ev
                if (ev is ChatEvent.Error) failed = true
            }
            if (primaryEvents.none { it is ChatEvent.Done }) failed = true
        } catch (e: Exception) {
            failed = true
        }
        if (!failed) {
            primaryEvents.forEach { emit(it) }
        } else {
            fallback.stream(history, tools, turn).collect { emit(it) }
        }
    }

    override val contextTokens: Int?
        get() = primary.contextTokens ?: fallback.contextTokens

    override val replyTokens: Int?
        get() = primary.replyTokens ?: fallback.replyTokens

    override suspend fun prepareContextWindow() {
        primary.prepareContextWindow()
    }
}
