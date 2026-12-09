package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The 4000-char scope cap assumes about 1000 tokens, but CJK and emoji text costs about one token per char.
 * A 3800-char Chinese selection passes the cap, then the Router fits it into Gemma's 4096-token window by
 * keeping only the tail of the user message (ContextTrimmed). Apply must not replace the whole selection
 * with a rewrite of that tail (spec: the source is never cut).
 */
class RefineTrimmedSourceTest {
    /** Gemma stand-in with the real 4096-token window; "polishes" by echoing the text it was given. */
    private class Echo : ChatEngine {
        override val id = EngineId.GEMMA
        override val contextTokens: Int = 4096
        var seen: String = ""
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            seen = history.last { it.role == Role.USER }.content
            emit(ChatEvent.Token(seen)); emit(ChatEvent.Done)
        }
    }

    /** Refines the whole of [text] through the real session and Router; returns the events and what the engine saw. */
    private suspend fun refineWhole(text: String): Pair<List<RouterEvent>, String> {
        val gemma = Echo()
        val session = RefineSession(RefineBufferPort(text), Router(mapOf(EngineId.GEMMA to gemma), { false }, emptyList())) { emptyList() }
        val ready = session.prepare(
            RefineRequest(
                sensitivity = Sensitivity.NORMAL,
                spec = PromptBuilder.Spec(refine = RefineAction.POLISH),
                action = ImeAction.Refine(RefineAction.POLISH),
                selectionStart = 0, selectionEnd = text.length,
            )
        ) as RefineOutcome.Ready
        assertEquals("scope took the whole selection", text, ready.source!!.text)
        return session.run(ready.request).toList() to gemma.seen
    }

    @Test fun long_cjk_selection_cut_by_the_router_is_not_applyable_and_says_why() = runTest {
        val text = "我们明天下午三点在公司见面讨论这个项目。".repeat(190) // 3800 chars, under WHOLE_MAX
        assertTrue(text.length <= ScopeReader.WHOLE_MAX)
        val (events, seen) = refineWhole(text)
        assertTrue("router cut the request", events.any { it is RouterEvent.ContextTrimmed })
        assertFalse("engine saw the whole source", seen.contains(text))

        val cand = events.fold(Candidate()) { c, e -> c.on(e) }
        // Apply would replace all of the text with a rewrite of only the part the engine saw.
        assertFalse(
            "candidate built from a cut source (${seen.length} of ${text.length} chars seen) is applyable",
            cand.done,
        )
        assertEquals(Candidate.TOO_LONG, cand.error)
    }

    @Test fun short_selection_the_engine_sees_whole_is_applyable() = runTest {
        val text = "我们明天下午三点在公司见面讨论这个项目。".repeat(5)
        val (events, seen) = refineWhole(text)
        assertTrue("router cut a short request", events.none { it is RouterEvent.ContextTrimmed })
        assertTrue("engine saw the whole source", seen.contains(text))

        val cand = events.fold(Candidate()) { c, e -> c.on(e) }
        assertTrue("candidate from an uncut source is not applyable ($cand)", cand.done)
        assertNull(cand.error)
    }

    @Test fun candidate_with_no_context_trimmed_event_is_applyable() {
        val cand = Candidate()
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("Polished text.")))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))
        assertEquals(Candidate("Polished text.", done = true), cand)
    }
}
