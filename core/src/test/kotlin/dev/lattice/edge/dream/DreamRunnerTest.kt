package dev.lattice.edge.dream

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.EngineId
import dev.lattice.edge.model.ToolSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The run pipeline with a fake store and a fake engine. */
class DreamRunnerTest {
    private val day = DreamSchedule.DAY_MILLIS
    private var now = 100 * day

    private class FakeEngine(
        override val id: EngineId = EngineId.GEMMA,
        val reply: (String) -> String = { "NONE" },
        val hang: Boolean = false,
        val error: String? = null,
    ) : ChatEngine {
        val prompts = ArrayList<String>()
        val turns = ArrayList<TurnContext>()
        override suspend fun available() = true
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>): Flow<ChatEvent> = stream(history, tools, TurnContext())
        override fun stream(history: List<ChatMsg>, tools: List<ToolSpec>, turn: TurnContext): Flow<ChatEvent> = flow {
            val p = history.last().content
            prompts.add(p)
            turns.add(turn)
            if (hang) awaitCancellation()
            if (error != null) { emit(ChatEvent.Error(error)); return@flow }
            emit(ChatEvent.Token(reply(p)))
            emit(ChatEvent.Done)
        }
    }

    private inner class FakeStore(val input: DreamGatherInput, var cutoff: Long? = 0L) : DreamStore {
        var purgedBefore: Long? = null
        val proposals = ArrayList<ProposalRow>()
        val statuses = HashMap<Long, String>()
        val applied = ArrayList<Triple<String, List<Long>, String>>()
        var run: DreamRunRecord? = null
        var past: List<PastProposal> = emptyList()
        var tidyResult = TidyUpResult.APPLIED

        override suspend fun purgeBefore(cutoffMillis: Long) { purgedBefore = cutoffMillis }
        override suspend fun cutoffMessageId() = cutoff
        override suspend fun gatherInput(cutoff: Long, cloud: Boolean) = input.copy(cutoffMessageId = cutoff, cloud = cloud)
        override suspend fun knownEmoji() = emptySet<String>()
        override suspend fun alreadyPromoted() = emptySet<Long>()
        override suspend fun pastProposals(kind: String, targetKey: String, identityHash: String) =
            past.filter { (it.kind == kind && it.targetKey == targetKey) || it.identityHash == identityHash }
        override suspend fun startRun(startedAt: Long, trigger: String, engine: String, constraintsMet: Boolean) = 7L
        override suspend fun insertProposal(p: ProposalRow): Long {
            proposals.add(p)
            statuses[proposals.size.toLong()] = p.status
            return proposals.size.toLong()
        }
        override suspend fun applyTidyUp(proposalId: Long, kind: String, noteIds: List<Long>, text: String, now: Long): TidyUpResult {
            applied.add(Triple(kind, noteIds, text))
            if (tidyResult == TidyUpResult.APPLIED) statuses[proposalId] = ProposalStatus.APPLIED
            return tidyResult
        }
        override suspend fun finishRun(runId: Long, run: DreamRunRecord) { this.run = run }
    }

    private fun msg(id: Long, role: String = "ASSISTANT", text: String = "reply $id", private: Boolean = false) =
        DreamMessage(id, 1, role, text, now - day, private)

    /** Five reactions with one emoji on three replies, and two duplicate notes. */
    private fun fixture(extraNotes: List<DreamNote> = emptyList(), extraMessages: List<DreamMessage> = emptyList()): DreamGatherInput {
        val messages = listOf(msg(11), msg(12), msg(13)) + extraMessages
        val reactions = (1L..5L).map { DreamReaction(it, 11 + (it % 3), "🔥", now - day + it) }
        val notes = listOf(
            DreamNote(21, "buy oat milk on friday", "user", false, now - 2 * day),
            DreamNote(22, "Buy oat milk on Friday!", "user", false, now - day),
        ) + extraNotes
        return DreamGatherInput(messages, reactions, notes, emptyList(), emptyList(), cutoffMessageId = 0L, cloud = false)
    }

    private fun runner(store: DreamStore) = DreamRunner(store, clock = { now })

    @Test fun emoji_proposal_is_pending_and_merge_is_applied() = runBlocking {
        val store = FakeStore(fixture())
        val engine = FakeEngine(reply = { "EMOJI|🔥|this is great\nMERGE|21,22|Buy oat milk on Friday" })
        val report = runner(store).run(engine, false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertEquals(DreamOutcome.COMPLETED, report.outcome)
        assertEquals(2, report.proposals)
        assertEquals(ProposalStatus.PENDING, store.proposals.first { it.kind == ProposalKind.EMOJI_MEANING }.status)
        assertEquals(listOf(Triple(ProposalKind.NOTE_MERGE, listOf(21L, 22L), "Buy oat milk on Friday")), store.applied)
        val run = store.run!!
        assertEquals(DreamOutcome.COMPLETED, run.outcome)
        assertEquals("GEMMA", run.engine)
        assertEquals(2, run.proposalsMade)
        assertTrue(run.promptTextSent.contains("PAIR 21,22"))
        assertTrue(run.rawOutputMasked.contains("EMOJI|"))
    }

    @Test fun dream_turns_use_the_reserved_conversation_id_and_no_tools() = runBlocking {
        val engine = FakeEngine()
        runner(FakeStore(fixture())).run(engine, false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertTrue(engine.turns.isNotEmpty())
        assertTrue(engine.turns.all { it.conversationId == "dream" })
    }

    @Test fun retention_purges_before_the_journal_setting() = runBlocking {
        val store = FakeStore(fixture())
        runner(store).run(FakeEngine(), false, DreamSettings(journalDays = 14), DreamTrigger.NIGHTLY, true)
        assertEquals(now - 14 * day, store.purgedBefore)
    }

    @Test fun a_null_cutoff_refuses_without_calling_the_engine_and_still_journals() = runBlocking {
        val store = FakeStore(fixture(), cutoff = null)
        val engine = FakeEngine()
        val report = runner(store).run(engine, false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertTrue(engine.prompts.isEmpty())
        assertEquals(DreamOutcome.FAILED, report.outcome)
        assertEquals(DreamRefusal.NO_CUTOFF.name, store.run!!.errorText)
    }

    @Test fun an_engine_error_fails_the_run_without_fallback_and_journals() = runBlocking {
        val store = FakeStore(fixture())
        val report = runner(store).run(FakeEngine(error = "boom"), false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertEquals(DreamOutcome.FAILED, report.outcome)
        assertTrue(store.run!!.errorText!!.contains("boom"))
        assertTrue(store.proposals.isEmpty())
    }

    @Test fun parse_discards_are_counted_in_the_journal() = runBlocking {
        val store = FakeStore(fixture())
        runner(store).run(FakeEngine(reply = { "MERGE|21,99|x\nhello" }), false, DreamSettings(), DreamTrigger.MANUAL, true)
        val d = store.run!!.discardedJson
        assertTrue(d, d.contains("id_not_in_prompt"))
        assertTrue(d, d.contains("not_a_proposal_line"))
    }

    @Test fun the_proposal_cap_holds() = runBlocking {
        val store = FakeStore(fixture())
        val report = runner(store).run(
            FakeEngine(reply = { "EMOJI|🔥|great\nMERGE|21,22|merged" }), false, DreamSettings(maxProposals = 1), DreamTrigger.MANUAL, true,
        )
        assertEquals(1, report.proposals)
        assertEquals(1, store.proposals.size)
    }

    @Test fun a_rejected_proposal_is_not_made_again() = runBlocking {
        val store = FakeStore(fixture())
        val hash = ProposalIdentity.identityHash(ProposalKind.EMOJI_MEANING, "🔥", "great")
        store.past = listOf(PastProposal(ProposalKind.EMOJI_MEANING, "🔥", hash, ProposalStatus.REJECTED, now - day))
        val report = runner(store).run(FakeEngine(reply = { "EMOJI|🔥|great" }), false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertEquals(0, report.proposals)
        assertTrue(store.run!!.discardedJson.contains("blocked_identical_rejected_recently"))
    }

    @Test fun a_refused_tidy_up_is_not_counted() = runBlocking {
        val store = FakeStore(fixture()).apply { tidyResult = TidyUpResult.PRIVACY_MISMATCH }
        val report = runner(store).run(FakeEngine(reply = { "MERGE|21,22|merged" }), false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertEquals(0, report.proposals)
        assertTrue(store.run!!.discardedJson.contains("tidy_up_privacy_mismatch"))
    }

    @Test fun a_chat_preemption_ends_as_cancelled_by_chat_and_journals() = runBlocking {
        val store = FakeStore(fixture())
        var preempted = false
        val job = async { runner(store).run(FakeEngine(hang = true), false, DreamSettings(), DreamTrigger.MANUAL, true) { preempted } }
        repeat(20) { yield() }
        preempted = true
        job.cancel(DreamPreemptedException())
        val thrown = runCatching { job.await() }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
        assertEquals(DreamOutcome.CANCELLED_BY_CHAT, store.run!!.outcome)
    }

    @Test fun the_wall_clock_cap_times_out_and_journals() = runBlocking {
        val store = FakeStore(fixture())
        // maxMinutes is at least 1, so the test passes a short cap directly.
        val report = DreamRunner(store, clock = { now }).runWithTimeoutForTest(FakeEngine(hang = true), store)
        assertEquals(DreamOutcome.TIMED_OUT, report.outcome)
        assertEquals(DreamOutcome.TIMED_OUT, store.run!!.outcome)
    }

    private suspend fun DreamRunner.runWithTimeoutForTest(engine: ChatEngine, store: FakeStore): DreamRunReport =
        run(engine, false, DreamSettings(), DreamTrigger.MANUAL, true, timeoutMillis = 50)

    @Test fun the_cloud_prompt_holds_no_private_note_private_message_or_local_only_text() = runBlocking {
        val privateNote = DreamNote(30, "my private diary line about the clinic", "user", true, now - day)
        val quoting = DreamNote(31, "remember: my private diary line about the clinic", "user", false, now - day)
        val quoting2 = DreamNote(32, "remember: my private diary line about the clinic!", "user", false, now - day)
        val privateMsg = msg(14, text = "private mode answer about payroll numbers", private = true)
        val quotesMsg = DreamNote(33, "private mode answer about payroll numbers", "user", false, now - day)
        val quotesMsg2 = DreamNote(34, "private mode answer about payroll numbers.", "user", false, now - day)
        val onDeviceOnly = msg(15, text = "screen text from the bank app").copy(routeReason = dev.lattice.edge.screen.LocalOnlyRows.MARKER)
        val localRecord = DreamRecord("r1", "user", "locker", "locker code 7731 north wing", tags = listOf("local-only"), verified = true)
        val withRecordQuote = DreamNote(35, "the locker code 7731 north wing is handy", "user", false, now - day)
        val withRecordQuote2 = DreamNote(36, "the locker code 7731 north wing is handy!", "user", false, now - day)
        val input = fixture(
            extraNotes = listOf(privateNote, quoting, quoting2, quotesMsg, quotesMsg2, withRecordQuote, withRecordQuote2),
            extraMessages = listOf(privateMsg, onDeviceOnly),
        ).copy(records = listOf(localRecord))
        val store = FakeStore(input)
        val engine = FakeEngine(id = EngineId.OWUI)
        runner(store).run(engine, true, DreamSettings(), DreamTrigger.MANUAL, true)
        val sent = engine.prompts.joinToString("\n")
        assertTrue(sent.contains("oat milk"))
        for (secret in listOf("diary", "payroll", "bank app", "7731")) assertFalse(secret, sent.contains(secret))
        assertFalse(store.run!!.promptTextSent.contains("7731"))
    }

    @Test fun promote_is_made_in_code_and_never_sent_to_the_model() = runBlocking {
        val pin = DreamNote(40, "Sourdough starter feeding schedule\nflour and water", "pin", false, now - 30 * day)
        val store = FakeStore(fixture(extraNotes = listOf(pin)))
        val engine = FakeEngine()
        runner(store).run(engine, false, DreamSettings(), DreamTrigger.MANUAL, true)
        val promote = store.proposals.single { it.kind == ProposalKind.PROMOTE_TO_WIKI }
        assertEquals(ProposalStatus.PENDING, promote.status)
        assertNull(engine.prompts.firstOrNull { it.contains("Sourdough") })
    }

    @Test fun the_journal_is_masked_on_an_on_device_pass_too() = runBlocking {
        // Review MAJOR 2: a containment pair, a short PIN, full-width digits and a zero-width space.
        val long = DreamRecord("r1", "user", "code", "locker code 7731 north wing", tags = listOf("local-only"), verified = true)
        val short = DreamRecord("r2", "user", "pin", "418", tags = listOf("local-only"), verified = true)
        val a = DreamNote(50, "the locker code \uFF17\uFF17\uFF13\uFF11 north wing, pin 418", "user", false, now - 2 * day)
        val b = DreamNote(51, "The locker code \uFF17\uFF17\uFF13\uFF11 north wing, pin 418!", "user", false, now - day)
        val store = FakeStore(fixture(extraNotes = listOf(a, b)).copy(records = listOf(long, short)))
        val engine = FakeEngine(reply = { "NONE Locker\u200B code 7731 North  wing and 418" })
        runner(store).run(engine, false, DreamSettings(), DreamTrigger.MANUAL, true)
        assertTrue(engine.prompts.joinToString().contains("north wing"))
        val run = store.run!!
        for (t in listOf(run.promptTextSent, run.rawOutputMasked)) {
            for (secret in listOf("7731", "\uFF17\uFF17\uFF13\uFF11", "418", "north wing")) assertFalse("$secret in $t", t.contains(secret, ignoreCase = true))
            assertTrue(t.contains(DreamGather.MASK))
        }
        assertTrue(run.promptTextSent.contains("oat milk"))
    }

    @Test fun a_refusal_is_journalled_with_its_reason() = runBlocking {
        val store = FakeStore(fixture())
        val report = runner(store).refuse(DreamTrigger.MANUAL, "GEMMA", DreamRefusal.RECENT_CHAT.name)
        assertEquals(DreamOutcome.REFUSED, report.outcome)
        assertEquals(DreamOutcome.REFUSED, store.run!!.outcome)
        assertEquals("RECENT_CHAT", store.run!!.errorText)
        assertFalse(store.run!!.constraintsMet)
    }

    @Test fun a_system_cancel_is_cancelled_not_failed() = runBlocking {
        val store = FakeStore(fixture())
        val engine = FakeEngine(hang = true)
        val job = async { runner(store).run(engine, false, DreamSettings(), DreamTrigger.NIGHTLY, true, cancelReason = { "constraint_lost" }) }
        while (engine.prompts.isEmpty()) yield()
        job.cancel()
        runCatching { job.await() }
        assertEquals(DreamOutcome.CANCELLED, store.run!!.outcome)
        assertEquals("constraint_lost", store.run!!.errorText)
    }

    @Test fun a_run_closes_interrupted_runs_first() = runBlocking {
        var closed: Long? = null
        val base = FakeStore(fixture())
        val store = object : DreamStore by base {
            override suspend fun closeInterrupted(now: Long) { closed = now }
        }
        runner(store).run(FakeEngine(), false, DreamSettings(), DreamTrigger.NIGHTLY, true)
        assertEquals(now, closed)
    }
}
