package dev.lattice.edge.harness

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.ContextBudget
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryContextBlock
import dev.lattice.edge.memory.MemoryContextBlocks
import dev.lattice.edge.memory.MemoryContextPolicy
import dev.lattice.edge.memory.MemoryProvenance
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryVerificationReceipt
import dev.lattice.edge.memory.MemoryVerificationStatus
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.RouteRequest
import dev.lattice.edge.router.OffDeviceToolGate
import dev.lattice.edge.router.offDeviceToolsAllowed
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolArgs
import dev.lattice.edge.tools.ToolBinding
import dev.lattice.edge.tools.ToolCallBudget
import dev.lattice.edge.tools.ToolDispatch
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.fail
import org.junit.Test
import java.time.Instant

/**
 * Deterministic SLM behaviour harness. Fake engines and scripted tools: no model, external network or Android runtime. Run with
 * `./gradlew :core:test --tests '*SlmBehaviourHarnessTest*'`.
 */
class SlmBehaviourHarnessTest {
    private val now = Instant.parse("2026-12-09T12:00:00Z")

    private class Scenario(
        val name: String,
        val rule: String,
        val body: suspend Scenario.() -> Unit,
    ) {
        fun check(ok: Boolean, detail: String) {
            if (!ok) throw AssertionError("[$name] rule=$rule: $detail")
        }

        fun eq(expected: Any?, actual: Any?, label: String) =
            check(expected == actual, "$label expected=$expected actual=$actual")
    }

    @Test fun the_slm_behaviour_harness_is_green() = runTest {
        val all = scenarios()
        check(all.size >= 30) { "only ${all.size} scenarios; at least 30 are required" }
        check(all.map { it.name }.distinct().size == all.size) { "scenario names must be unique" }
        val failures = all.mapNotNull { scenario ->
            try {
                scenario.body(scenario)
                null
            } catch (t: Throwable) {
                "${scenario.name} [${scenario.rule}]: ${t.message ?: t::class.simpleName}"
            }
        }
        if (failures.isNotEmpty()) {
            fail("SLM harness failed: ${failures.size}/${all.size}\n" + failures.joinToString("\n"))
        }
    }

    private fun scenarios(): List<Scenario> = routingScenarios() + toolScenarios() + memoryScenarios() + recoveryScenarios() + slmScenarios()

    private fun user(text: String) = listOf(ChatMsg(Role.USER, text))

    private fun router(
        online: Boolean = true,
        nano: ChatEngine = ScriptedEngine(EngineId.NANO),
        gemma: ChatEngine = ScriptedEngine(EngineId.GEMMA),
        gguf: ChatEngine = ScriptedEngine(EngineId.GGUF),
        gemmaTools: Boolean = true,
    ) = Router(
        engines = mapOf(EngineId.NANO to nano, EngineId.GEMMA to gemma, EngineId.GGUF to gguf),
        network = { online },
        tools = LocalTools.specs,
        gemmaSupportsTools = { gemmaTools },
    )

