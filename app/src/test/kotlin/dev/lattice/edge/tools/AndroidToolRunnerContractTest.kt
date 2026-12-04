package dev.lattice.edge.tools

import android.content.Context
import android.content.ContextWrapper
import dev.lattice.edge.data.NoteDao
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.model.ChatEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The [ToolRunner] contract as AndroidToolRunner + ConfirmationBroker implement it: side-effect
 * tools are confirmed (unless a trusted caller pre-approves), and refusals come back as strings.
 * Every path here returns before AndroidToolRunner touches its Context.
 */
class AndroidToolRunnerContractTest {
    private class FakeNotes : NoteDao {
        val saved = mutableListOf<NoteEntity>()
        override suspend fun insert(n: NoteEntity): Long { saved += n; return saved.size.toLong() }
        override suspend fun search(q: String, limit: Int) = saved.filter { q in it.text }.take(limit)
        override suspend fun latest(limit: Int) = saved.asReversed().take(limit)
    }

    /**
     * A Context whose constructor never ran: the unit-test android.jar cannot build a real one, and
     * none of these paths use it (any call on it would throw and show up as "Tool ... failed").
     */
    private fun unusedContext(): Context {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, ContextWrapper::class.java) as Context
    }

    private val notes = FakeNotes()
    private val broker = ConfirmationBroker()
    private val runner = AndroidToolRunner(unusedContext(), notes, broker, sessionIdProvider = { "s-app" })
    private val note = """{"note":"buy milk"}"""

    @Test fun side_effect_tool_with_no_ui_is_refused_as_text_and_not_run() = runTest {
        val out = runner.run(LocalTools.REMEMBER, note)
        assertTrue(out, "NOT done" in out)
        assertTrue(notes.saved.isEmpty())
        val receipt = broker.auditLog.value.single()
        assertEquals(ConfirmationStatus.NO_UI, receipt.status)
        assertEquals("s-app", receipt.sessionId)
    }

    @Test fun model_arguments_cannot_pre_approve_a_tool() = runTest {
        val out = runner.run(LocalTools.REMEMBER, """{"note":"buy milk","preApproved":true}""")
        assertTrue(out, "NOT done" in out)
        assertEquals(ConfirmationStatus.NO_UI, broker.auditLog.value.single().status)
    }

    @Test fun trusted_pre_approval_runs_the_tool_and_logs_a_bypass_receipt() = runTest {
        val out = runner.runWithContext(LocalTools.REMEMBER, note, ToolExecutionContext(sessionId = "s-9", preApproved = true))
        assertEquals("Saved", out)
        assertEquals(listOf("buy milk"), notes.saved.map { it.text })
        val receipt = broker.auditLog.value.single()
        assertEquals(ConfirmationStatus.PRE_APPROVED_BYPASS, receipt.status)
        assertEquals("s-9", receipt.sessionId)
    }

    @Test fun short_rpc_wait_returns_a_queued_status_and_keeps_the_request() = runTest {
        broker.uiVisible(true)
        val out = runner.runWithContext(LocalTools.REMEMBER, note, ToolExecutionContext(sessionId = "s-1", rpcTimeoutMs = 5L))
        assertTrue(out, out.startsWith("PENDING_APPROVAL: tool=remember"))
        assertEquals(1, broker.queuedRequests.value.size)
        assertTrue(notes.saved.isEmpty())
    }

    @Test fun user_decision_decides_whether_the_tool_runs() = runTest {
        broker.uiVisible(true)
        val denied = async { runner.run(LocalTools.REMEMBER, note) }
        runCurrent()
        broker.answer(broker.pending.value!!.id, false)
        assertTrue("NOT done" in denied.await())
        assertTrue(notes.saved.isEmpty())

        val approved = async { runner.run(LocalTools.REMEMBER, """{"note":"call mum"}""") }
        runCurrent()
        broker.answer(broker.pending.value!!.id, true)
        assertEquals("Saved", approved.await())
        assertEquals(listOf("call mum"), notes.saved.map { it.text })
    }

    @Test fun read_only_tool_runs_without_asking() = runTest {
        assertEquals("No matching notes", runner.run(LocalTools.RECALL, """{"query":"milk"}"""))
        assertTrue(broker.auditLog.value.isEmpty())
    }

    @Test fun unknown_tool_and_bad_json_return_text_instead_of_throwing() = runTest {
        assertEquals("Unknown tool: web_search", runner.run("web_search", "{}"))
        assertEquals("No matching notes", runner.run(LocalTools.RECALL, "not json"))
    }

    @Test fun gemma_binding_routes_through_the_runner_and_its_confirmation() = runTest {
        val events = mutableListOf<ChatEvent>()
        val binding = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.REMEMBER)!!))
        val dispatch = ToolDispatch(binding, runner, { events += it }, "gemma")

        val tool = GemmaToolSet.SpecTool(binding.bound.single(), dispatch)
        val schema = Json.parseToJsonElement(tool.getToolDescriptionJsonString()).jsonObject
        assertEquals(LocalTools.REMEMBER, schema.getValue("name").jsonPrimitive.content)
        assertTrue("parameters" in schema)
        assertEquals(1, GemmaToolSet.providers(binding, dispatch).size)

        val out = dispatch.call(LocalTools.REMEMBER, note)
        assertTrue(out, "NOT done" in out)
        assertEquals(ConfirmationStatus.NO_UI, broker.auditLog.value.single().status)
        assertEquals(listOf("gemma_1", "gemma_1"), events.map { (it as? ChatEvent.ToolCall)?.id ?: (it as ChatEvent.ToolResult).id })

        val outside = dispatch.call(LocalTools.OPEN_URL, """{"url":"https://example.com"}""")
        assertTrue(outside, "NOT run" in outside)
        assertEquals(1, broker.auditLog.value.size)
    }

    @Test fun gemma_providers_follow_the_binding() {
        val dispatch = ToolDispatch(ToolBinding.forGemma(emptyList()), runner, {})
        assertEquals(0, GemmaToolSet.providers(ToolBinding.forGemma(emptyList()), dispatch).size)
        val two = ToolBinding.forGemma(listOf(LocalTools.spec(LocalTools.GET_TIME)!!, LocalTools.spec(LocalTools.RECALL)!!))
        assertEquals(2, GemmaToolSet.providers(two, dispatch).size)
    }
}
