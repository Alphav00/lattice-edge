package dev.lattice.edge.tools

import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ParamType
import dev.lattice.edge.model.ToolParamSpec
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

        /** The LiteRT-LM adapter binds every built-in tool in [LocalTools], the network ones included (S2). */
        val GEMMA_BINDABLE: Set<String> = (LocalTools.specs + LocalTools.networkSpecs).mapTo(LinkedHashSet()) { it.name }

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

        /** Qualified MCP tool names contain this separator: a server slug, two underscores, then the tool. */
        const val MCP_SEPARATOR = "__"

        /**
         * Gemma binds the local tools plus qualified MCP tools (names with [MCP_SEPARATOR]) that the
         * router requested; every other tool stays unbound.
         */
        fun forGemma(requested: List<ToolSpec>): ToolBinding {
            val seen = HashSet<String>()
            val bound = ArrayList<ToolSpec>()
            val unbound = ArrayList<String>()
            for (spec in requested) {
                if (!seen.add(spec.name)) continue
                if (spec.name in GEMMA_BINDABLE || MCP_SEPARATOR in spec.name) bound += spec else unbound += spec.name
            }
            return ToolBinding(bound, unbound)
        }
    }
}

/**
 * The tool-call allowance for one agent turn. One instance is shared by every engine stream in the
 * turn, so a fallback cannot start a fresh call window. Thread-safe.
 */
class ToolCallBudget(val maxCalls: Int = ToolDispatch.DEFAULT_MAX_CALLS) {
    init {
        require(maxCalls >= 1) { "maxCalls must be at least 1" }
    }

    private val attempts = AtomicInteger()

    /** The 1-based number of this attempt. */
    fun nextAttempt(): Int = attempts.incrementAndGet()

    /** Attempts made so far, including refused calls. */
    val used: Int get() = attempts.get()
}

/**
 * Runs the tools of one [ToolBinding] for one engine stream. Every call goes through [runner]
 * (in the app: AndroidToolRunner, which checks the arguments and asks ConfirmationBroker before any
 * side-effect tool) and is reported to [onEvent] as a [ChatEvent.ToolCall] followed by its
 * [ChatEvent.ToolResult] with the same id. Only on-device engines use it, so every call goes through
 * [ToolRunner.runOnDevice]. A call to a tool outside the binding is refused without reaching
 * [runner]. A call made after the stream stopped ([isActive] false) throws [CancellationException]
 * and runs nothing.
 */
