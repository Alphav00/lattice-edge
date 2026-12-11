package dev.lattice.edge.router

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.tools.LocalTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StoredReplyTest {
    private class Fake(override val id: EngineId, val script: List<ChatEvent>) : ChatEngine {
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
            flow { script.forEach { emit(it) } }
    }

    /** Runs the real router and folds its events the way ChatRepository does. */
    private suspend fun saved(engines: List<Fake>, fallback: FallbackPolicy, mode: RouteMode = RouteMode.LOCAL): StoredReply {
        val tracker = ReplyTracker()
        Router(engines.associateBy { it.id }, { true }, LocalTools.specs)
            .run(RouteRequest(listOf(ChatMsg(Role.USER, "capital of France?")), mode = mode, fallback = fallback))
            .collect { tracker.on(it) }
        return tracker.finish()
    }

    @Test fun reply_is_not_marked_on_device_only_by_default() {
        // ChatRepository sets the flag from LocalOnlyRows.taints; the tracker alone never claims it.
        assertFalse(StoredReply("Paris.", null).onDeviceOnly)
        assertFalse(ReplyTracker().finish().onDeviceOnly)
        assertTrue(StoredReply("Paris.", null, onDeviceOnly = true).onDeviceOnly)
        // Equality ignores nothing: a marked and an unmarked reply are different.
        assertEquals(StoredReply("Paris.", null), StoredReply("Paris.", null, onDeviceOnly = false))
        assertFalse(StoredReply("Paris.", null) == StoredReply("Paris.", null, onDeviceOnly = true))
    }

    @Test fun complete_reply_is_a_normal_row() = runTest {
        val s = saved(listOf(Fake(EngineId.NANO, listOf(ChatEvent.Token("Paris."), ChatEvent.Done))), FallbackPolicy())
        assertEquals(StoredReply("Paris.", null), s)
        assertFalse(s.isError)
    }

    /** FallbackPolicy: with fallback off, stay on the first engine and show its error. */
    @Test fun reply_cut_short_by_an_error_is_an_error_row_that_keeps_its_text() = runTest {
        val nano = Fake(EngineId.NANO, listOf(ChatEvent.Token("The capital of France is"), ChatEvent.Error("model crashed")))
        val s = saved(listOf(nano), FallbackPolicy(enabled = false))
        assertTrue(s.isError)
        assertEquals("The capital of France is\n\n[error] Gemini Nano failed: model crashed", s.content)
    }

    /** An engine that fails mid-reply and is replaced leaves nothing behind. */
    @Test fun successful_fallback_is_a_normal_row_with_only_the_answering_engines_text() = runTest {
        val owui = Fake(EngineId.OWUI, listOf(ChatEvent.Token("half "), ChatEvent.Error("connection reset")))
        val gemma = Fake(EngineId.GEMMA, listOf(ChatEvent.Token("Paris."), ChatEvent.Done))
        val s = saved(listOf(owui, gemma), FallbackPolicy(), RouteMode.REMOTE)
        assertEquals(StoredReply("Paris.", null), s)
    }

    @Test fun every_engine_failing_is_an_error_row() = runTest {
        val bad = listOf(ChatEvent.Token("partial"), ChatEvent.Error("boom"))
        val s = saved(listOf(Fake(EngineId.NANO, bad), Fake(EngineId.GEMMA, bad)), FallbackPolicy())
        assertTrue(s.isError)
        assertTrue(s.content, s.content.startsWith("partial\n\n[error] All engines failed."))
    }

    @Test fun empty_or_thrown_or_cancelled_replies_are_error_rows() {
        assertEquals("[error] no reply", ReplyTracker().finish().content)
        assertEquals("[error] socket closed", ReplyTracker().finish(thrown = "socket closed").content)
        val t = ReplyTracker().apply { on(RouterEvent.Event(EngineId.NANO, ChatEvent.Token("The capital of"))) }
        val s = t.finish(cancelled = true)
        assertTrue(s.isError)
        assertEquals("The capital of\n\n[stopped]", s.content)
        assertEquals("[error] Cancelled", ReplyTracker().finish(cancelled = true).content)
        // A cancel that lands after the reply finished leaves it a normal row.
        t.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Done))
        assertEquals(StoredReply("The capital of", null), t.finish(cancelled = true))
    }

    /** The notification shows a shortened reply; the error must survive the cut. */
    @Test fun preview_keeps_the_error_visible() {
        val s = StoredReply("x".repeat(2_000), "[error] connection reset")
        val p = s.preview(1_500)
        assertTrue(p.length <= 1_500)
        assertTrue(p, p.endsWith("\n\n[error] connection reset"))
        assertEquals("short", StoredReply("short", null).preview(1_500))
        assertEquals(20, StoredReply("x".repeat(50), "[error] " + "y".repeat(40)).preview(20).length)
    }
}
