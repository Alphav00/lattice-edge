package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.LocalLlmSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * [LocalLlmSession] on one of the app's on-device engines.
 *
 * Every call is a one-off turn: no conversation id, no tools, and only this call's two messages. The engine
 * then builds a new conversation and closes it afterwards ([ConversationReuse]), so nothing one app's chat
 * put in can reach the next call. It also closes the conversation a chat had kept, which costs that chat a
 * rebuild on its next turn.
 *
 * [load] runs in [scope], not in the caller: a cold load can outlast the router's timeout, and cancelling
 * one drops a half-loaded model. It finishes there, so a later call finds the model ready.
 */
class EngineLlmSession(
    private val engine: ChatEngine,
    /** Loads the model if needed; null when it is ready, else the reason it is not. */
    private val load: suspend () -> String?,
    private val scope: CoroutineScope,
) : LocalLlmSession {
    init {
        require(engine.id.local) { "${engine.id} is not an on-device engine" }
    }

    private val lock = Any()
    private var loading: Deferred<String?>? = null

    override suspend fun generate(system: String, user: String): String {
        pendingLoad().await()?.let { error("model not loaded: $it") }
        val reply = StringBuilder()
        engine.stream(
            listOf(ChatMsg(Role.SYSTEM, system), ChatMsg(Role.USER, user)),
            tools = emptyList(),
            turn = TurnContext(conversationId = null, maxTokens = REPLY_MAX_TOKENS),
        ).collect { event ->
            when (event) {
                is ChatEvent.Token -> reply.append(event.text)
                is ChatEvent.Error -> throw IllegalStateException(event.message, event.cause)
                else -> Unit
            }
        }
        return reply.toString()
    }

    /** One load at a time, however many callers gave up waiting for it. */
    private fun pendingLoad(): Deferred<String?> = synchronized(lock) {
        loading?.takeIf { it.isActive } ?: scope.async { load() }.also { loading = it }
    }

    companion object {
        /** Room for three chips, a draft, a digest and the JSON around them. */
        const val REPLY_MAX_TOKENS = 512
    }
}
