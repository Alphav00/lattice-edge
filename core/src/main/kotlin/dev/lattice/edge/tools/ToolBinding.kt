package dev.lattice.edge.tools

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ParamType
import dev.lattice.edge.model.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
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
    /** The most tool calls one turn may make. Small models can loop on a tool; this stops the loop. */
    private val maxCalls: Int = DEFAULT_MAX_CALLS,
) {
    private val specsByName = binding.bound.associateBy { it.name }
    private val seq = AtomicInteger()
    private val calls = AtomicInteger()

    init {
        require(maxCalls >= 1) { "maxCalls must be at least 1" }
    }

    suspend fun call(name: String, argumentsJson: String): String {
        val id = "${idPrefix}_${seq.incrementAndGet()}"
        val args = argumentsJson.ifBlank { "{}" }
        onEvent(ChatEvent.ToolCall(id, name, args))
        val result = when {
            name !in specsByName -> "Tool $name was not offered for this request. It was NOT run."
            else -> {
                if (!isActive()) throw CancellationException("Stream stopped; $name was not run")
                // Count every attempt, including bad arguments, so a model cannot spin on corrections.
                val attempt = calls.incrementAndGet()
                if (attempt > maxCalls) {
                    "Tool call limit ($maxCalls) reached for this turn; $name was NOT run. Answer the user with the results you have."
                } else {
                    // The runner checks the arguments against the spec, so the Open WebUI path gets
                    // the same check. Keeping it there also covers direct callers of the runner.
                    runner.runOnDevice(name, args)
                }
            }
        }
        onEvent(ChatEvent.ToolResult(id, name, result))
        // The model gets at most ContextBudget.TOOL_RESULT_MAX_CHARS of it, so one result cannot fill the window (#143).
        return ContextBudget.capToolResult(result)
    }

    companion object {
        /** Enough for a normal multi-step turn, small enough to stop a tool loop well inside a phone's budget. */
        const val DEFAULT_MAX_CALLS = 12
    }
}

/**
 * Checks a model's tool arguments against the [ToolSpec] before anything runs. The result is a
 * sentence the model can correct, not an exception: a bad call is a failed tool result, never a
 * crashed turn. Extra arguments are allowed (models add them); required ones and their JSON types
 * are not. A numeric string is accepted for INTEGER/NUMBER because both engines and Open WebUI
 * commonly send numbers as strings, and [dev.lattice.edge.tools.AndroidToolRunner] reads them as text.
 */
object ToolArgs {
    /** Null when [argumentsJson] is acceptable for [spec], else a message that says what to fix. */
    fun validate(spec: ToolSpec, argumentsJson: String): String? {
        val element = runCatching { Json.parseToJsonElement(argumentsJson.ifBlank { "{}" }) }
            .getOrNull() ?: return "Invalid arguments for ${spec.name}: not valid JSON."
        val obj = element as? JsonObject
            ?: return "Invalid arguments for ${spec.name}: expected a JSON object."
        for (p in spec.params) {
            val v = obj[p.name]
            if (v == null || v is JsonNull) {
                if (p.required) return "Invalid arguments for ${spec.name}: ${p.name} is required."
                continue
            }
            if (v !is JsonPrimitive) {
                return "Invalid arguments for ${spec.name}: ${p.name} must be ${typeName(p.type)}."
            }
            val ok = when (p.type) {
                ParamType.STRING -> v.isString
                ParamType.INTEGER -> if (v.isString) v.content.toLongOrNull() != null else v.longOrNull != null
                ParamType.NUMBER -> v.doubleOrNull != null
                ParamType.BOOLEAN -> v.booleanOrNull != null
            }
            if (!ok) return "Invalid arguments for ${spec.name}: ${p.name} must be ${typeName(p.type)}."
        }
        return null
    }

    private fun typeName(type: ParamType): String = when (type) {
        ParamType.STRING -> "a string"
        ParamType.INTEGER -> "an integer"
        ParamType.NUMBER -> "a number"
        ParamType.BOOLEAN -> "a boolean"
    }
}
