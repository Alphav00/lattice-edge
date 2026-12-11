package dev.lattice.edge.data.schema

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.lattice.edge.data.ALL_MIGRATIONS
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.DreamRunEntity
import dev.lattice.edge.data.MemoryProposalEntity
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.MessageReactionEntity
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.data.SessionEntity
import dev.lattice.edge.dream.DREAM_NOTE_SOURCE
import dev.lattice.edge.dream.DreamGather
import dev.lattice.edge.dream.DreamOutcome
import dev.lattice.edge.dream.DreamRunner
import dev.lattice.edge.dream.ProposalKind
import dev.lattice.edge.dream.ProposalRow
import dev.lattice.edge.dream.ProposalStatus
import dev.lattice.edge.dream.RoomDreamStore
import dev.lattice.edge.dream.TidyUpResult
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The dream store against a real Room database: journal retention, tidy-up apply and undo, and the
 * gather input mapping. Writes no settings (the cutoff is a lambda); the database is never a real one.
 */
@RunWith(AndroidJUnit4::class)
class RoomDreamStoreTest {
    init {
        require(DB_NAME !in REAL_DB_NAMES) { "Test database name $DB_NAME is a real app database" }
    }

    private val targetContext get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var store: RoomDreamStore

    @Before fun setUp() {
        targetContext.deleteDatabase(DB_NAME)
        db = Room.databaseBuilder(targetContext, AppDatabase::class.java, DB_NAME)
            .addMigrations(*ALL_MIGRATIONS)
            .addCallback(AppDatabase.CALLBACK)
            .allowMainThreadQueries()
            .build()
        store = RoomDreamStore(db, records = { emptyList() }, cutoff = { 0L })
    }

    @After fun tearDown() {
        db.close()
        targetContext.deleteDatabase(DB_NAME)
    }

    private fun run(startedAt: Long) = DreamRunEntity(
        startedAt = startedAt, triggerKind = "MANUAL", engine = "GEMMA", constraintsMet = true, promptTextSent = "",
        rawOutputMasked = "", inputCounts = "{}", proposalsMade = 0, discardedJson = "{}", outcome = DreamOutcome.COMPLETED,
    )

    private fun proposal(runId: Long, status: String, target: String = "1") = MemoryProposalEntity(
        runId = runId, kind = ProposalKind.EMOJI_MEANING, targetKey = target, payloadJson = "{}", evidenceJson = "{}",
        identityHash = "h$runId$status", status = status, createdAt = 0,
    )

    @Test fun purge_before_drops_old_runs_and_decided_proposals_and_keeps_pending_ones() = runBlocking<Unit> {
        val runs = db.dreamRunDao()
        val proposals = db.memoryProposalDao()
        val oldDecided = runs.insert(run(100))
        val oldPending = runs.insert(run(200))
        val fresh = runs.insert(run(5_000))
        val p1 = proposals.insert(proposal(oldDecided, ProposalStatus.REJECTED))
        val p2 = proposals.insert(proposal(oldPending, ProposalStatus.PENDING))
        val p3 = proposals.insert(proposal(fresh, ProposalStatus.APPLIED))

        store.purgeBefore(1_000)

        assertNull(runs.get(oldDecided))
        assertNull(proposals.get(p1))
        // A pending proposal outlives retention, and so does the run it names.
        assertNotNull(proposals.get(p2))
        assertNotNull(runs.get(oldPending))
        assertNotNull(runs.get(fresh))
        assertNotNull(proposals.get(p3))
    }

    private suspend fun pendingTidy(kind: String, ids: List<Long>): Long = store.insertProposal(
        ProposalRow(1, kind, ids.joinToString(","), "{}", "{}", "h-$kind", ProposalStatus.PENDING, 0),
    )

