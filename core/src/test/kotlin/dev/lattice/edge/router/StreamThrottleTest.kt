package dev.lattice.edge.router

import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.EngineId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamThrottleTest {
    @Test
    fun first_call_is_due_then_at_most_once_per_interval() {
        var now = 1_000L
        val t = StreamThrottle(intervalMs = 33, clock = { now })
        assertTrue(t.due())
        now += 10; assertFalse(t.due())
        now += 22; assertFalse(t.due())
        now += 1; assertTrue(t.due())
        assertFalse(t.due())
    }

    @Test
    fun mark_restarts_the_window() {
        var now = 0L
        val t = StreamThrottle(intervalMs = 33, clock = { now })
        assertTrue(t.due())
        now = 40; t.mark()
        now = 60; assertFalse("a token right after another publish waits", t.due())
        now = 73; assertTrue(t.due())
    }

    @Test
    fun reply_tracker_text_is_the_joined_tokens_and_a_fallback_clears_it() {
        val tr = ReplyTracker()
        fun tok(s: String) = tr.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token(s)))
        assertEquals("", tr.text)
        tok("Hel"); tok(""); tok("lo")
        assertEquals("Hello", tr.text)
        assertEquals("Hello", tr.text)
        tr.on(RouterEvent.FellBack(EngineId.GEMMA, EngineId.NANO, "slow"))
        assertEquals("", tr.text)
        tok("Hi")
        assertEquals("Hi", tr.text)
        tr.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Done))
        assertEquals(StoredReply("Hi", null), tr.finish())
    }

    @Test
    fun folding_a_long_reply_is_linear() {
        // 20,000 tokens took 359 ms when every token copied the whole reply; with the builder it is a few ms.
        val tr = ReplyTracker()
        val started = System.nanoTime()
        repeat(20_000) { tr.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("word "))) }
        val text = tr.text
        val ms = (System.nanoTime() - started) / 1_000_000
        assertEquals(100_000, text.length)
        assertTrue("fold took $ms ms", ms < 200)
    }
}
