package dev.lattice.edge.tools

import dev.lattice.edge.model.ChatEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class ToolDispatchBlockingTest {
    private val binding = ToolBinding.forGemma(LocalTools.specs)

    @Test
    fun returns_the_tool_result() {
        val d = ToolDispatch(binding, { name, _ -> "ok:$name" }, {})
        assertEquals("ok:${LocalTools.GET_TIME}", d.callBlocking(LocalTools.GET_TIME, ""))
    }

    @Test
    fun a_hung_tool_is_cancelled_at_the_timeout_and_the_model_gets_a_sentence() {
        val events = CopyOnWriteArrayList<ChatEvent>()
        val cancelled = CompletableDeferred<Unit>()
        val d = ToolDispatch(binding, { _, _ -> try { awaitCancellation() } finally { cancelled.complete(Unit) } }, { events += it })
        val started = System.nanoTime()
        val out = d.callBlocking(LocalTools.GET_TIME, "", timeoutMs = 300, pollMs = 50)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(out, out.contains("did not finish") && out.contains("was stopped"))
        assertTrue("took $ms ms", ms < 2_000)
        // The cancel is not waited for (a tool may ignore it), but a cooperative tool still gets it.
        runBlocking { withTimeout(2_000) { cancelled.await() } }
        assertTrue(events.any { it is ChatEvent.ToolResult && it.output == out })
    }

    @Test
    fun stopping_the_reply_frees_the_blocked_thread_quickly() {
        val active = AtomicBoolean(true)
        val d = ToolDispatch(binding, { _, _ -> awaitCancellation() }, {}, isActive = { active.get() })
        Thread { Thread.sleep(150); active.set(false) }.start()
        val started = System.nanoTime()
        val out = d.callBlocking(LocalTools.GET_TIME, "", timeoutMs = 10_000, pollMs = 20)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals("Tool ${LocalTools.GET_TIME} was stopped because the reply was stopped.", out)
        assertTrue("took $ms ms", ms < 2_000)
    }

    @Test
    fun a_failing_tool_becomes_a_sentence_not_an_exception() {
        val d = ToolDispatch(binding, { _, _ -> error("disk full") }, {})
        assertEquals("Tool ${LocalTools.GET_TIME} failed: disk full", d.callBlocking(LocalTools.GET_TIME, ""))
    }

    @Test
    fun a_tool_stuck_in_blocking_io_does_not_hold_the_engine_thread_past_the_timeout() {
        val d = ToolDispatch(binding, { _, _ -> Thread.sleep(5_000); "late" }, {})
        val started = System.nanoTime()
        val out = d.callBlocking(LocalTools.GET_TIME, "", timeoutMs = 300, pollMs = 50)
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue(out, out.contains("did not finish"))
        assertTrue("took $ms ms", ms < 2_000)
    }
}