    @Test fun merge_writes_a_dream_note_tombstones_both_and_undo_restores() = runBlocking<Unit> {
        val notes = db.noteDao()
        val a = notes.insert(NoteEntity(text = "buy oat milk", createdAt = 1))
        val b = notes.insert(NoteEntity(text = "Buy oat milk!", createdAt = 2))
        val pid = pendingTidy(ProposalKind.NOTE_MERGE, listOf(a, b))

        assertEquals(TidyUpResult.APPLIED, store.applyTidyUp(pid, ProposalKind.NOTE_MERGE, listOf(a, b), "Buy oat milk", 50))

        val p = db.memoryProposalDao().get(pid)!!
        assertEquals(ProposalStatus.APPLIED, p.status)
        // The old texts stay on the proposal for undo.
        assertTrue(p.payloadJson.contains("buy oat milk") && p.payloadJson.contains("Buy oat milk!"))
        val mergedId = p.appliedRecordId!!.removePrefix("note:").toLong()
        val merged = notes.get(mergedId)!!
        assertEquals(DREAM_NOTE_SOURCE, merged.source)
        assertEquals("[$a,$b]", merged.derivedFrom)
        assertEquals(50L, notes.get(a)!!.deletedAt)
        assertEquals(50L, notes.get(b)!!.deletedAt)

        assertTrue(store.undoTidyUp(pid, 60))
        assertNull(notes.get(a)!!.deletedAt)
        assertNull(notes.get(b)!!.deletedAt)
        assertEquals(60L, notes.get(mergedId)!!.deletedAt)
        assertEquals(ProposalStatus.UNDONE, db.memoryProposalDao().get(pid)!!.status)
        assertFalse(store.undoTidyUp(pid, 70))
    }

    @Test fun drop_is_a_tombstone_and_undo_restores_it() = runBlocking<Unit> {
        val notes = db.noteDao()
        val a = notes.insert(NoteEntity(text = "old", createdAt = 1))
        val pid = pendingTidy(ProposalKind.NOTE_DROP, listOf(a))
        assertEquals(TidyUpResult.APPLIED, store.applyTidyUp(pid, ProposalKind.NOTE_DROP, listOf(a), "duplicate", 50))
        assertEquals("old", notes.get(a)!!.text)
        assertEquals(50L, notes.get(a)!!.deletedAt)
        assertTrue(store.undoTidyUp(pid, 60))
        assertNull(notes.get(a)!!.deletedAt)
    }

    @Test fun private_is_never_merged_with_public() = runBlocking<Unit> {
        val notes = db.noteDao()
        val a = notes.insert(NoteEntity(text = "same text", createdAt = 1, isPrivate = true))
        val b = notes.insert(NoteEntity(text = "same text", createdAt = 2))
        val pid = pendingTidy(ProposalKind.NOTE_MERGE, listOf(a, b))
        assertEquals(TidyUpResult.PRIVACY_MISMATCH, store.applyTidyUp(pid, ProposalKind.NOTE_MERGE, listOf(a, b), "same text", 50))
        assertNull(notes.get(a)!!.deletedAt)
        assertNull(notes.get(b)!!.deletedAt)
        assertEquals(ProposalStatus.DISCARDED, db.memoryProposalDao().get(pid)!!.status)
    }

    @Test fun gather_input_keeps_reactions_on_assistant_replies_only_and_maps_private() = runBlocking<Unit> {
        val m = db.messageDao()
        val user = m.insert(MessageEntity(role = "USER", content = "hi", isPrivate = true))
        val reply = m.insert(MessageEntity(role = "ASSISTANT", content = "hello", reasoning = "thought"))
        db.messageReactionDao().insert(MessageReactionEntity(messageId = user, emoji = "🔥"))
        val onReply = db.messageReactionDao().insert(MessageReactionEntity(messageId = reply, emoji = "🔥"))
        val input = store.gatherInput(0L, cloud = false)
        assertEquals(listOf(onReply), input.reactions.map { it.id })
        assertTrue(input.messages.first { it.id == user }.isPrivate)
        assertEquals("thought", input.messages.first { it.id == reply }.reasoning)
        assertEquals(0L, input.cutoffMessageId)
    }

    private suspend fun chat(noDream: Boolean = false): Pair<Long, Long> {
        val s = db.sessionDao().insert(SessionEntity(title = "chat", noDream = noDream))
        return s to db.messageDao().insert(MessageEntity(role = "ASSISTANT", content = "reply", sessionId = s))
    }

    private suspend fun markNoDream(session: Long) {
        val dao = db.sessionDao()
        dao.update(dao.get(session)!!.copy(noDream = true))
    }

