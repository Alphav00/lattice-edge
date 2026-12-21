package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * A [ChatEngine] for the JVM tests: it records the history and the tools it was given and replays [script].
 * Shared by the router tests and the cloud-boundary table (#281) so both record the same way.
 */
class FakeEngine(
    override val id: EngineId,
    var up: Boolean = true,
    val script: List<ChatEvent> = listOf(ChatEvent.Token("hi from ${id.name}"), ChatEvent.Done),
) : ChatEngine {
    var calls = 0
    var lastTools: List<ToolSpec> = emptyList()
    var lastHistory: List<ChatMsg> = emptyList()
    /** Whether off-device tools could run while this engine answered ([OffDeviceToolGate]); null before a call. */
    var gateOpenAtCall: Boolean? = null
    /** Arguments a test asks the per-call check about while this engine answers; the answer lands in [callRefusedAtCall]. */
    var probeArguments: String? = null
    var callRefusedAtCall: Boolean? = null
    /** A clean call asked about in the same turn (Chi: the per-call check must not refuse it); see [cleanRefusedAtCall]. */
    var cleanProbe: String? = null
    var cleanRefusedAtCall: Boolean? = null
    override suspend fun available() = up
    override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
        calls++; lastTools = tools; lastHistory = history; gateOpenAtCall = OffDeviceToolGate.open
        probeArguments?.let { callRefusedAtCall = OffDeviceToolGate.carriesLocalOnly(it) }
        cleanProbe?.let { cleanRefusedAtCall = OffDeviceToolGate.carriesLocalOnly(it) }
        script.forEach { emit(it) }
    }
}
