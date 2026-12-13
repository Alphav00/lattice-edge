@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spec 3.4: "Apply is disabled until ChatEvent.Done". A failed or fallen-back stream must never look finished. */
class CandidateTest {
    private class Scripted(override val id: EngineId, private val up: Boolean, private val script: List<ChatEvent>) : ChatEngine {
        override suspend fun available() = up
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow { script.forEach { emit(it) } }
    }

    /** The keyboard's request (private, tools off) folded exactly as ImeController.stream folds it. */
    private suspend fun keyboardRun(nano: List<ChatEvent>?, gemma: List<ChatEvent>?): Candidate {
        val engines = buildMap<EngineId, ChatEngine> {
            put(EngineId.NANO, Scripted(EngineId.NANO, nano != null, nano.orEmpty()))
            put(EngineId.GEMMA, Scripted(EngineId.GEMMA, gemma != null, gemma.orEmpty()))
        }
        val req = ImeRouterPolicy.request("Rewrite.", "some text", cloudAllowed = false)
        return Router(engines, { false }, emptyList()).run(req).fold(Candidate()) { c, ev -> c.on(ev) }
    }

    @Test fun partial_reply_then_error_is_not_applyable() = runTest {
        val c = keyboardRun(nano = listOf(ChatEvent.Token("Half a sen"), ChatEvent.Error("Gemini Nano: BUSY")), gemma = null)
        assertEquals("Half a sen", c.text)
        assertFalse(c.done)
    }

    @Test fun fallback_drops_the_failed_engines_text() = runTest {
        val c = keyboardRun(
            nano = listOf(ChatEvent.Token("broken "), ChatEvent.Error("Gemini Nano: BACKGROUND_USE_BLOCKED")),
            gemma = listOf(ChatEvent.Token("Clean "), ChatEvent.Token("rewrite."), ChatEvent.Done),
        )
        assertEquals("Clean rewrite.", c.text)
        assertTrue(c.done)
    }

    @Test fun every_engine_failing_leaves_nothing_applyable() = runTest {
        val c = keyboardRun(
            nano = listOf(ChatEvent.Token("a"), ChatEvent.Error("x")),
            gemma = listOf(ChatEvent.Token("b"), ChatEvent.Error("Gemma: OOM")),
        )
        assertFalse(c.done)
    }

    @Test fun finished_stream_is_applyable() = runTest {
        val c = keyboardRun(nano = listOf(ChatEvent.Token("Done text."), ChatEvent.Done), gemma = null)
        assertEquals(Candidate("Done text.", done = true), c)
    }

    /** Cycle cancels the running stream; the half-written candidate it leaves behind must stay unapplyable. */
    @Test fun stream_cancelled_mid_reply_is_not_applyable() = runTest {
        val hangs = object : ChatEngine {
            override val id = EngineId.NANO
            override suspend fun available() = true
            override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> =
                flow { emit(ChatEvent.Token("Half a sen")); awaitCancellation() }
        }
        val req = ImeRouterPolicy.request("Rewrite.", "some text", cloudAllowed = false)
        var c = Candidate()
        val router = Router(
            mapOf(EngineId.NANO to hangs),
            { false },
            emptyList(),
            tokenDispatcher = StandardTestDispatcher(testScheduler),
        )
        val job = launch { router.run(req).collect { c = c.on(it) } }
        runCurrent()
        assertEquals("Half a sen", c.text)
        job.cancel(); job.join()
        assertTrue(job.isCancelled)
        // Cancelling neither finished the candidate nor turned into an error or fallback that cleared it.
        assertEquals(Candidate("Half a sen", done = false), c)
    }

    /**
     * An on-device engine (Nano/Gemma/GGUF) that finishes with no text, or only whitespace, still
     * ends Done. That candidate must not be applyable: Apply would replace the
     * user's sentence with nothing. OWUI already turns a blank reply into an error; local engines do not.
     */
    @Test fun blank_finished_reply_from_a_local_engine_is_not_applyable() = runTest {
        for (reply in listOf(emptyList(), listOf(ChatEvent.Token("\n\n")), listOf(ChatEvent.Token(" "), ChatEvent.Token("\t")))) {
            val c = keyboardRun(nano = reply + ChatEvent.Done, gemma = null)
            assertFalse("blank reply $reply is applyable: Apply would erase the user's text ($c)", c.done)
        }
    }

