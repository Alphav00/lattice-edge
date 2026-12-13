package dev.lattice.edge.tools

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guardrails for the on-device agent loop: a per-turn call budget and schema checks before a tool runs. */
class ToolGuardTest {
    private fun spec(name: String) = LocalTools.spec(name)!!

    private fun dispatch(
        name: String,
        maxCalls: Int = ToolDispatch.DEFAULT_MAX_CALLS,
        onRun: () -> Unit = {},
    ): ToolDispatch = ToolDispatch(
        ToolBinding.forGemma(listOf(spec(name))),
        { _, _ -> onRun(); "ok" },
        {},
        maxCalls = maxCalls,
    )

    @Test fun dispatch_stops_after_the_call_limit() = runTest {
        var ran = 0
        val dispatch = dispatch(LocalTools.GET_TIME, maxCalls = 2) { ran++ }

        assertEquals("ok", dispatch.call(LocalTools.GET_TIME, "{}"))
        assertEquals("ok", dispatch.call(LocalTools.GET_TIME, "{}"))
        val third = dispatch.call(LocalTools.GET_TIME, "{}")

        assertEquals(2, ran)
        assertTrue(third, "limit" in third)
        assertTrue(third, "NOT run" in third)
    }

    @Test fun dispatch_refuses_a_missing_required_argument_without_running() = runTest {
        var ran = 0
        val dispatch = dispatch(LocalTools.RECALL) { ran++ }

        val out = dispatch.call(LocalTools.RECALL, "{}")

        assertEquals(0, ran)
        assertTrue(out, "query is required" in out)
    }

    @Test fun dispatch_refuses_a_wrong_argument_type_without_running() = runTest {
        var ran = 0
        val dispatch = dispatch(LocalTools.RECALL) { ran++ }

        val out = dispatch.call(LocalTools.RECALL, """{"query":3}""")

        assertEquals(0, ran)
        assertTrue(out, "query must be a string" in out)
    }

    @Test fun dispatch_refuses_arguments_that_are_not_json() = runTest {
        var ran = 0
        val dispatch = dispatch(LocalTools.RECALL) { ran++ }

        val out = dispatch.call(LocalTools.RECALL, "not json")

        assertEquals(0, ran)
        assertTrue(out, "not valid JSON" in out)
    }

    @Test fun dispatch_accepts_a_numeric_string_for_an_integer_and_skips_the_optional_label() = runTest {
        val seen = mutableListOf<String>()
        val dispatch = ToolDispatch(
            ToolBinding.forGemma(listOf(spec(LocalTools.SET_TIMER))),
            { _, args -> seen += args; "ok" },
            {},
        )

        assertEquals("ok", dispatch.call(LocalTools.SET_TIMER, """{"seconds":"300"}"""))
        assertEquals(listOf("""{"seconds":"300"}"""), seen)
    }
}
