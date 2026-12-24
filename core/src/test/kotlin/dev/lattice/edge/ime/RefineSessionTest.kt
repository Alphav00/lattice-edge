package dev.lattice.edge.ime

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ModelChoice
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.RouteMode
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.router.Router
import dev.lattice.edge.router.RouterEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The refine run without a keyboard in it (Phase 1 of the keyboard-free plan).
 *
 * Every case here runs on the JVM: no Android, no device, no engine beyond a fake.
 */
class RefineSessionTest {
    private class Counting(override val id: EngineId, private val reply: String = "rewritten") : ChatEngine {
        var calls = 0
        var lastUser: String? = null
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> {
            calls++
            lastUser = history.last { it.role == Role.USER }.content
            return flowOf(ChatEvent.Token(reply), ChatEvent.Done)
        }
    }

    /** A host that owns one buffer of text, the way a keyboard field does. */
    private class FakePort(
        var buffer: String = "The quick brown fox jumps over the lazy dog.",
        var selStart: Int = -1,
        var selEnd: Int = -1,
        var editor: EditorIdentity? = EditorIdentity("com.test.app", 7),
        var pkg: String? = "com.test.app",
        var beforeText: String? = null,
        var afterText: String? = null,
    ) : RefinePort {
        var beforeCalls = 0
        var afterCalls = 0
        var selectedCalls = 0
        var committed: String? = null
        override fun beginBatchEdit() = true
        override fun endBatchEdit() = true
        override fun currentEditor() = editor
        override fun selected(): String? {
            selectedCalls++
            val a = minOf(selStart, selEnd)
            val b = maxOf(selStart, selEnd)
            return if (a >= 0 && b > a) buffer.substring(a, b) else null
        }
        override fun before(n: Int): String? {
            beforeCalls++
            return beforeText
        }
        override fun after(n: Int): String? {
            afterCalls++
            return afterText
        }
        override fun hostPackage() = pkg
        override fun readRange(start: Int, end: Int): String? =
            if (start < 0 || end < start || end > buffer.length) null else buffer.substring(start, end)
        override fun setSelection(start: Int, end: Int) = true
        override fun commitText(text: String): Boolean {
            committed = text
            return true
        }
    }

    private fun router(vararg engines: ChatEngine) =
        Router(engines.associateBy { it.id }, { true }, emptyList())

    private fun req(
        selectionStart: Int = -1,
        selectionEnd: Int = -1,
        scope: RefineScope = RefineScope.AUTO,
        sensitivity: Sensitivity = Sensitivity.NORMAL,
    ) = RefineRequest(
        sensitivity = sensitivity,
        spec = PromptBuilder.Spec(refine = RefineAction.POLISH),
        action = ImeAction.Refine(RefineAction.POLISH),
        selectionStart = selectionStart,
        selectionEnd = selectionEnd,
        scope = scope,
    )