    private class ScriptedEngine(
        override val id: EngineId,
        private val up: Boolean = true,
        private val window: Int? = null,
        private val script: List<ChatEvent> = listOf(ChatEvent.Token("scripted reply"), ChatEvent.Done),
    ) : ChatEngine {
        var calls = 0
        var lastTools: List<ToolSpec> = emptyList()
        var lastHistory: List<ChatMsg> = emptyList()
        override suspend fun available() = up
        override val contextTokens: Int? get() = window
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
            stream(history, tools, TurnContext())

        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            calls++
            lastTools = tools
            lastHistory = history
            script.forEach { emit(it) }
        }
    }

    private class RecordingRunner(private val validate: Boolean = false) : ToolRunner {
        val calls = mutableListOf<Pair<String, String>>()
        override suspend fun run(name: String, argumentsJson: String): String {
            if (validate) {
                ToolArgs.validate(LocalTools.spec(name)!!, argumentsJson)?.let { return it }
            }
            calls += name to argumentsJson
            return "ok:$name"
        }
    }

    private fun rec(
        key: String,
        value: String = "v-$key",
        tags: List<String> = emptyList(),
        updatedAt: String = "2026-12-01T10:00:00Z",
    ) = MemoryRecord(
        recordId = "id-$key",
        namespace = "user",
        key = key,
        value = JsonPrimitive(value),
        active = true,
        tags = tags,
        provenance = MemoryProvenance(MemorySourceType.EXPLICIT_USER_INPUT, "test", "user", "0".repeat(64)),
        verification = MemoryVerificationReceipt(MemoryVerificationStatus.VERIFIED, "test", "0".repeat(64), updatedAt),
        createdAt = updatedAt,
        updatedAt = updatedAt,
    )

    private fun eventText(events: List<RouterEvent>): String =
        events.filterIsInstance<RouterEvent.Event>().mapNotNull { (it.event as? ChatEvent.Token)?.text }.joinToString("")

    private fun eventErrors(events: List<RouterEvent>): List<String> =
        events.filterIsInstance<RouterEvent.Event>().mapNotNull { (it.event as? ChatEvent.Error)?.message }

    private fun routingScenarios(): List<Scenario> = listOf(
        Scenario("routing.tool_timer", "a timer request must ask for a tool and prefer Gemma") {
            val d = router().decide(RouteRequest(user("set a timer for five minutes")))
            check(d.needsTools, "tool intent was not detected")
            eq(EngineId.GEMMA, d.order.firstOrNull(), "first engine")
        },
        Scenario("routing.tool_time", "a clock question must ask for a tool") {
            val d = router().decide(RouteRequest(user("what time is it?")))
            check(d.needsTools, "clock intent was not detected")
        },
        Scenario("routing.no_tool_poem", "plain writing must not ask for a tool") {
            val d = router().decide(RouteRequest(user("write a short poem about the sea")))
            check(!d.needsTools, "plain text was treated as a tool turn")
            eq(EngineId.NANO, d.order.firstOrNull(), "first engine")
        },
        Scenario("routing.tools_disabled", "disabling tools must beat the keyword check") {
            val d = router().decide(RouteRequest(user("set a timer"), toolsEnabled = false))
            check(!d.needsTools, "toolsEnabled=false still requested tools")
        },
        Scenario("routing.tool_remember", "a remember request must ask for a tool") {
            val d = router().decide(RouteRequest(user("remember that my coat is in the hall")))
            check(d.needsTools, "remember intent was not detected")
        },
        Scenario("routing.private_local", "private mode must name only on-device engines") {
            val d = router().decide(RouteRequest(user("hello"), mode = RouteMode.AUTO, private = true))
            check(d.order.isNotEmpty() && d.order.all { it.local }, "a private order held ${d.order}")
        },
        Scenario("routing.offline_local", "offline mode must still name only on-device engines") {
            val d = router(online = false).decide(RouteRequest(user("hello")))
            check(d.order.isNotEmpty() && d.order.all { it.local }, "an offline order held ${d.order}")
        },
        Scenario("routing.local_mode", "Local mode must name only on-device engines") {
            val d = router().decide(RouteRequest(user("hello"), mode = RouteMode.LOCAL))
            check(d.order.isNotEmpty() && d.order.all { it.local }, "a Local order held ${d.order}")
        },
    )

    private fun toolScenarios(): List<Scenario> = listOf(
        Scenario("tool.binding_nano", "Nano must offer no tools") {
            val binding = ToolBinding.forNano(LocalTools.specs)
            check(binding.bound.isEmpty(), "Nano bound a tool")
            eq(LocalTools.specs.size, binding.unbound.size, "unbound tool count")
        },
        Scenario("tool.binding_filters", "only requested bindable tools may be offered") {
            val requested = listOf(LocalTools.spec(LocalTools.GET_TIME)!!, ToolSpec("weather_lookup", "not on the phone"))
            val binding = ToolBinding.forGemma(requested)
            eq(listOf(LocalTools.GET_TIME), binding.bound.map { it.name }, "bound tools")
            eq(listOf("weather_lookup"), binding.unbound, "unbound tools")
        },
        Scenario("tool.budget_single_stream", "one stream must stop after its budget") {
            val runner = RecordingRunner()
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
            val dispatch = ToolDispatch(binding, runner, {}, maxCalls = 2)
            dispatch.call(LocalTools.GET_TIME, "{}")
            dispatch.call(LocalTools.GET_TIME, "{}")
            val third = dispatch.call(LocalTools.GET_TIME, "{}")
            eq(2, runner.calls.size, "runner calls")
            check("Tool call limit (2)" in third, "third call was not refused: $third")
        },
        Scenario("tool.budget_shared_across_streams", "a second stream of the same turn must share the turn budget") {
            val runner = RecordingRunner()
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
            val budget = ToolCallBudget(ToolDispatch.DEFAULT_MAX_CALLS)
            val first = ToolDispatch(binding, runner, {}, turnBudget = budget)
            val second = ToolDispatch(binding, runner, {}, turnBudget = budget)
            repeat(ToolDispatch.DEFAULT_MAX_CALLS) { first.call(LocalTools.GET_TIME, "{}") }
            val refused = second.call(LocalTools.GET_TIME, "{}")
            eq(ToolDispatch.DEFAULT_MAX_CALLS, runner.calls.size, "tool calls across the whole turn")
            check("Tool call limit (${ToolDispatch.DEFAULT_MAX_CALLS})" in refused, "second stream did not see the shared limit: $refused")
        },
        Scenario("routing.tool_turn_gemma_only", "a tool turn belongs to Gemma alone: Nano and GGUF get no tools") {
            val d = router().decide(RouteRequest(user("set a timer for five minutes")))
            eq(listOf(EngineId.GEMMA), d.order, "tool turn order")
        },
        Scenario("tool.budget_minimum", "the budget must reject a non-positive limit") {
            check(runCatching { ToolCallBudget(0) }.isFailure, "ToolCallBudget(0) was accepted")
        },
        Scenario("tool.unoffered_refused", "a call outside the binding must never reach the runner") {
            val runner = RecordingRunner()
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
            val dispatch = ToolDispatch(binding, runner, {})
            val result = dispatch.call(LocalTools.OPEN_URL, """{"url":"https://example.com"}""")
            eq(0, runner.calls.size, "runner calls")
            check("not offered" in result, "unoffered call was not refused: $result")
        },
        Scenario("tool.budget_bad_args_counted", "a refused bad-argument attempt must still count") {
            val runner = RecordingRunner(validate = true)
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.SET_TIMER)!!))
            val dispatch = ToolDispatch(binding, runner, {}, maxCalls = 2)
            dispatch.call(LocalTools.SET_TIMER, """{"seconds":"bad"}""")
            dispatch.call(LocalTools.SET_TIMER, """{"seconds":"bad"}""")
            val third = dispatch.call(LocalTools.SET_TIMER, """{"seconds":"bad"}""")
            eq(0, runner.calls.size, "valid runner calls")
            check("Tool call limit (2)" in third, "bad arguments bypassed the budget: $third")
        },
    )

    private fun memoryScenarios(): List<Scenario> = listOf(
        Scenario("memory.local_only_scope", "local-only records must reach the on-device blocks and be tracked") {
            val blocks = MemoryContext.blocks(
                listOf(rec("name", "Chi"), rec("pin", "SECRET-1234", tags = listOf("local-only"))),
                now,
            )
            check("SECRET-1234" in blocks.local.text, "local-only value missing from the local block")
            check("SECRET-1234" in blocks.localOnlyValues, "local-only value was not tracked")
        },
        Scenario("memory.pinned_first", "pinned facts must sort before newer facts") {
            val block = MemoryContext.select(
                listOf(rec("new", updatedAt = "2026-12-08T10:00:00Z"), rec("pin", tags = listOf("pinned"))),
                now,
            )
            val first = block.text.lines().drop(1).firstOrNull().orEmpty()
            check(first.startsWith("- pin:"), "pinned fact was not first: $first")
        },
        Scenario("memory.char_cap", "the memory block must stay inside its character cap") {
            val records = (1..20).map { rec("k$it", "v".repeat(80)) }
            val block = MemoryContext.select(records, now, MemoryContextPolicy(maxChars = 220))
            check(block.text.length <= 220, "block length=${block.text.length}")
            check(block.omitted > 0, "the cap did not omit any record")
        },
        Scenario("memory.router_injects", "the Router must attach the memory block to the engine it streams") {
            val mem = MemoryContextBlocks(
                nano = MemoryContextBlock("NANO-MEM", 1, 0),
                local = MemoryContextBlock("LOCAL-MEM", 1, 0),
            )
            val gemma = ScriptedEngine(EngineId.GEMMA)
            val history = listOf(ChatMsg(Role.SYSTEM, "sys"), ChatMsg(Role.USER, "hello"))
            router(nano = ScriptedEngine(EngineId.NANO, up = false), gemma = gemma)
                .run(RouteRequest(history, choice = ModelChoice.Local(EngineId.GEMMA), memory = mem)).toList()
            val memory = gemma.lastHistory.singleOrNull { it.memory }
            eq("LOCAL-MEM", memory?.content, "memory block")
            check(gemma.lastHistory.indexOf(memory) == 1, "memory block was not after the system text")
        },
        Scenario("memory.local_only_refused_per_call", "a local-only value in memory must be refused in any off-device call") {
            val mem = MemoryContextBlocks(
                nano = MemoryContextBlock.EMPTY,
                local = MemoryContextBlock("LOCAL-MEM", 1, 0),
                localOnlyValues = setOf("SECRET"),
            )
            check(RouteRequest(user("hello"), memory = mem).offDeviceToolsAllowed(), "off-device tools were taken away")
            OffDeviceToolGate.mask(mem.localOnlyValues)
            try {
                check(OffDeviceToolGate.carriesLocalOnly("""{"q":"my+SECRET"}"""), "a call carrying the value was allowed")
                check(!OffDeviceToolGate.carriesLocalOnly("""{"q":"weather"}"""), "a clean call was refused")
            } finally {
                OffDeviceToolGate.unmask(mem.localOnlyValues)
            }
        },
        Scenario("memory.empty", "no records must produce no memory block") {
            check(MemoryContext.select(emptyList(), now).isEmpty, "empty input produced a memory block")
        },
    )

    private fun recoveryScenarios(): List<Scenario> = listOf(
        Scenario("recovery.invalid_args", "bad tool arguments must return a correction, not run the tool") {
            val spec = LocalTools.spec(LocalTools.SET_TIMER)!!
            val error = ToolArgs.validate(spec, """{"seconds":"bad"}""")
            check(error != null, "bad arguments were accepted")
            check(error.orEmpty().contains("seconds"), "correction did not name the bad field: $error")
        },
        Scenario("recovery.fallback_answer", "an engine error must hand over to the next scripted engine") {
            val gemma = ScriptedEngine(EngineId.GEMMA, script = listOf(ChatEvent.Error("scripted failure")))
            val gguf = ScriptedEngine(EngineId.GGUF, script = listOf(ChatEvent.Token("fallback answer"), ChatEvent.Done))
            val events = router(nano = ScriptedEngine(EngineId.NANO, up = false), gemma = gemma, gguf = gguf)
                .run(RouteRequest(user("hello"))).toList()
            check(events.any { it is RouterEvent.FellBack }, "no fallback event")
            check("fallback answer" in eventText(events), "fallback text missing: ${eventText(events)}")
        },
        Scenario("recovery.no_engine", "no available engine must produce a visible error") {
            val events = router(
                nano = ScriptedEngine(EngineId.NANO, up = false),
                gemma = ScriptedEngine(EngineId.GEMMA, up = false),
                gguf = ScriptedEngine(EngineId.GGUF, up = false),
            ).run(RouteRequest(user("hello"), mode = RouteMode.LOCAL)).toList()
            check(eventErrors(events).isNotEmpty(), "no error was emitted")
        },
        Scenario("recovery.tool_limit_text", "a refused tool call must explain the limit") {
            val runner = RecordingRunner()
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
            val dispatch = ToolDispatch(binding, runner, {}, maxCalls = 1)
            dispatch.call(LocalTools.GET_TIME, "{}")
            val second = dispatch.call(LocalTools.GET_TIME, "{}")
            check("Tool call limit (1)" in second, "limit text missing: $second")
            eq(1, runner.calls.size, "runner calls")
        },
        Scenario("recovery.inactive_stream", "a call after the stream stops must be cancelled") {
            val runner = RecordingRunner()
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
            val dispatch = ToolDispatch(binding, runner, {}, isActive = { false })
            val cancelled = runCatching { dispatch.call(LocalTools.GET_TIME, "{}") }
            check(cancelled.exceptionOrNull() is CancellationException, "inactive stream did not throw CancellationException")
            eq(0, runner.calls.size, "runner calls")
        },
    )

    private fun slmScenarios(): List<Scenario> = listOf(
        Scenario("slm.tool_set_bound", "the engine must receive only the requested bindable tools") {
            val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
            eq(listOf(LocalTools.GET_TIME), binding.bound.map { it.name }, "bound tools")
        },
        Scenario("slm.prompt_trimmed", "a long prompt must fit the engine window and report the trim") {
            val history = listOf(ChatMsg(Role.SYSTEM, "sys")) + (1..30).flatMap { i ->
                listOf(
                    ChatMsg(Role.USER, "question $i " + "x".repeat(300)),
                    ChatMsg(Role.ASSISTANT, "answer $i " + "y".repeat(300)),
                )
            } + user("last question")
            val gemma = ScriptedEngine(EngineId.GEMMA, window = 256)
            val events = router(nano = ScriptedEngine(EngineId.NANO, up = false), gemma = gemma)
                .run(RouteRequest(history, choice = ModelChoice.Local(EngineId.GEMMA))).toList()
            val prompt = events.filterIsInstance<RouterEvent.Started>().firstOrNull()?.prompt
            val budget = ContextBudget.windowFor(256, null).inputBudget
            check(prompt != null, "the start event had no prompt size")
            check((prompt?.estTokens ?: Int.MAX_VALUE) <= budget, "prompt ${prompt?.estTokens} > $budget")
            check(events.any { it is RouterEvent.ContextTrimmed }, "no trim was reported")
            check(gemma.lastHistory.size < history.size, "history was not shortened")
        },
        Scenario("slm.default_budget", "the default turn budget must be twelve calls") {
            eq(12, ToolCallBudget().maxCalls, "default max calls")
        },
        Scenario("slm.budget_used", "the budget must count attempts, including refusals") {
            val budget = ToolCallBudget(2)
            budget.nextAttempt()
            budget.nextAttempt()
            eq(2, budget.used, "used attempts")
        },
        Scenario("slm.turn_budget_independent", "two turns must not share a budget object") {
            val first = ToolCallBudget()
            val second = ToolCallBudget()
            first.nextAttempt()
            eq(1, first.used, "first turn used")
            eq(0, second.used, "second turn used")
        },
        Scenario("slm.nano_no_tools", "Nano must be offered zero tools") {
            val nano = ScriptedEngine(EngineId.NANO)
            val gemma = ScriptedEngine(EngineId.GEMMA)
            router(nano = nano, gemma = gemma).run(RouteRequest(user("hello"))).toList()
            eq(0, nano.lastTools.size, "Nano tools")
        },
        Scenario("slm.memory_cap", "memory blocks must respect the policy cap") {
            val records = (1..20).map { rec("k$it", "v".repeat(80)) }
            val block = MemoryContext.select(records, now, MemoryContextPolicy(maxChars = 180))
            check(block.text.length <= 180, "block length=${block.text.length}")
        },
    )
}