    /**
     * Guard for the blank check: surrounding whitespace is still a real reply, and a blank Done does not
     * stick, so a later engine's real reply after a fallback still becomes applyable.
     */
    @Test fun whitespace_padded_reply_is_applyable_and_real_reply_after_blank_done_and_fallback_is_applyable() = runTest {
        val padded = keyboardRun(nano = listOf(ChatEvent.Token("\n Clean rewrite. \n"), ChatEvent.Done), gemma = null)
        // Leading blank lines are dropped (the model often opens with one); the first line keeps its indent.
        assertEquals(Candidate(" Clean rewrite. \n", done = true), padded)

        val afterFallback = Candidate()
            .on(RouterEvent.Event(EngineId.NANO, ChatEvent.Token("  ")))
            .on(RouterEvent.Event(EngineId.NANO, ChatEvent.Done))
            .on(RouterEvent.FellBack(EngineId.NANO, EngineId.GEMMA, "blank"))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("Fixed sentence.")))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))
        assertEquals(Candidate("Fixed sentence.", done = true), afterFallback)
    }

    /** A trim belongs to the engine it fired for: a fallback clears it, and a trim after the fallback still blocks. */
    @Test fun context_trim_blocks_only_the_engine_run_it_fired_for() {
        val trimmedThenFellBack = Candidate()
            .on(RouterEvent.ContextTrimmed(EngineId.NANO, 1))
            .on(RouterEvent.FellBack(EngineId.NANO, EngineId.GEMMA, "nano failed"))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("Whole rewrite.")))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))
        assertEquals(Candidate("Whole rewrite.", done = true), trimmedThenFellBack)

        val fellBackThenTrimmed = Candidate()
            .on(RouterEvent.FellBack(EngineId.NANO, EngineId.GEMMA, "nano failed"))
            .on(RouterEvent.ContextTrimmed(EngineId.GEMMA, 1))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token("Tail rewrite.")))
            .on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))
        assertFalse(fellBackThenTrimmed.done)
        assertEquals(Candidate.TOO_LONG, fellBackThenTrimmed.error)
        assertEquals(ApplyFeedback.LABEL_BLOCKED, ApplyFeedback.label(false, fellBackThenTrimmed))
    }

    @Test fun leading_blank_lines_are_dropped_even_when_split_across_chunks() {
        var c = Candidate()
        for (t in listOf("\n", " ", "\n", "Hello", ",", " world")) c = c.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token(t)))
        assertEquals("Hello, world", c.text)
        assertEquals("  x", Candidate.stripLeadingBlankLines("\n\n  x"))
        assertEquals("   ", Candidate.stripLeadingBlankLines("   "))
    }

    /** Chunk boundaries must never eat a space: tokens join byte for byte (only leading blank lines are removed, tested above). */
    @Test fun tokens_concatenate_byte_for_byte() {
        var c = Candidate()
        for (t in listOf("the app,", " it's", " fine,", " ", "so", " ok.", " ", "\n")) c = c.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token(t)))
        assertEquals("the app, it's fine, so ok. \n", c.text)
    }

    @Test fun strip_handles_crlf_indent_and_idempotence() {
        assertEquals("Hi\r\nthere", Candidate.stripLeadingBlankLines("\r\n\r\nHi\r\nthere"))
        assertEquals("    indented\n  next", Candidate.stripLeadingBlankLines("\n    indented\n  next"))
        assertEquals("    indented", Candidate.stripLeadingBlankLines("    indented"))
        for (s in listOf("\n\n x", "\r\n y", "z", "  \n  ")) {
            val once = Candidate.stripLeadingBlankLines(s)
            assertEquals(once, Candidate.stripLeadingBlankLines(once))
        }
    }

    @Test fun whitespace_only_stream_stays_unchanged_and_not_done() {
        var c = Candidate()
        for (t in listOf("\n", " ", "\r\n")) c = c.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Token(t)))
        assertEquals("\n \r\n", c.text)
        c = c.on(RouterEvent.Event(EngineId.GEMMA, ChatEvent.Done))
        assertFalse(c.done)
    }
}
