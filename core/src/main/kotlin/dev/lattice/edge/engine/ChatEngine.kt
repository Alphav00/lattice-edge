package dev.lattice.edge.engine

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow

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
}