    @Test fun a_sensitive_field_is_refused_before_anything_is_read() = runTest {
        val port = FakePort(selStart = 4, selEnd = 9)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma))
        val outcome = session.prepare(
            req(selectionStart = 4, selectionEnd = 9, sensitivity = Sensitivity.SENSITIVE)
        )
        assertTrue(outcome is RefineOutcome.Refused)
        assertEquals(0, port.selectedCalls)
        assertEquals(0, port.beforeCalls)
        assertEquals(0, port.afterCalls)
        assertEquals(0, gemma.calls)
    }

    @Test fun a_host_without_a_field_cannot_run() = runTest {
        val port = FakePort(editor = null)
        val session = RefineSession(port, router(Counting(EngineId.GEMMA)))
        val outcome = session.prepare(req())
        assertTrue(outcome is RefineOutcome.Refused)
        assertEquals(RefineSession.NO_FIELD, (outcome as RefineOutcome.Refused).reason)
    }

    @Test fun the_selection_is_the_scope_and_not_the_whole_field() = runTest {
        val port = FakePort(buffer = "The quick brown fox", selStart = 4, selEnd = 9)
        val gemma = Counting(EngineId.GEMMA, "QUICK")
        val session = RefineSession(port, router(gemma))
        val ready = session.prepare(req(selectionStart = 4, selectionEnd = 9)) as RefineOutcome.Ready
        assertEquals("quick", ready.source?.text)
        assertEquals(4, ready.source?.start)
        assertEquals(9, ready.source?.end)
        session.run(ready.request).toList()
        // S2: the text goes fenced, so the model edits it instead of answering it.
        assertEquals(KeyboardPrompt.user("quick"), gemma.lastUser)
    }

    @Test fun the_sentence_scope_reads_the_field_around_the_cursor() = runTest {
        val port = FakePort(
            buffer = "Hello there.",
            selStart = 12,
            selEnd = 12,
            beforeText = "Hello there.",
            afterText = "",
        )
        val session = RefineSession(port, router(Counting(EngineId.GEMMA)))
        val ready = session.prepare(
            req(selectionStart = 12, selectionEnd = 12, scope = RefineScope.SENTENCE)
        ) as RefineOutcome.Ready
        assertEquals("Hello there.", ready.source?.text)
        assertEquals(0, ready.source?.start)
        assertEquals(12, ready.source?.end)
    }

    @Test fun a_sentence_scope_without_the_field_around_it_is_refused() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma))
        val outcome = session.prepare(
            req(selectionStart = 0, selectionEnd = 5, scope = RefineScope.SENTENCE)
        )
        assertTrue(outcome is RefineOutcome.Refused)
        assertEquals(0, gemma.calls)
    }

    @Test fun a_rerun_stays_private_and_on_the_phone() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma))
        val first = session.prepare(req(selectionStart = 0, selectionEnd = 5)) as RefineOutcome.Ready
        assertTrue(first.request.private)
        val again = (session.rerun(first.run, first.text, Sensitivity.NORMAL) as Rerun.Go).request
        assertTrue(again.private)
        session.run(again).toList()
        assertEquals(1, gemma.calls)
    }

    @Test fun a_rerun_is_refused_on_a_sensitive_field_and_for_another_host() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma))
        val first = session.prepare(req(selectionStart = 0, selectionEnd = 5)) as RefineOutcome.Ready
        assertEquals("com.test.app", first.run.hostPackage)
        assertEquals(Rerun.Refused(RefineSession.SENSITIVE_REFUSAL), session.rerun(first.run, first.text, Sensitivity.SENSITIVE))
        port.pkg = "com.other.app"
        assertEquals(Rerun.Refused(RefineSession.HOST_CHANGED), session.rerun(first.run, first.text, Sensitivity.NORMAL))
        assertEquals(0, gemma.calls)
    }

    @Test fun a_reversed_selection_is_normalized_instead_of_ignored() = runTest {
        val port = FakePort(buffer = "The quick brown fox", selStart = 9, selEnd = 4)
        val gemma = Counting(EngineId.GEMMA, "QUICK")
        val session = RefineSession(port, router(gemma))
        val ready = session.prepare(req(selectionStart = 9, selectionEnd = 4)) as RefineOutcome.Ready
        assertEquals("quick", ready.source?.text)
        assertEquals(4, ready.source?.start)
        assertEquals(9, ready.source?.end)
    }

    @Test fun the_selection_action_shape_refines_the_text_it_was_given() = runTest {
        val original = "make this shorter"
        val port = RefineBufferPort(original)
        val gemma = Counting(EngineId.GEMMA, "shorter")
        val session = RefineSession(port, router(gemma))
        val ready = session.prepare(
            RefineRequest(
                sensitivity = Sensitivity.NORMAL,
                spec = PromptBuilder.Spec(refine = RefineAction.TIGHTEN),
                action = ImeAction.Refine(RefineAction.TIGHTEN),
                selectionStart = 0,
                selectionEnd = original.length,
            )
        ) as RefineOutcome.Ready
        assertEquals(original, ready.source?.text)
        session.run(ready.request).toList()
        assertEquals(KeyboardPrompt.user(original), gemma.lastUser)
        // The host mints the approval and applies the candidate itself.
        val writer = FieldWriter(port)
        val approval = writer.approve("shorter", ready.source)
        assertTrue(writer.apply(approval, "shorter") is WriteResult.Applied)
        assertEquals("shorter", port.committed)
    }

    @Test fun the_buffer_port_cannot_read_around_the_text() = runTest {
        val port = RefineBufferPort("only this")
        assertEquals(null, port.before(50))
        assertEquals(null, port.after(50))
        assertEquals("only this", port.selected())
    }

    @Test fun the_router_events_reach_the_host_unchanged() = runTest {
        val port = FakePort(selStart = 0, selEnd = 5)
        val session = RefineSession(port, router(Counting(EngineId.GEMMA)))
        val ready = session.prepare(req(selectionStart = 0, selectionEnd = 5)) as RefineOutcome.Ready
        val events = session.run(ready.request).toList()
        assertTrue(events.first() is RouterEvent.Started)
        assertTrue(events.any { it is RouterEvent.Event && it.event is ChatEvent.Done })
    }

    @Test fun with_nothing_selected_the_auto_scope_takes_the_whole_message() = runTest {
        val field = "First thought. Second thought. Third."
        val c = field.indexOf("Second")
        val port = FakePort(buffer = field, selStart = c, selEnd = c, beforeText = field.substring(0, c), afterText = field.substring(c))
        val gemma = Counting(EngineId.GEMMA)
        val session = RefineSession(port, router(gemma))
        val ready = session.prepare(req(selectionStart = c, selectionEnd = c)) as RefineOutcome.Ready
        assertEquals(field, ready.source?.text)
        assertEquals(0, ready.source?.start)
        assertEquals(field.length, ready.source?.end)
        assertEquals("Rewriting the whole message", ready.scopeNote)
        session.run(ready.request).toList()
        assertEquals(KeyboardPrompt.user(field), gemma.lastUser)
    }

    @Test fun the_sentence_scope_still_takes_one_sentence_with_nothing_selected() = runTest {
        val field = "First thought. Second thought. Third."
        val c = field.indexOf("Second") + 3 // inside the word; a cursor on the boundary belongs to the sentence before
        val port = FakePort(buffer = field, selStart = c, selEnd = c, beforeText = field.substring(0, c), afterText = field.substring(c))
        val session = RefineSession(port, router(Counting(EngineId.GEMMA)))
        val ready = session.prepare(req(selectionStart = c, selectionEnd = c, scope = RefineScope.SENTENCE)) as RefineOutcome.Ready
        assertEquals("Second thought.", ready.source?.text)
    }

    @Test fun every_refusal_cause_has_its_own_word_and_the_fallback_is_never_refused() {
        val words = mapOf(
            RefineSession.SENSITIVE_REFUSAL to "sensitive",
            RefineSession.NO_FIELD to "no_field",
            RefineSession.HOST_CHANGED to "host_changed",
            "Can't read this field" to "unreadable",
            "Can't read the full sentence" to "sentence_unreadable",
            "Nothing to refine" to "nothing_to_refine",
            ScopeReader.SELECTION_TOO_LONG to "selection_too_long",
            ScopeReader.SENTENCE_TOO_LONG to "sentence_too_long",
            ScopeReader.TOO_LONG to "too_long",
        )
        words.forEach { (reason, word) -> assertEquals(word, RefineSession.refusalWord(reason)) }
        // No two causes share a word, so the line always names one cause.
        assertEquals(words.size, words.values.toSet().size)
        // The fallback is "other", never "refused": the field log showed "refused: refused" (#457).
        assertEquals("other", RefineSession.refusalWord("a reason nobody knows"))
        assertFalse(RefineSession.refusalWord("a reason nobody knows") == "refused")
        // A refusal word is never the reason string, so no field text can reach the log.
        assertFalse(RefineSession.refusalWord(RefineSession.NO_FIELD).contains(" "))
    }

}
