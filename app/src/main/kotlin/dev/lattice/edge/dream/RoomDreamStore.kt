package dev.lattice.edge.dream

import androidx.room.withTransaction
import dev.lattice.edge.data.AppDatabase
import dev.lattice.edge.data.DreamRunEntity
import dev.lattice.edge.data.MemoryProposalEntity
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.MessageReactionEntity
import dev.lattice.edge.data.NoteEntity
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.model.Role
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** Note source of a note a dream merge wrote. */
const val DREAM_NOTE_SOURCE = "dream"

/** Room rows to the dream gather's plain types. Reactions are kept only on assistant replies (PR 236 MINOR 6). */
object DreamRowMapper {
    fun message(m: MessageEntity): DreamMessage = DreamMessage(
        id = m.id, sessionId = m.sessionId, role = m.role, text = m.content, createdAt = m.createdAt,
        isPrivate = m.isPrivate, routeReason = m.routeReason, isError = m.isError,
        reasoning = m.reasoning, toolCallsJson = m.toolCallsJson,
    )

    fun note(n: NoteEntity): DreamNote = DreamNote(
        id = n.id, text = n.text, source = n.source, isPrivate = n.isPrivate, createdAt = n.createdAt,
        updatedAt = n.updatedAt, deletedAt = n.deletedAt, sourceMessageId = n.sourceMessageId,
    )

    fun source(m: MessageEntity): SourceFlags = SourceFlags(m.isPrivate, m.routeReason, m.sessionId, m.createdAt)

    /** Reactions whose message is an ASSISTANT row in [messages]; the others are left out. */
    fun reactions(rs: List<MessageReactionEntity>, messages: List<MessageEntity>): List<DreamReaction> {
        val assistant = messages.filter { it.role == Role.ASSISTANT.name }.mapTo(HashSet()) { it.id }
        return rs.filter { it.messageId in assistant }.map { DreamReaction(it.id, it.messageId, it.emoji, it.createdAt) }
    }
}

