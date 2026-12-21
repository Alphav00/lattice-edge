package dev.lattice.edge.tools

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import kotlin.coroutines.cancellation.CancellationException
import org.junit.Test

class ToolBindingTest {
    private fun spec(name: String) = LocalTools.spec(name)!!
    private fun names(b: ToolBinding) = b.bound.map { it.name }

    @Test fun gemma_binds_only_the_requested_tools_in_request_order() {
        val b = ToolBinding.forGemma(listOf(spec(LocalTools.RECALL), spec(LocalTools.GET_TIME)))
        assertEquals(listOf(LocalTools.RECALL, LocalTools.GET_TIME), names(b))
        assertEquals(emptyList<String>(), b.unbound)
    }

    @Test fun gemma_binds_the_full_set_only_when_the_full_set_is_requested() {
        assertEquals(LocalTools.specs.map { it.name }, names(ToolBinding.forGemma(LocalTools.specs)))
    }

    @Test fun gemma_binds_nothing_when_no_tools_are_requested() {
        val b = ToolBinding.forGemma(emptyList())
        assertTrue(b.bound.isEmpty())
        assertTrue(b.names.isEmpty())
    }

    @Test fun gemma_leaves_out_tools_it_cannot_bind() {
        val b = ToolBinding.forGemma(listOf(ToolSpec("weather_lookup", "not on the phone"), spec(LocalTools.SET_TIMER)))
        assertEquals(listOf(LocalTools.SET_TIMER), names(b))
        assertEquals(listOf("weather_lookup"), b.unbound)
    }

    @Test fun gemma_binds_requested_mcp_tools_with_qualified_names() {
        val mcp = ToolSpec("lattice_portal__search", "Search the portal.", sideEffect = false, example = "lattice_portal__search {}")
        val b = ToolBinding.forGemma(listOf(mcp, spec(LocalTools.GET_TIME)))
        assertEquals(listOf("lattice_portal__search", LocalTools.GET_TIME), names(b))
        assertEquals(emptyList<String>(), b.unbound)
    }

    @Test fun duplicate_requests_bind_once() {
        val b = ToolBinding.forGemma(listOf(spec(LocalTools.RECALL), spec(LocalTools.RECALL)))
        assertEquals(listOf(LocalTools.RECALL), names(b))
    }

    @Test fun gemma_can_bind_every_local_tool() {
        assertEquals((LocalTools.specs + LocalTools.networkSpecs).map { it.name }.toSet(), ToolBinding.GEMMA_BINDABLE)
    }

    @Test fun nano_binds_no_tool_and_reports_every_request_as_unbound() {
        val b = ToolBinding.forNano(LocalTools.specs)
        assertTrue(b.bound.isEmpty())
        assertEquals(LocalTools.specs.map { it.name }, b.unbound)
        assertTrue(ToolBinding.forNano(emptyList()).bound.isEmpty())
    }

    @Test fun dispatch_runs_bound_tools_through_the_runner_and_reports_call_then_result() = runTest {
        val ran = mutableListOf<Pair<String, String>>()
        val runner = ToolRunner { name, args -> ran += name to args; "ok:$name" }
        val events = mutableListOf<ChatEvent>()
        val dispatch = ToolDispatch(ToolBinding.forGemma(listOf(spec(LocalTools.RECALL))), runner, { events += it }, "gemma")

        val out = dispatch.call(LocalTools.RECALL, """{"query":"milk"}""")

        assertEquals("ok:recall", out)
        assertEquals(listOf(LocalTools.RECALL to """{"query":"milk"}"""), ran)
        assertEquals(
            listOf(
                ChatEvent.ToolCall("gemma_1", LocalTools.RECALL, """{"query":"milk"}"""),
                ChatEvent.ToolResult("gemma_1", LocalTools.RECALL, "ok:recall"),
            ),
            events,
        )
    }

    @Test fun dispatch_runs_tools_as_on_device_calls() = runTest {
        val routes = mutableListOf<String>()
        val runner = object : ToolRunner {
            override suspend fun run(name: String, argumentsJson: String): String {
                routes += "run"
                return "ok"
            }

            override suspend fun runOnDevice(name: String, argumentsJson: String): String {
                routes += "on-device"
                return "ok"
            }
        }
        val dispatch = ToolDispatch(ToolBinding.forGemma(listOf(spec(LocalTools.RECALL))), runner, {}, "gemma")

        dispatch.call(LocalTools.RECALL, """{"query":"milk"}""")

        assertEquals(listOf("on-device"), routes)
        // A context nobody filled in is a cloud route, so private data stays out by default.
        assertFalse(ToolExecutionContext().onDevice)
    }

    @Test fun dispatch_refuses_a_tool_outside_the_binding_without_running_it() = runTest {
        var ran = 0
        val events = mutableListOf<ChatEvent>()
        val dispatch = ToolDispatch(ToolBinding.forGemma(listOf(spec(LocalTools.GET_TIME))), { _, _ -> ran++; "ran" }, { events += it })

        val out = dispatch.call(LocalTools.OPEN_URL, """{"url":"https://example.com"}""")

        assertEquals(0, ran)
        assertTrue(out, "NOT run" in out)
        assertEquals(ChatEvent.ToolResult("call_1", LocalTools.OPEN_URL, out), events.last())
    }

    @Test fun dispatch_gives_each_call_its_own_id_and_blank_args_become_an_empty_object() = runTest {
        val seen = mutableListOf<String>()
        val events = mutableListOf<ChatEvent>()
        val dispatch = ToolDispatch(ToolBinding.forGemma(LocalTools.specs), { _, args -> seen += args; "ok" }, { events += it })

        dispatch.call(LocalTools.GET_TIME, "")
        dispatch.call(LocalTools.BATTERY_STATUS, "  ")

        assertEquals(listOf("{}", "{}"), seen)
        assertEquals(listOf("call_1", "call_1", "call_2", "call_2"), events.map {
            when (it) {
                is ChatEvent.ToolCall -> it.id
                is ChatEvent.ToolResult -> it.id
                else -> error("unexpected $it")
            }
        })
    }

    @Test fun dispatch_runs_nothing_once_the_stream_has_stopped() = runTest {
        var ran = 0
        var active = true
        val dispatch = ToolDispatch(ToolBinding.forGemma(LocalTools.specs), { _, _ -> ran++; "ran" }, {}, isActive = { active })
        assertEquals("ran", dispatch.call(LocalTools.GET_TIME, "{}"))
        active = false
        try {
            dispatch.call(LocalTools.GET_TIME, "{}")
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertTrue(e.message.orEmpty(), "not run" in e.message.orEmpty())
        }
        assertEquals(1, ran)
    }

    @Test fun openapi_function_json_is_the_schema_gemma_binds() {
        val timer = Json.parseToJsonElement(spec(LocalTools.SET_TIMER).toOpenApiFunctionJson()).jsonObject
        assertEquals(LocalTools.SET_TIMER, timer.getValue("name").jsonPrimitive.content)
        assertFalse("must be the bare function object", "function" in timer)
        val params = timer.getValue("parameters").jsonObject
        assertEquals("object", params.getValue("type").jsonPrimitive.content)
        assertTrue("label" in params.getValue("properties").jsonObject)
        val required = params.getValue("required").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("seconds"), required)

        val time = Json.parseToJsonElement(spec(LocalTools.GET_TIME).toOpenApiFunctionJson()).jsonObject
        assertTrue("parameters" in time)
    }
}
