package dev.lattice.edge.tools

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guardrail for the on-device agent loop: a per-turn tool call budget. */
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
}
