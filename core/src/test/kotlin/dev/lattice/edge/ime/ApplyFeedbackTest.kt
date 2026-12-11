package dev.lattice.edge.ime

import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.debug.TurnRecorder
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.router.RouterEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #83: every state of the keyboard's result panel says what Apply and Copy can do. */
class ApplyFeedbackTest {
    private fun event(e: ChatEvent) = RouterEvent.Event(EngineId.GEMMA, e)

    @Test
    fun label_is_busy_while_streaming_whatever_the_candidate() {
        assertEquals(ApplyFeedback.LABEL_BUSY, ApplyFeedback.label(streaming = true, candidate = null))
        assertEquals(ApplyFeedback.LABEL_BUSY, ApplyFeedback.label(streaming = true, candidate = Candidate("partial")))
    }

    @Test
    fun label_is_apply_for_a_finished_result_and_for_no_result() {
        assertEquals(ApplyFeedback.LABEL_APPLY, ApplyFeedback.label(false, Candidate("done text", done = true)))
        assertEquals(ApplyFeedback.LABEL_APPLY, ApplyFeedback.label(false, null))
    }

    @Test
    fun label_is_blocked_for_an_unfinished_or_blank_result() {
        assertEquals(ApplyFeedback.LABEL_BLOCKED, ApplyFeedback.label(false, Candidate("cut off")))
        assertEquals(ApplyFeedback.LABEL_BLOCKED, ApplyFeedback.label(false, Candidate("")))
    }

    @Test
    fun blocked_message_for_unfinished_text_names_the_cause_and_offers_copy() {
        val msg = ApplyFeedback.blocked(Candidate("cut off", error = "Gemma: no text within 90 s"))
        assertTrue(msg.contains("didn't finish"))
        assertTrue(msg.contains("Gemma: no text within 90 s"))
        assertTrue(msg.contains("Copy"))
    }

    @Test
    fun blocked_message_for_a_blank_result_does_not_offer_copy() {
        for (blank in listOf("", "\n\n", "   ")) {
            val msg = ApplyFeedback.blocked(Candidate(blank))
            assertTrue(msg, msg.startsWith("Nothing to apply"))
            assertFalse(msg, msg.contains("Copy"))
        }
    }

    /** A cut source finished but is not applyable: say why, and offer neither Copy nor Cycle, which hit the same cut. */
    @Test
    fun blocked_message_for_a_cut_source_says_the_model_saw_only_part_and_to_select_less() {
        for (text in listOf("rewrite of the tail", "")) {
            val msg = ApplyFeedback.blocked(Candidate(text, error = Candidate.TOO_LONG))
            assertTrue(msg, msg.contains("only saw part"))
            assertTrue(msg, msg.contains("Select less"))
            assertFalse(msg, msg.contains("didn't finish"))
            assertFalse(msg, msg.contains("Copy"))
            assertFalse(msg, msg.contains("Cycle"))
        }
    }

    @Test
    fun blocked_message_without_a_candidate_is_not_silent() {
        assertEquals("Nothing to apply yet", ApplyFeedback.blocked(null))
    }

    @Test
    fun blocked_message_caps_a_long_cause() {
        val msg = ApplyFeedback.blocked(Candidate("text", error = "x".repeat(1000)))
        assertTrue(msg.length < ApplyFeedback.MAX_CAUSE + 120)
    }

    @Test
    fun refused_message_keeps_the_guard_reason() {
        assertEquals("Not applied: Text changed, rerun. Tap Copy to keep the result.", ApplyFeedback.refused("Text changed, rerun"))
    }

    @Test
    fun copy_takes_unfinished_text_but_never_blank_text() {
        assertEquals("cut off", ApplyFeedback.copyable(Candidate("cut off")))
        assertEquals("done", ApplyFeedback.copyable(Candidate("done", done = true)))
        assertNull(ApplyFeedback.copyable(Candidate("\n\n")))
        assertNull(ApplyFeedback.copyable(Candidate("")))
        assertNull(ApplyFeedback.copyable(null))
    }

    @Test
    fun nothing_to_copy_says_yet_only_while_streaming() {
        assertEquals("Nothing to copy yet", ApplyFeedback.nothingToCopy(streaming = true))
        assertEquals("Nothing to copy", ApplyFeedback.nothingToCopy(streaming = false))
    }

    @Test
    fun each_candidate_keeps_its_own_error() {
        val first = Candidate().on(event(ChatEvent.Token("partial"))).on(event(ChatEvent.Error("first failed")))
        val second = Candidate().on(event(ChatEvent.Token("other")))
        assertEquals("first failed", first.error)
        assertEquals("partial", first.text)
        assertFalse(first.done)
        assertNull(second.error)
    }

    @Test
    fun a_fallback_clears_the_error_of_the_engine_that_failed() {
        val c = Candidate().on(event(ChatEvent.Error("gemma failed")))
            .on(RouterEvent.FellBack(EngineId.GEMMA, EngineId.NANO, "gemma failed"))
            .on(RouterEvent.Event(EngineId.NANO, ChatEvent.Token("ok")))
            .on(RouterEvent.Event(EngineId.NANO, ChatEvent.Done))
        assertNull(c.error)
        assertTrue(c.done)
    }

    @Test
    fun turn_recorder_cuts_engine_error_text_to_the_given_length() {
        val log = DebugLog()
        val turn = TurnRecorder(log, maxErrorChars = 80)
        turn.on(RouterEvent.Started(EngineId.GEMMA, RouteDecision(listOf(EngineId.GEMMA), "local", false)))
        turn.on(event(ChatEvent.Error("e".repeat(500))))
        val error = log.events.value.first { it.kind == "error" }
        assertEquals(80, error.detail.length)
    }

    @Test
    fun turn_recorder_cuts_a_fallback_reason_to_the_given_length() {
        val log = DebugLog()
        val turn = TurnRecorder(log, maxErrorChars = 80)
        turn.on(RouterEvent.FellBack(EngineId.GEMMA, EngineId.NANO, "r".repeat(500)))
        val fallback = log.events.value.first { it.kind == "fallback" }
        assertEquals("to NANO: ".length + 80, fallback.detail.length)
    }
}
