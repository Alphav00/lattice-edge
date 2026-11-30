package dev.lattice.edge.chat

import dev.lattice.edge.data.MessageDao
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class StreamingReply(
    val text: String = "",
    val engine: EngineId? = null,
    val fallbackFrom: EngineId? = null,
    val reason: String? = null,
    val toolNote: String? = null,
)

/**
 * The one conversation shared by every engine. Each send stores the user message, routes it,
 * streams the reply into [streaming], then stores the reply tagged with the engine that answered.
 * Switching engines never loses history because history is read from Room, not from an engine.
 */
class ChatRepository(
    private val dao: MessageDao,
    private val router: Router,
    private val settings: SettingsRepository,
) {
    val messages: Flow<List<MessageEntity>> = dao.observeAll()

    private val _streaming = MutableStateFlow<StreamingReply?>(null)
    val streaming: StateFlow<StreamingReply?> = _streaming.asStateFlow()

    private val oneAtATime = Mutex()

    suspend fun send(text: String): String = oneAtATime.withLock {
        val s = settings.snapshot()
        dao.insert(MessageEntity(role = Role.USER.name, content = text))
        val history = dao.recentForHistory(HISTORY_LIMIT).map {
            ChatMsg(Role.valueOf(it.role), it.content, it.engine?.let { e -> runCatching { EngineId.valueOf(e) }.getOrNull() })
        }
        var reply = StreamingReply()
        var error: String? = null
        _streaming.value = reply
        try {
            router.run(RouteRequest(history, s.routeMode, s.privateMode, s.toolsEnabled, s.choice)).collect { ev ->
                reply = when (ev) {
                    is RouterEvent.Started -> reply.copy(engine = ev.engine, reason = ev.decision.reason)
                    is RouterEvent.FellBack -> reply.copy(text = "", engine = ev.to, fallbackFrom = reply.fallbackFrom ?: ev.from)
                    is RouterEvent.Event -> when (val e = ev.event) {
                        is ChatEvent.Token -> reply.copy(text = reply.text + e.text)
                        is ChatEvent.ToolCall -> reply.copy(toolNote = listOfNotNull(reply.toolNote, e.name).joinToString(", "))
                        is ChatEvent.Error -> { error = e.message; reply }
                        ChatEvent.Done -> reply
                    }
                }
                _streaming.value = reply
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            error = "Cancelled"
            throw e
        } catch (e: Exception) {
            error = e.message ?: e.javaClass.simpleName
        } finally {
            withContext(NonCancellable) {
                val failed = reply.text.isBlank()
                dao.insert(
                    MessageEntity(
                        role = Role.ASSISTANT.name,
                        content = if (failed) "[error] ${error ?: "no reply"}" else reply.text,
                        engine = reply.engine?.name,
                        fallbackFrom = reply.fallbackFrom?.name,
                        routeReason = listOfNotNull(reply.reason, reply.toolNote?.let { "tools: $it" }).joinToString("; "),
                        isError = failed,
                    ),
                )
                _streaming.value = null
            }
        }
        reply.text.ifBlank { "[error] ${error ?: "no reply"}" }
    }

    private companion object { const val HISTORY_LIMIT = 40 }
}
