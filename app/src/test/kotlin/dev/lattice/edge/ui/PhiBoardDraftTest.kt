package dev.lattice.edge.ui

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.Role
import dev.lattice.edge.model.ToolSpec
import dev.lattice.edge.runner.FileCheckpointStore
import dev.lattice.edge.runner.LogRecord
import dev.lattice.edge.runner.LogVerifier
import dev.lattice.edge.runner.MemoryCheckpointStore
import dev.lattice.edge.runner.NodeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Phi board's on-phone draft: the parser, the board's own chained log, and the single-flight state.
 *
 * A draft never touches the tile's own note by itself and never frees the model on a timeout or a
 * cancel; only the Accept taps and the Reset button do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PhiBoardDraftTest {
    // ---- the parser -----------------------------------------------------------------------------

    @Test fun a_two_key_object_parses() {
        val d = parsePhiTileDraft("{\"note\": \"Ship the keyboard fixes\", \"proposed_state\": \"WAIT\"}")
        assertTrue(d.parseOk)
        assertEquals("Ship the keyboard fixes", d.note)
        assertEquals("WAIT", d.proposedState)
    }

    @Test fun a_fenced_object_parses() {
        val d = parsePhiTileDraft("```json\n{\"note\": \"Check the audit\", \"proposed_state\": \"GATE\"}\n```")
        assertTrue(d.parseOk)
        assertEquals("Check the audit", d.note)
        assertEquals("GATE", d.proposedState)
    }

    @Test fun a_note_only_object_parses() {
        val d = parsePhiTileDraft("{\"note\": \"Waiting on the Pixel run\"}")
        assertTrue(d.parseOk)
        assertEquals("Waiting on the Pixel run", d.note)
        assertNull(d.proposedState)
    }

    @Test fun a_lower_case_state_is_upper_cased() {
        val d = parsePhiTileDraft("{\"note\": \"Verify on the phone\", \"proposed_state\": \"done\"}")
        assertTrue(d.parseOk)
        assertEquals("DONE", d.proposedState)
    }

    @Test fun a_state_the_board_does_not_know_fails_and_is_dropped() {
        val raw = "{\"note\": \"Something\", \"proposed_state\": \"PENDING\"}"
        val d = parsePhiTileDraft(raw)
        assertFalse(d.parseOk)
        assertNull(d.proposedState)
        assertEquals(raw, d.raw)
    }

    @Test fun extra_keys_are_ignored() {
        val d = parsePhiTileDraft("{\"note\": \"Sell the offer\", \"proposed_state\": \"FOG\", \"confidence\": 0.4, \"tags\": [\"a\"]}")
        assertTrue(d.parseOk)
        assertEquals("Sell the offer", d.note)
        assertEquals("FOG", d.proposedState)
    }

    @Test fun malformed_text_fails_and_keeps_its_words() {
        val raw = "I think we should ship it and then check the audit."
        val d = parsePhiTileDraft(raw)
        assertFalse(d.parseOk)
        assertEquals(raw, d.raw)
        assertNull(d.proposedState)
    }

    @Test fun an_empty_answer_fails() {
        val d = parsePhiTileDraft("")
        assertFalse(d.parseOk)
        assertNull(d.proposedState)
        assertEquals("", d.raw)
    }

    // ---- the chained log ------------------------------------------------------------------------

    @Test fun the_phi_board_thread_verifies_across_every_action() = runTest {
        val dir = java.nio.file.Files.createTempDirectory("phi-board-log").toFile()
        val store = FileCheckpointStore(dir)
        val log = PhiBoardLog(store, StandardTestDispatcher(testScheduler))
        log.append("draft:A2", NodeState.AWAITING_APPROVAL, "{\"note\": \"Ship it\", \"proposed_state\": \"WAIT\"}", "action=draft; parse_ok=true; proposed_state=WAIT; latency_ms=12")
        log.append("draft:B2", NodeState.AWAITING_APPROVAL, "not json at all", "action=draft; parse_ok=false; proposed_state=none; latency_ms=9")
        log.append("accept:A2", NodeState.DONE, null, "action=accept; applied_state=WAIT; note_mode=append; parse_ok=true")
        log.append("reject:B2", NodeState.SKIPPED, null, "action=reject")
        log.append("cancel:C2", NodeState.HELD, null, "action=cancel; latency_ms=1500")
        log.append("draft:C2", NodeState.ERROR, null, "action=error; kind=timeout; latency_ms=60000")
        val records = store.read(PhiBoardLog.THREAD_ID)
        assertEquals(7, records.size)
        assertEquals("@run", records.first().nodeId)
        assertEquals(0, records.first().seq)
        assertEquals(LogRecord.GENESIS, records.first().prevHash)
        assertNull(LogVerifier.verify(records))
    }

    // ---- the single-flight state ----------------------------------------------------------------

    private class FakeEngine(private val tokens: String? = null, private val hang: Boolean = false, private val failure: String? = null) : ChatEngine {
        override val id: EngineId = EngineId.GEMMA
        var lastTurn: TurnContext? = null
            private set
        var lastHistory: List<ChatMsg> = emptyList()
            private set
        override suspend fun available(): Boolean = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = flow {
            if (hang) awaitCancellation()
            failure?.let { throw IllegalStateException(it) }
            tokens?.let { emit(ChatEvent.Token(it)) }
            emit(ChatEvent.Done)
        }
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> {
            lastTurn = turn
            lastHistory = history
            return stream(history, tools)
        }
    }

    private fun log(store: dev.lattice.edge.runner.CheckpointStore, scope: kotlinx.coroutines.test.TestScope) =
        PhiBoardLog(store, StandardTestDispatcher(scope.testScheduler))

    @Test fun a_draft_lands_on_the_tile_it_was_asked_for() = runTest {
        val engine = FakeEngine("{\"note\": \"Ship it\", \"proposed_state\": \"done\"}")
        val controller = PhiBoardDraftController(engine, log(MemoryCheckpointStore(), this), this)
        controller.draft("A2", "Spec", "v1.3.1", "DONE", "")
        advanceUntilIdle()
        assertNull(controller.inFlightTileId)
        assertEquals(setOf("A2"), controller.pending.keys.toSet())
        assertEquals("Ship it", controller.pending["A2"]?.parsed?.note)
        assertEquals("DONE", controller.pending["A2"]?.parsed?.proposedState)
        assertEquals(256, engine.lastTurn?.maxTokens)
        assertEquals(false, engine.lastTurn?.thinking)
    }

    @Test fun the_preview_is_the_user_message_the_turn_sends() = runTest {
        val engine = FakeEngine("{\"note\": \"Ship it\"}")
        val controller = PhiBoardDraftController(engine, log(MemoryCheckpointStore(), this), this)
        controller.draft("C2", "Audit", "wait", "WAIT", "a <b> note")
        advanceUntilIdle()
        val preview = phiHandoffPreview("C2", "Audit", "wait", "WAIT", "a <b> note", null)
        val sys = engine.lastHistory.single { it.role == Role.SYSTEM }.content
        val usr = engine.lastHistory.single { it.role == Role.USER }.content
        assertEquals("SYSTEM:\n$sys\n\nUSER:\n$usr", preview.payload)
    }

    @Test fun a_timeout_says_so_and_only_the_reset_button_frees_the_model() = runTest {
        var reset = false
        val controller = PhiBoardDraftController(FakeEngine(hang = true), log(MemoryCheckpointStore(), this), this)
        controller.draft("B2", "Core", "tests ok", "DONE", "")
        advanceUntilIdle()
        assertEquals(PHI_DRAFT_BUSY, controller.message)
        assertNull(controller.inFlightTileId)
        assertTrue(controller.pending.isEmpty())
        assertFalse(reset)
        controller.resetModel { reset = true }
        advanceUntilIdle()
        assertTrue(reset)
    }

    @Test fun a_cancel_stops_the_turn_and_logs_it_without_freeing_the_model() = runTest {
        val store = MemoryCheckpointStore()
        val controller = PhiBoardDraftController(FakeEngine(hang = true), log(store, this), this)
        controller.draft("C2", "Audit", "wait", "WAIT", "")
        controller.cancel()
        advanceUntilIdle()
        assertNull(controller.inFlightTileId)
        val records = store.read(PhiBoardLog.THREAD_ID)
        assertTrue(records.any { it.state == NodeState.HELD && it.note.startsWith("action=cancel;") })
        assertNull(LogVerifier.verify(records))
    }

    // ---- the tile prompt -------------------------------------------------------------------------

    @Test fun the_tile_prompt_escapes_what_could_end_an_attribute() {
        val u = PhiTileDraftPrompt.user("a&b\"c", "T&D \"x\"", "sub", "WAIT", "")
        assertTrue(u.contains("id=\"a&amp;b&quot;c\""))
        assertTrue(u.contains("title=\"T&amp;D &quot;x&quot;\""))
        // No raw quote survives inside an attribute value.
        assertFalse(u.contains("\"x\""))
    }

    @Test fun an_attribute_value_escapes_the_apostrophe_too() {
        val u = PhiTileDraftPrompt.user("a'b", "it's", "sub", "WAIT", "")
        assertTrue(u.contains("id=\"a&apos;b\""))
        assertTrue(u.contains("title=\"it&apos;s\""))
    }

    @Test fun the_note_keeps_its_apostrophes_but_loses_its_angle_brackets() {
        val u = PhiTileDraftPrompt.user("A2", "Spec", "sub", "WAIT", "don't ship <this>")
        assertTrue(u.contains("note: don't ship &lt;this&gt;"))
    }

    @Test fun the_tile_prompt_redacts_sensitive_tokens_before_sending() {
        val u = PhiTileDraftPrompt.user(
            tileId = "C2",
            title = "Card 4111 2222 3333 4444",
            sub = "token 987654",
            state = "WAIT",
            note = "ssn 123-45-6789\nverification code 123456\nkeep this line",
        )
        assertFalse(u.contains("4111"))
        assertFalse(u.contains("987654"))
        assertFalse(u.contains("123-45-6789"))
        assertFalse(u.contains("123456"))
        assertTrue(u.contains("[number]"))
        assertTrue(u.contains("[code]"))
        assertTrue(u.contains("[id]"))
        assertTrue(u.contains("\nkeep this line"))
    }

    @Test fun a_log_write_failure_is_contained_without_crashing_or_double_logging() = runTest {
        val base = MemoryCheckpointStore()
        val failing = object : dev.lattice.edge.runner.CheckpointStore by base {
            var attempts = 0
            override fun append(record: LogRecord) {
                attempts++
                throw IllegalStateException("disk full")
            }
        }
        val controller = PhiBoardDraftController(FakeEngine("{\"note\": \"Ship it\"}"), log(failing, this), this)
        controller.draft("A2", "Spec", "v1.3.1", "DONE", "")
        advanceUntilIdle()
        assertNull(controller.inFlightTileId)
        assertEquals(setOf("A2"), controller.pending.keys.toSet())
        assertTrue(controller.message?.startsWith("Log write failed:") == true)
        assertEquals(1, failing.attempts)
    }

    @Test fun a_failing_draft_path_logs_one_error_record_and_keeps_the_message() = runTest {
        val store = MemoryCheckpointStore()
        val controller = PhiBoardDraftController(FakeEngine(failure = "model crashed"), log(store, this), this)
        controller.draft("A2", "Spec", "v1.3.1", "DONE", "")
        advanceUntilIdle()
        assertEquals("Gemma stopped: model crashed", controller.message)
        val records = store.read(PhiBoardLog.THREAD_ID)
        assertEquals(2, records.size)
        assertEquals(1, records.count { it.nodeId == "draft:A2" && it.state == NodeState.ERROR })
        assertNull(LogVerifier.verify(records))
    }

    @Test fun a_log_failure_on_a_failed_draft_is_still_visible() = runTest {
        val base = MemoryCheckpointStore()
        val failing = object : dev.lattice.edge.runner.CheckpointStore by base {
            var attempts = 0
            override fun append(record: LogRecord) {
                attempts++
                throw IllegalStateException("disk full")
            }
        }
        val controller = PhiBoardDraftController(FakeEngine(failure = "model crashed"), log(failing, this), this)
        controller.draft("A2", "Spec", "v1.3.1", "DONE", "")
        advanceUntilIdle()
        val message = controller.message.orEmpty()
        assertTrue(message.contains("Gemma stopped: model crashed"))
        assertTrue(message.contains("Log write failed: disk full"))
        assertEquals(1, failing.attempts)
    }

    @Test fun a_log_cancellation_is_not_swallowed_as_a_write_failure() = runTest {
        val base = MemoryCheckpointStore()
        val cancelling = object : dev.lattice.edge.runner.CheckpointStore by base {
            var attempts = 0
            override fun append(record: LogRecord) {
                attempts++
                throw CancellationException("cancelled")
            }
        }
        val controller = PhiBoardDraftController(FakeEngine("{\"note\": \"Ship it\"}"), log(cancelling, this), this)
        controller.draft("A2", "Spec", "v1.3.1", "DONE", "")
        advanceUntilIdle()
        assertNull(controller.message)
        assertNull(controller.inFlightTileId)
        assertEquals(1, cancelling.attempts)
        assertTrue(controller.pending.containsKey("A2"))
    }

    @Test fun clear_shadow_drops_only_that_tiles_score() = runTest {
        val engine = FakeEngine("{\"note\": \"Ship it\"}")
        val embedder = object : ShadowEmbedder {
            override suspend fun signature(): String? = "fake-embedder"
            override suspend fun embed(text: String): FloatArray = FloatArray(PhiShadowContract.DIM) { if (it == 0) 1f else 0f }
        }
        val scorer = ShadowScorer(embedder, StandardTestDispatcher(testScheduler))
        val controller = PhiBoardDraftController(engine, log(MemoryCheckpointStore(), this), this, shadow = scorer)
        controller.draft("A2", "Spec", "sub", "WAIT", "note a")
        advanceUntilIdle()
        controller.draft("B2", "Core", "sub", "WAIT", "note b")
        advanceUntilIdle()
        assertTrue("A2" in controller.shadowScores && "B2" in controller.shadowScores)
        controller.clearShadow("A2")
        assertFalse("A2" in controller.shadowScores)
        assertTrue("B2" in controller.shadowScores)
    }
}
