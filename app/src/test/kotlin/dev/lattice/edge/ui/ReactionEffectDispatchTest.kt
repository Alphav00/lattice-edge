package dev.lattice.edge.ui

import dev.lattice.edge.memory.ReactionEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReactionEffectDispatchTest {
    /** The reply row as the chat shows it; Retry and Explain replace what a later read would see. */
    private var current = "the original reply"
    private val calls = mutableListOf<String>()
    private val notes = mutableListOf<String>()

    private val handlers = ReactionEffectHandlers(
        retry = { id -> calls += "retry:$id"; current = "a regenerated reply" },
        explain = { id -> calls += "explain:$id"; current = "an explanation" },
        pin = { id, text -> calls += "pin:$id:$text" },
        propose = { id, text -> calls += "propose:$id:$text" },
        note = { notes += it },
    )

    /** Like ChatScreen: the text is read once, at the tap, then the effects run. */
    private fun tap(effects: List<ReactionEffect>) = dispatchReactionEffects(7, current, effects, handlers)

    @Test fun pin_and_propose_use_the_text_as_tapped_when_retry_also_fires() {
        tap(listOf(ReactionEffect.RETRY, ReactionEffect.PIN, ReactionEffect.PROPOSE_MEMORY))
        assertEquals(
            listOf("pin:7:the original reply", "propose:7:the original reply", "retry:7"),
            calls,
        )
        assertEquals("a regenerated reply", current)
    }

    @Test fun pin_and_propose_use_the_text_as_tapped_when_explain_also_fires() {
        tap(listOf(ReactionEffect.EXPLAIN, ReactionEffect.PROPOSE_MEMORY, ReactionEffect.PIN))
        assertEquals(
            listOf("propose:7:the original reply", "pin:7:the original reply", "explain:7"),
            calls,
        )
    }

    @Test fun a_later_tap_reads_the_reply_again() {
        tap(listOf(ReactionEffect.RETRY))
        tap(listOf(ReactionEffect.PIN))
        assertEquals(listOf("retry:7", "pin:7:a regenerated reply"), calls)
    }

    @Test fun signal_does_nothing_and_a_blank_reply_only_leaves_a_note() {
        dispatchReactionEffects(7, null, listOf(ReactionEffect.SIGNAL, ReactionEffect.PIN, ReactionEffect.PROPOSE_MEMORY), handlers)
        dispatchReactionEffects(7, "  ", listOf(ReactionEffect.PIN), handlers)
        assertTrue(calls.isEmpty())
        assertEquals(listOf("Nothing to pin.", "Nothing to propose.", "Nothing to pin."), notes)
    }

    @Test fun an_effect_listed_twice_runs_once() {
        tap(listOf(ReactionEffect.PIN, ReactionEffect.PIN))
        assertEquals(listOf("pin:7:the original reply"), calls)
    }
}