    private suspend fun merge(a: Long, b: Long): Pair<TidyUpResult, Long?> {
        val pid = pendingTidy(ProposalKind.NOTE_MERGE, listOf(a, b))
        val r = store.applyTidyUp(pid, ProposalKind.NOTE_MERGE, listOf(a, b), "merged pin", 50)
        return r to db.memoryProposalDao().get(pid)!!.appliedRecordId?.removePrefix("note:")?.toLong()
    }

    @Test fun a_merge_keeps_the_shared_source_and_a_later_no_dream_drops_the_merged_note() = runBlocking<Unit> {
        val (session, msg) = chat()
        val notes = db.noteDao()
        val a = notes.insert(NoteEntity(text = "pinned fact", createdAt = 1, source = "pin", sourceMessageId = msg))
        val b = notes.insert(NoteEntity(text = "pinned fact!", createdAt = 2, source = "pin", sourceMessageId = msg))
        val (r, merged) = merge(a, b)
        assertEquals(TidyUpResult.APPLIED, r)
        assertEquals(msg, notes.get(merged!!)!!.sourceMessageId)
        assertTrue(DreamGather.gather(store.gatherInput(0L, cloud = true)).notes.any { it.id == merged })
        markNoDream(session)
        val g = DreamGather.gather(store.gatherInput(0L, cloud = true))
        assertFalse(g.notes.any { it.id == merged })
    }

    @Test fun a_merge_of_two_sources_inherits_both_through_derived_from() = runBlocking<Unit> {
        val (_, m1) = chat()
        val (s2, m2) = chat()
        val notes = db.noteDao()
        val a = notes.insert(NoteEntity(text = "fact", createdAt = 1, source = "pin", sourceMessageId = m1))
        val b = notes.insert(NoteEntity(text = "fact!", createdAt = 2, source = "pin", sourceMessageId = m2))
        val (r, merged) = merge(a, b)
        assertEquals(TidyUpResult.APPLIED, r)
        assertNull(notes.get(merged!!)!!.sourceMessageId)
        val note = store.gatherInput(0L, cloud = true).notes.single { it.id == merged }
        assertEquals(setOf(m1, m2), note.lineageSourceIds.toSet())
        markNoDream(s2)
        for (cloud in listOf(true, false)) {
            assertFalse(DreamGather.gather(store.gatherInput(0L, cloud)).notes.any { it.id == merged })
        }
    }

    @Test fun notes_whose_sources_differ_in_exclusion_are_never_merged() = runBlocking<Unit> {
        val (_, excludedMsg) = chat(noDream = true)
        val notes = db.noteDao()
        val a = notes.insert(NoteEntity(text = "same", createdAt = 1, source = "pin", sourceMessageId = excludedMsg))
        val b = notes.insert(NoteEntity(text = "same", createdAt = 2))
        val (r, _) = merge(a, b)
        assertEquals(TidyUpResult.PRIVACY_MISMATCH, r)
        assertNull(notes.get(a)!!.deletedAt)
        assertNull(notes.get(b)!!.deletedAt)
    }

    @Test fun close_interrupted_fails_open_runs_and_discards_their_tidy_ups() = runBlocking<Unit> {
        val runs = db.dreamRunDao()
        val open = store.startRun(10, "NIGHTLY", "GEMMA", true)
        val done = runs.insert(run(5).copy(endedAt = 6))
        val orphan = db.memoryProposalDao().insert(proposal(open, ProposalStatus.PENDING).copy(kind = ProposalKind.NOTE_MERGE))
        val emoji = db.memoryProposalDao().insert(proposal(open, ProposalStatus.PENDING))
        store.closeInterrupted(99)
        val r = runs.get(open)!!
        assertEquals(DreamOutcome.FAILED, r.outcome)
        assertEquals(DreamRunner.PROCESS_DIED, r.errorText)
        assertEquals(99L, r.endedAt)
        assertEquals(DreamOutcome.COMPLETED, runs.get(done)!!.outcome)
        assertEquals(ProposalStatus.DISCARDED, db.memoryProposalDao().get(orphan)!!.status)
        assertEquals(ProposalStatus.PENDING, db.memoryProposalDao().get(emoji)!!.status)
    }

    private companion object {
        const val DB_NAME = "dream-store-test.db"
        val REAL_DB_NAMES = setOf("lattice-edge.db", "lattice_ime.db")
    }
}
