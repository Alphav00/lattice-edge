package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile

fun interface NetworkMonitor {
    fun isOnline(): Boolean
}

data class RouterConfig(
    /** Above this estimated prompt size the conversation goes to OWUI (when allowed). */
    val localTokenLimit: Int = 3000,
    /** Plain chats up to this size prefer Gemini Nano; larger ones prefer Gemma. */
    val nanoTokenLimit: Int = 1200,
)

data class RouteRequest(
    val history: List<ChatMsg>,
    val mode: RouteMode = RouteMode.AUTO,
    val private: Boolean = false,
    val toolsEnabled: Boolean = true,
    val choice: ModelChoice = ModelChoice.Auto,
)

data class RouteDecision(
    val order: List<EngineId>,
    val reason: String,
    val needsTools: Boolean,
    val atMillis: Long = System.currentTimeMillis(),
)

sealed interface RouterEvent {
    data class Started(val engine: EngineId, val decision: RouteDecision) : RouterEvent
    data class FellBack(val from: EngineId, val to: EngineId, val reason: String) : RouterEvent
    data class Event(val engine: EngineId?, val event: ChatEvent) : RouterEvent
}

/**
 * Routing policy, in this order:
 *  1. Private toggle  -> on-device only (hard rule: beats every override; nothing leaves the phone).
 *  2. User override   -> Local: on-device chain. Remote: OWUI first, on-device as fallback.
 *  3. Auto: offline or OWUI health check fails -> on-device.
 *  4. Auto: long context (> localTokenLimit) or a cloud model picked -> OWUI, on-device as fallback.
 *  5. Auto otherwise -> on-device first, OWUI as last fallback when online.
 * Within on-device: Gemma when tools are needed or Nano is unavailable; Nano for short plain chat.
 * If an engine fails (before or mid-stream), the next engine in the order answers and the
 * reply is marked with the engine that actually answered.
 */
class Router(
    private val engines: Map<EngineId, ChatEngine>,
    private val network: NetworkMonitor,
    private val tools: List<ToolSpec>,
    private val config: RouterConfig = RouterConfig(),
) {
    private val _last = MutableStateFlow<RouteDecision?>(null)
    val lastDecision: StateFlow<RouteDecision?> = _last.asStateFlow()

    suspend fun decide(req: RouteRequest): RouteDecision {
        val lastUser = req.history.lastOrNull { it.role == Role.USER }?.content.orEmpty()
        val needsTools = req.toolsEnabled && ToolIntent.matches(lastUser)
        val tokens = estimateTokens(req.history)
        val preferredLocal = (req.choice as? ModelChoice.Local)?.engine
        val local = localChain(needsTools, tokens, preferredLocal)
        val online = network.isOnline()

        suspend fun owuiHealthy() = online && (engines[EngineId.OWUI]?.available() == true)
        fun localOnly(reason: String) = RouteDecision(local, reason, needsTools)
        fun remoteFirst(reason: String) = RouteDecision(listOf(EngineId.OWUI) + local, reason, needsTools)

        val decision = when {
            req.private -> localOnly("private: on-device only")
            req.mode == RouteMode.LOCAL || preferredLocal != null -> localOnly("user override: Local")
            req.mode == RouteMode.REMOTE ->
                if (!online) localOnly("Remote picked but offline")
                else if (!owuiHealthy()) localOnly("Remote picked but OWUI health check failed")
                else remoteFirst("user override: Remote")
            !online -> localOnly("offline")
            req.choice is ModelChoice.Remote || tokens > config.localTokenLimit -> {
                val why = if (req.choice is ModelChoice.Remote) "cloud model picked" else "long context (~$tokens tokens)"
                if (owuiHealthy()) remoteFirst(why) else localOnly("$why, but OWUI health check failed")
            }
            else -> RouteDecision(
                local + EngineId.OWUI,
                if (needsTools) "tools needed: Gemma" else "short plain chat: on-device",
                needsTools,
            )
        }
        val final = if (decision.order.isEmpty() && !req.private && online && owuiHealthy()) {
            RouteDecision(listOf(EngineId.OWUI), "no on-device engine ready: OWUI", needsTools)
        } else decision
        _last.value = final
        return final
    }

    fun run(req: RouteRequest): Flow<RouterEvent> = flow {
        val d = decide(req)
        if (d.order.isEmpty()) {
            emit(RouterEvent.Event(null, ChatEvent.Error("No engine available (${d.reason}). Download a model in Settings or connect OWUI.")))
            return@flow
        }
        var previous: EngineId? = null
        var lastError = ""
        for (id in d.order) {
            val engine = engines[id] ?: continue
            if (previous == null) emit(RouterEvent.Started(id, d))
            else emit(RouterEvent.FellBack(previous, id, lastError))

            val engineTools = when {
                id == EngineId.NANO -> emptyList()
                id == EngineId.OWUI && req.toolsEnabled -> tools
                d.needsTools -> tools
                else -> emptyList()
            }
            var failure: String? = null
            try {
                engine.stream(req.history, engineTools).transformWhile { ev ->
                    if (ev is ChatEvent.Error) { failure = ev.message; false }
                    else { emit(RouterEvent.Event(id, ev)); ev !is ChatEvent.Done }
                }.collect { emit(it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failure = e.message ?: e.javaClass.simpleName
            }
            val f = failure ?: return@flow
            previous = id
            lastError = "${id.label} failed: $f"
        }
        emit(RouterEvent.Event(previous, ChatEvent.Error("All engines failed. Last: $lastError")))
    }

    private suspend fun localChain(needsTools: Boolean, tokens: Int, preferred: EngineId?): List<EngineId> {
        val nanoOk = engines[EngineId.NANO]?.available() == true
        val gemmaOk = engines[EngineId.GEMMA]?.available() == true
        val base = when {
            preferred != null -> listOf(preferred) + listOf(EngineId.GEMMA, EngineId.NANO).filter { it != preferred }
            needsTools -> listOf(EngineId.GEMMA, EngineId.NANO)
            tokens <= config.nanoTokenLimit -> listOf(EngineId.NANO, EngineId.GEMMA)
            else -> listOf(EngineId.GEMMA, EngineId.NANO)
        }
        return base.filter { (it == EngineId.NANO && nanoOk) || (it == EngineId.GEMMA && gemmaOk) }
    }

    companion object {
        /** Rough size estimate: ~4 characters per token. */
        fun estimateTokens(history: List<ChatMsg>): Int = history.sumOf { it.content.length } / 4 + 1
    }
}
