package dev.lattice.edge.debug

import dev.lattice.edge.engine.PromptPart
import dev.lattice.edge.engine.PromptSized
import dev.lattice.edge.engine.TurnStats
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.router.RouteDecision
import dev.lattice.edge.router.RouterEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnRecorderStatsTest {
    private val decision = RouteDecision(listOf(EngineId.OWUI, EngineId.GEMMA), "remote first", false)
    private val owuiPrompt = PromptSized(mapOf(PromptPart.USER to 30, PromptPart.MEMORY to 500), 530)
    private val gemmaPrompt = PromptSized(mapOf(PromptPart.USER to 30, PromptPart.SCREEN to 900), 930, window = 4_096, trimmed = 1, backend = "GPU")

    @Test fun one_turn_stats_line_for_a_finished_turn() {
        var now = 1_000L
        val log = DebugLog(clock = { now })
        val turn = TurnRecorder(log, clock = { now }, loadMsOf = { if (it == "GEMMA") 700L else null })
        turn.on(RouterEvent.Started(EngineId.GEMMA, decision, gemmaPrompt))
        now += 1_000
        turn.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Thinking("secret thought")))
        turn.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("secret reply")))
        now += 2_000
        turn.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token(" text")))
        turn.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))

        val lines = log.events.value.filter { it.kind == TurnStats.KIND }
        assertEquals(1, lines.size)
        val s = TurnStats.decode(lines.single().detail)!!
        assertEquals(turn.stats, s)
        assertEquals("GEMMA", s.engine)
        assertEquals("GPU", s.backend)
        assertEquals(930, s.promptTokensEst)
        assertEquals(gemmaPrompt.parts, s.parts)
        assertEquals(4_096, s.windowTokens)
        assertEquals(1, s.trimmedCount)
        assertEquals(700L, s.loadMs)
        assertEquals(1_000L, s.ttftMs)
        assertEquals(3_000L, s.totalMs)
        assertEquals("secret reply text".length, s.outputChars)
        assertEquals("secret thought".length, s.thinkingChars)
        assertFalse(DebugLog.asText(log.events.value).contains("secret"))
        // The existing events stay as they were.
        assertEquals(setOf("route", "first_token", "done", TurnStats.KIND), log.events.value.map { it.kind }.toSet())
    }

    @Test fun fall_back_resets_to_the_answering_engine() {
        var now = 1_000L
        val log = DebugLog(clock = { now })
        val turn = TurnRecorder(log, clock = { now })
        turn.on(RouterEvent.Started(EngineId.OWUI, decision, owuiPrompt))
        turn.on(RouterEvent.Event(EngineId.OWUI, ChatEvent.Token("partial")))
        now += 5_000
        turn.on(RouterEvent.FellBack(EngineId.OWUI, EngineId.GEMMA, "connection reset", gemmaPrompt))
        now += 400
        turn.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("abcd")))
        now += 600
        turn.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))

        val s = turn.stats!!
        assertEquals("GEMMA", s.engine)
        assertEquals(930, s.promptTokensEst)
        assertEquals(4, s.outputChars)
        assertEquals(400L, s.ttftMs)
        assertEquals(1_000L, s.totalMs)
        assertNull(s.loadMs)
    }

    @Test fun an_error_gives_no_stats_line() {
        val log = DebugLog()
        val turn = TurnRecorder(log)
        turn.on(RouterEvent.Started(EngineId.OWUI, decision, owuiPrompt))
        turn.on(RouterEvent.Event(EngineId.OWUI, ChatEvent.Error("boom")))
        assertNull(turn.stats)
        assertTrue(log.events.value.none { it.kind == TurnStats.KIND })
    }

    @Test fun no_prompt_size_still_gives_timings() {
        var now = 1_000L
        val log = DebugLog(clock = { now })
        val turn = TurnRecorder(log, clock = { now })
        turn.on(RouterEvent.Started(EngineId.NANO, decision))
        now += 300
        turn.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Token("hi")))
        turn.on(RouterEvent.Event(EngineId.NANO, ChatEvent.Done))
        assertEquals(0, turn.stats!!.promptTokensEst)
        assertEquals(300L, turn.stats!!.totalMs)
    }
}
