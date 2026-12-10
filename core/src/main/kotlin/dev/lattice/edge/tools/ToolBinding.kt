package dev.lattice.edge.tools

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ToolSpec
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

/**
 * Engine-to-tool binding shared by the on-device engines.
 *
 * Each engine's vendor adapter can bind some tool names natively ([NANO_BINDABLE], [GEMMA_BINDABLE]).
 * For one call, [bind] keeps only the tools the router requested that the adapter can bind, so an
 * engine never exposes a tool that was not asked for. Every bound tool runs through [ToolDispatch].
 */
data class ToolBinding(
    /** Requested tools the engine binds, in request order, one per name. */
    val bound: List<ToolSpec>,
    /** Requested tool names the engine cannot bind; they are left out of the call. */
    val unbound: List<String>,
) {
    val names: Set<String> = bound.mapTo(LinkedHashSet()) { it.name }

    companion object {
        /** The ML Kit Prompt API adapter in this app has no tool-calling path, so Nano binds none. */
        val NANO_BINDABLE: Set<String> = emptySet()

        /** The LiteRT-LM adapter binds every on-device tool in [LocalTools]. */
        val GEMMA_BINDABLE: Set<String> = LocalTools.specs.mapTo(LinkedHashSet()) { it.name }

        fun bind(requested: List<ToolSpec>, bindable: Set<String>): ToolBinding {
            val seen = HashSet<String>()
            val bound = ArrayList<ToolSpec>()
            val unbound = ArrayList<String>()
            for (spec in requested) {
                if (!seen.add(spec.name)) continue
                if (spec.name in bindable) bound += spec else unbound += spec.name
            }
            return ToolBinding(bound, unbound)
        }

        fun forNano(requested: List<ToolSpec>): ToolBinding = bind(requested, NANO_BINDABLE)

        fun forGemma(requested: List<ToolSpec>): ToolBinding = bind(requested, GEMMA_BINDABLE)
    }
}

/**
 * Runs the tools of one [ToolBinding] for one engine stream. Every call goes through [runner]
 * (in the app: AndroidToolRunner, which asks ConfirmationBroker before any side-effect tool) and is
 * reported to [onEvent] as a [ChatEvent.ToolCall] followed by its [ChatEvent.ToolResult] with the
 * same id. Only on-device engines use it, so every call goes through [ToolRunner.runOnDevice].
 * A call to a tool outside the binding is refused without reaching [runner]. A call made
 * after the stream stopped ([isActive] false) throws [CancellationException] and runs nothing.
 */
class ToolDispatch(
    binding: ToolBinding,
    private val runner: ToolRunner,
    private val onEvent: suspend (ChatEvent) -> Unit,
    private val idPrefix: String = "call",
    private val isActive: () -> Boolean = { true },
) {
    private val allowed = binding.names
    private val seq = AtomicInteger()

    suspend fun call(name: String, argumentsJson: String): String {
        val id = "${idPrefix}_${seq.incrementAndGet()}"
        val args = argumentsJson.ifBlank { "{}" }
        onEvent(ChatEvent.ToolCall(id, name, args))
        val result = if (name in allowed) {
            if (!isActive()) throw CancellationException("Stream stopped; $name was not run")
            runner.runOnDevice(name, args)
        } else {
            "Tool $name was not offered for this request. It was NOT run."
        }
        onEvent(ChatEvent.ToolResult(id, name, result))
        // The model gets at most ContextBudget.TOOL_RESULT_MAX_CHARS of it, so one result cannot fill the window (#143).
        return ContextBudget.capToolResult(result)
    }
}