class ToolDispatch(
    binding: ToolBinding,
    private val runner: ToolRunner,
    private val onEvent: suspend (ChatEvent) -> Unit,
    private val idPrefix: String = "call",
    private val isActive: () -> Boolean = { true },
    /** Used only when [turnBudget] is null; kept for direct callers and existing tests. */
    maxCalls: Int = DEFAULT_MAX_CALLS,
    /** The shared budget for this turn, or null to create a private one. */
    turnBudget: ToolCallBudget? = null,
) {
    private val specsByName = binding.bound.associateBy { it.name }
    private val seq = AtomicInteger()

    /** Swapped at the start of each turn when a kept conversation is reused. */
    @Volatile
    private var budget: ToolCallBudget = turnBudget ?: ToolCallBudget(maxCalls)

    /** Uses [next] for the rest of this stream. */
    fun useBudget(next: ToolCallBudget) {
        budget = next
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
                val attempt = budget.nextAttempt()
                if (attempt > budget.maxCalls) {
                    "Tool call limit (${budget.maxCalls}) reached for this turn; $name was NOT run. Answer the user with the results you have."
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

    /**
     * For engines that call tools synchronously on their own thread (LiteRT-LM's OpenApiTool.execute), which
     * leaves no way but to block that thread (hardening H3). The wait is bounded: after [timeoutMs] the tool is
     * cancelled and the model gets a sentence instead, and a stopped reply ([isActive] false, checked every
     * [pollMs]) cancels the tool at once, so a hung tool can never hold the engine thread. A failure is a
     * sentence too: an exception thrown back into the native callback would end the whole turn.
     */
    fun callBlocking(name: String, argumentsJson: String, timeoutMs: Long = BLOCKING_TIMEOUT_MS, pollMs: Long = STOP_POLL_MS): String {
        // Not a child of runBlocking: runBlocking waits for its children, so a tool stuck in blocking I/O that
        // ignores cancel would hold the engine thread past the timeout. Its own Job also keeps a throwing tool
        // from failing anything but itself; await rethrows, and the catch below makes it a sentence.
        val work = CoroutineScope(Dispatchers.IO).async { call(name, argumentsJson) }
        return runBlocking {
            val watcher = launch {
                while (coroutineContext.isActive) {
                    delay(pollMs)
                    if (!this@ToolDispatch.isActive()) { work.cancel(CancellationException("reply stopped")); break }
                }
            }
            try {
                withTimeoutOrNull(timeoutMs) { work.await() } ?: run {
                    work.cancel(CancellationException("tool timed out"))
                    val note = "Tool $name did not finish within ${timeoutMs / 1000} s and was stopped. Answer the user with the results you have."
                    onEvent(ChatEvent.ToolResult("", name, note))
                    note
                }
            } catch (e: CancellationException) {
                "Tool $name was stopped because the reply was stopped."
            } catch (e: Exception) {
                "Tool $name failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                watcher.cancel()
            }
        }
    }

    companion object {
        /** Enough for a normal multi-step turn, small enough to stop a tool loop well inside a phone's budget. */
        const val DEFAULT_MAX_CALLS = 12

        /** Covers a slow web fetch plus the user reading a confirm dialog; a tool past this is treated as hung. */
        const val BLOCKING_TIMEOUT_MS = 120_000L

        /** How often a blocked engine thread checks whether the reply was stopped. */
        const val STOP_POLL_MS = 200L
    }
}

/**
 * Reads a model's tool arguments against the [ToolSpec] before anything runs, and turns them into
 * the flat text arguments the on-device tools take. It is one parse, so a call cannot pass the check
 * with one shape and then run with another.
 *
 * A bad call is a failed tool result, not a crashed turn: every refusal is a sentence the model can
 * correct. Extra arguments are allowed (models add them) and pass through as text. A JSON null
 * counts as missing, never as the string "null".
 *
 * Leniency is limited to shapes real models send. A STRING argument may be a JSON array or object:
 * models send `decide` options as a list or a map, and one option per line is what [DecisionArgs]
 * reads. A whole number may be a number (300 or 300.0) or a numeric string ("300"), because both
 * engines and Open WebUI screen numbers as text.
 */
object ToolArgs {
    sealed interface Parsed {
        /** [args] is what a tool reads: present arguments as text, missing optional ones left out. */
        data class Ok(val args: Map<String, String?>) : Parsed
        data class Bad(val message: String) : Parsed
    }

    /** The checked, flattened arguments for [argumentsJson], or the refusal to return to the model. */
    fun parse(spec: ToolSpec, argumentsJson: String): Parsed {
        val element = runCatching { Json.parseToJsonElement(argumentsJson.ifBlank { "{}" }) }
            .getOrNull() ?: return Parsed.Bad("Invalid arguments for ${spec.name}: not valid JSON.")
        val obj = element as? JsonObject
            ?: return Parsed.Bad("Invalid arguments for ${spec.name}: expected a JSON object.")
        val args = LinkedHashMap<String, String?>()
        for (p in spec.params) {
            val v = obj[p.name]
            if (v == null || v is JsonNull) {
                if (p.required) return Parsed.Bad("Invalid arguments for ${spec.name}: ${p.name} is required.")
                continue
            }
            val text = text(p, v)
                ?: return Parsed.Bad("Invalid arguments for ${spec.name}: ${p.name} must be ${typeName(p.type)}.")
            args[p.name] = text
        }
        for ((key, value) in obj) if (key !in args) args[key] = flatten(value)
        if (spec.name == LocalTools.DECIDE) {
            val hasOptions = !args["options"].isNullOrBlank()
            val hasQuestion = !args["question"].isNullOrBlank()
            if (hasOptions && hasQuestion) {
                return Parsed.Bad("Invalid arguments for decide: give options or question, not both.")
            }
            if (!hasOptions && !hasQuestion) {
                return Parsed.Bad("Invalid arguments for decide: give options or question.")
            }
        }
        return Parsed.Ok(args)
    }

    /** Null when [argumentsJson] is acceptable for [spec], else the sentence [parse] refuses with. */
    fun validate(spec: ToolSpec, argumentsJson: String): String? =
        (parse(spec, argumentsJson) as? Parsed.Bad)?.message

    /** The text a tool reads for one argument; null when the value does not fit [p]'s type. */
    private fun text(p: ToolParamSpec, v: JsonElement): String? = when (p.type) {
        ParamType.STRING -> when (v) {
            is JsonPrimitive -> if (v.isString) v.content else null
            is JsonArray -> {
                val lines = ArrayList<String>(v.size)
                for (element in v) {
                    val item = element as? JsonPrimitive ?: return null
                    if (item is JsonNull) return null
                    lines += item.content
                }
                lines.joinToString("\n")
            }
            is JsonObject -> v.entries.joinToString("\n") { (key, value) ->
                if (value is JsonPrimitive && value !is JsonNull) "$key: ${value.content}" else key
            }
        }
        ParamType.INTEGER -> whole(v)?.toString()
        ParamType.NUMBER -> {
            val prim = v as? JsonPrimitive ?: return null
            if (prim is JsonNull || prim.content.toDoubleOrNull() == null) null else prim.content
        }
        ParamType.BOOLEAN -> {
            val prim = v as? JsonPrimitive ?: return null
            if (prim is JsonNull) null else prim.content.toBooleanStrictOrNull()?.toString()
        }
    }

    /** A whole number as a number or a numeric string; null for a fraction, a word, or another shape. */
    private fun whole(v: JsonElement): Long? {
        val prim = v as? JsonPrimitive ?: return null
        if (prim is JsonNull) return null
        val d = prim.content.toDoubleOrNull() ?: return null
        if (d % 1.0 != 0.0) return null
        return d.toLong()
    }

    /** An argument the spec does not name: kept as text so a tool can still read it. */
    private fun flatten(v: JsonElement): String? = when (v) {
        is JsonNull -> null
        is JsonPrimitive -> v.content
        else -> v.toString()
    }

    private fun typeName(type: ParamType): String = when (type) {
        ParamType.STRING -> "a string"
        ParamType.INTEGER -> "an integer"
        ParamType.NUMBER -> "a number"
        ParamType.BOOLEAN -> "a boolean"
    }
}