/** [DreamStore] over Room. [records] lists the active Memory Store records (MemoryStoreRepository.list). */
class RoomDreamStore(
    private val db: AppDatabase,
    private val records: suspend () -> List<MemoryRecord>,
    private val cutoff: suspend () -> Long?,
    private val messageLimit: Int = MESSAGE_LIMIT,
) : DreamStore {
    private val proposals get() = db.memoryProposalDao()
    private val runs get() = db.dreamRunDao()
    private val notes get() = db.noteDao()

    override suspend fun purgeBefore(cutoffMillis: Long) = runs.purgeBefore(cutoffMillis)

    override suspend fun cutoffMessageId(): Long? = cutoff()

    override suspend fun gatherInput(cutoff: Long, cloud: Boolean): DreamGatherInput {
        val msgs = db.messageDao().afterId(cutoff, messageLimit)
        val reactions = DreamRowMapper.reactions(db.messageReactionDao().onAssistantAfter(cutoff), msgs)
        val allNotes = notes.all()
        val sourceIds = allNotes.mapNotNull { it.sourceMessageId }.distinct()
        val sources = sourceIds.chunked(500).flatMap { db.messageDao().byIds(it) }.associate { it.id to DreamRowMapper.source(it) }
        val (recs, pages) = DreamRecordMapper.split(records(), Instant.now())
        return DreamGatherInput(
            messages = msgs.map(DreamRowMapper::message),
            reactions = reactions,
            notes = allNotes.map(DreamRowMapper::note),
            records = recs,
            wikiPages = pages,
            noDreamSessionIds = db.sessionDao().noDreamIds().toSet(),
            cutoffMessageId = cutoff,
            cloud = cloud,
            sourceMessages = sources,
        )
    }

    override suspend fun knownEmoji(): Set<String> =
        records().filter { it.namespace == EmojiLexicon.NAMESPACE }.mapTo(HashSet()) { it.key }

    override suspend fun alreadyPromoted(): Set<Long> =
        proposals.promotedTargets().mapNotNullTo(HashSet()) { it.trim().toLongOrNull() }

    override suspend fun pastProposals(kind: String, targetKey: String, identityHash: String): List<PastProposal> =
        (proposals.forTarget(kind, targetKey) + proposals.forIdentity(identityHash)).distinctBy { it.id }
            .map { PastProposal(it.kind, it.targetKey, it.identityHash, it.status, it.decidedAt) }

    override suspend fun startRun(startedAt: Long, trigger: String, engine: String, constraintsMet: Boolean): Long =
        runs.insert(
            DreamRunEntity(
                startedAt = startedAt, triggerKind = trigger, engine = engine, constraintsMet = constraintsMet,
                promptTextSent = "", rawOutputMasked = "", inputCounts = "{}", proposalsMade = 0,
                discardedJson = "{}", outcome = DreamOutcome.FAILED, errorText = "running",
            ),
        )

    override suspend fun insertProposal(p: ProposalRow): Long = proposals.insert(
        MemoryProposalEntity(
            runId = p.runId, kind = p.kind, targetKey = p.targetKey, payloadJson = p.payloadJson,
            evidenceJson = p.evidenceJson, identityHash = p.identityHash, status = p.status, createdAt = p.createdAt,
        ),
    )

    override suspend fun applyTidyUp(proposalId: Long, kind: String, noteIds: List<Long>, text: String, now: Long): TidyUpResult =
        db.withTransaction {
            val rows = noteIds.map { notes.get(it) }
            if (rows.any { it == null || it.deletedAt != null }) {
                proposals.decide(proposalId, ProposalStatus.DISCARDED, now, null)
                return@withTransaction TidyUpResult.NOTE_GONE
            }
            val live = rows.filterNotNull()
            if (live.map { it.isPrivate }.distinct().size > 1) {
                proposals.decide(proposalId, ProposalStatus.DISCARDED, now, null)
                return@withTransaction TidyUpResult.PRIVACY_MISMATCH
            }
            // The old texts stay on the proposal row, so undo needs nothing else.
            val payload = buildJsonObject {
                put("text", text)
                put("old", JsonArray(live.map { n -> buildJsonObject { put("id", n.id); put("text", n.text) } }))
            }.toString()
            proposals.setPayload(proposalId, payload)
            val applied = if (kind == ProposalKind.NOTE_MERGE) {
                val merged = notes.insert(
                    NoteEntity(
                        text = text, createdAt = now, source = DREAM_NOTE_SOURCE, isPrivate = live.first().isPrivate,
                        derivedFrom = JsonArray(live.map { JsonPrimitive(it.id) }).toString(),
                    ),
                )
                live.forEach { notes.softDelete(it.id, now) }
                "note:$merged"
            } else {
                notes.softDelete(live.single().id, now)
                "note:" + live.single().id
            }
            proposals.decide(proposalId, ProposalStatus.APPLIED, now, applied)
            TidyUpResult.APPLIED
        }

    /**
     * Undoes an applied tidy-up (the one-tap undo of slice 3c): restores the tombstoned notes, tombstones
     * the merged note and marks the proposal UNDONE. False when it was not an applied tidy-up.
     */
    suspend fun undoTidyUp(proposalId: Long, now: Long): Boolean = db.withTransaction {
        val p = proposals.get(proposalId) ?: return@withTransaction false
        if (p.status != ProposalStatus.APPLIED || (p.kind != ProposalKind.NOTE_MERGE && p.kind != ProposalKind.NOTE_DROP)) {
            return@withTransaction false
        }
        val ids = p.targetKey.split(',').mapNotNull { it.trim().toLongOrNull() }
        ids.forEach { notes.restore(it) }
        if (p.kind == ProposalKind.NOTE_MERGE) {
            p.appliedRecordId?.removePrefix("note:")?.toLongOrNull()?.let { notes.softDelete(it, now) }
        }
        proposals.decide(proposalId, ProposalStatus.UNDONE, now, p.appliedRecordId)
        true
    }

    override suspend fun finishRun(runId: Long, run: DreamRunRecord) {
        runs.update(
            DreamRunEntity(
                id = runId, startedAt = run.startedAt, endedAt = run.endedAt, triggerKind = run.trigger, engine = run.engine,
                constraintsMet = run.constraintsMet, promptTextSent = run.promptTextSent, rawOutputMasked = run.rawOutputMasked,
                inputCounts = run.inputCounts, proposalsMade = run.proposalsMade, discardedJson = run.discardedJson,
                outcome = run.outcome, errorText = run.errorText,
            ),
        )
    }

    companion object {
        const val MESSAGE_LIMIT = 2_000
    }
}
