package dev.lattice.edge.harness

import dev.lattice.edge.tools.LocalTools
import dev.lattice.edge.tools.ToolBinding
import dev.lattice.edge.tools.ToolCallBudget
import dev.lattice.edge.tools.ToolDispatch
import dev.lattice.edge.tools.ToolRunner
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackBudgetReproTest {
    @Test fun a_fallback_stream_shares_the_turn_budget() = runTest {
        var runs = 0
        val runner = ToolRunner { _, _ -> runs++; "ok" }
        val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!))
        val budget = ToolCallBudget()

        val first = ToolDispatch(binding, runner, {}, turnBudget = budget)
        repeat(ToolDispatch.DEFAULT_MAX_CALLS) { first.call(LocalTools.GET_TIME, "{}") }

        // The fallback stream gets the same budget, not a new 12-call window.
        val second = ToolDispatch(binding, runner, {}, turnBudget = budget)
        val result = second.call(LocalTools.GET_TIME, "{}")

        assertEquals(ToolDispatch.DEFAULT_MAX_CALLS, runs)
        assertTrue(result, "Tool call limit (${ToolDispatch.DEFAULT_MAX_CALLS})" in result)
    }
}
