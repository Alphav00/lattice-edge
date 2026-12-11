package dev.lattice.edge.dream

import dev.lattice.edge.engine.ChatEngine
import dev.lattice.edge.engine.TurnContext
import dev.lattice.edge.model.ChatEvent
import dev.lattice.edge.model.ChatMsg
import dev.lattice.edge.model.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** A proposal about to be stored in memory_proposals. */
data class ProposalRow(
    val runId: Long,
    val kind: String,
    val targetKey: String,
    val payloadJson: String,
    val evidenceJson: String,
    val identityHash: String,
    val status: String,
    val createdAt: Long,
)

/** One dream_runs row. */
data class DreamRunRecord(
    val startedAt: Long,
    val endedAt: Long,
    val trigger: String,
    val engine: String,
    val constraintsMet: Boolean,
    val promptTextSent: String,
    val rawOutputMasked: String,
    val inputCounts: String,
    val proposalsMade: Int,
    val discardedJson: String,
    val outcome: String,
    val errorText: String?,
)

/** The result of a tidy-up applied by the store. */
enum class TidyUpResult { APPLIED, NOTE_GONE, PRIVACY_MISMATCH }

/** What a dream run reads and writes; the app implements it over Room (RoomDreamStore). */
interface DreamStore {
    /** Journal retention: drops runs and decided proposals that started before [cutoffMillis]. */
    suspend fun purgeBefore(cutoffMillis: Long)

    suspend fun cutoffMessageId(): Long?

    /** Everything a pass could read, unfiltered, with [cutoff] and [cloud] set. */
    suspend fun gatherInput(cutoff: Long, cloud: Boolean): DreamGatherInput

    /** Emoji keys that already have a lexicon entry. */
    suspend fun knownEmoji(): Set<String>

    /** Note ids already offered as PROMOTE_TO_WIKI (any status). */
    suspend fun alreadyPromoted(): Set<Long>

    /** Earlier proposals with this kind and target, or this identity. */
    suspend fun pastProposals(kind: String, targetKey: String, identityHash: String): List<PastProposal>

    /** Inserts the run row first (so proposals can name it) and returns its id. */
    suspend fun startRun(startedAt: Long, trigger: String, engine: String, constraintsMet: Boolean): Long

    suspend fun insertProposal(p: ProposalRow): Long

    /**
     * Applies a MERGE or DROP at once (scratch tidy-up): drops become tombstones, a merge writes a new
     * note (source dream, derivedFrom both ids) and tombstones both. The proposal row keeps the old
     * texts for undo and becomes APPLIED. Never merges a private note with a public one.
     */
    suspend fun applyTidyUp(proposalId: Long, kind: String, noteIds: List<Long>, text: String, now: Long): TidyUpResult

    suspend fun finishRun(runId: Long, run: DreamRunRecord)

    /**
     * Marks runs left without an end (the process died) FAILED with [DreamRunner.PROCESS_DIED], and
     * discards PENDING tidy-up proposals of those runs, which were never applied.
     */
    suspend fun closeInterrupted(now: Long) {}
}

data class DreamRunReport(val runId: Long, val outcome: String, val proposals: Int, val refusal: String? = null)

/**
 * One dream run, start to journal (brief sections 4 and 5). The engine is picked before this is
 * called and never changes. Steps: retention purge, cutoff (null refuses), gather (cloud filter for
 * Open WebUI), deterministic candidates, packed passes of at most [PromptBudget.INPUT_TOKEN_CAP]
 * tokens, the model, the line parser, proposals and tidy-ups. The run row is written in a
 * NonCancellable finally, whatever happens.
 */
class DreamRunner(
    private val store: DreamStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run(
        engine: ChatEngine,
        cloud: Boolean,
        settings: DreamSettings,
        trigger: String,
        constraintsMet: Boolean,
        /** The wall-clock cap; null means [DreamSettings.maxMinutes]. */
        timeoutMillis: Long? = null,
        /** Why a cancel that was not a chat preemption happened (user, constraint lost, system); null if unknown. */
        cancelReason: () -> String? = { null },
        preempted: () -> Boolean = { false },
    ): DreamRunReport {
        val s = settings.clamped()
        val startedAt = clock()
        store.purgeBefore(startedAt - s.journalDays * DreamSchedule.DAY_MILLIS)
        // A run row left open by a process that died, and tidy-ups it never applied (review MINOR 1).
        store.closeInterrupted(startedAt)
        val runId = store.startRun(startedAt, trigger, engine.id.name, constraintsMet)

        val prompts = StringBuilder()
        val outputs = StringBuilder()
        val discards = LinkedHashMap<String, Int>()
        fun discard(reason: String, n: Int = 1) { discards[reason] = (discards[reason] ?: 0) + n }
        var inputCounts = "{}"
        var made = 0
        var outcome = DreamOutcome.FAILED
        var error: String? = null
        var mask: (String) -> String = { it }

        try {
            withTimeout(timeoutMillis ?: (s.maxMinutes * 60_000L)) {
                val cutoff = store.cutoffMessageId()
                if (cutoff == null) {
                    error = DreamRefusal.NO_CUTOFF.name
                    return@withTimeout
                }
                val input = store.gatherInput(cutoff, cloud)
                // One masker on every pass: on-device passes keep text that quotes a local-only value, so the
                // journal is masked whatever the engine (review MAJOR 2).
                mask = DreamGather.masker(DreamGather.cloudMaskValues(input))
                val g = DreamGather.gather(input)
                if (g.refusedReason != null) {
                    error = g.refusedReason
                    return@withTimeout
                }
                inputCounts = countsJson(g)

                val now = clock()
                val emoji = CandidateFinders.emojiMeaning(g, store.knownEmoji())
                val pairs = CandidateFinders.duplicateNotePairs(g)

                // PROMOTE is built in code, never from a model prompt.
                for (c in CandidateFinders.promotePinned(g, now, alreadyPromoted = store.alreadyPromoted())) {
                    if (made >= s.maxProposals) break
                    val p = ProposalLineParser.promote(c) ?: continue
                    if (record(runId, p, evidence(noteIds = listOf(c.note.id)), c.note.updatedAt ?: c.note.createdAt, now, ::discard)) made++
                }

                val items = ArrayList<PassItem>()
                for (e in emoji) items.add(PassItem.Emoji(e, emojiLine(e, g)))
                for (p in pairs) items.add(PassItem.PairItem(p, pairLine(p)))

                var passes = 0
                var pending: List<PassItem> = items
                while (pending.isNotEmpty() && passes < s.maxPasses && made < s.maxProposals) {
                    val packed = PromptBudget.pack(s.effectivePrompt, pending.mapIndexed { i, it -> PromptItem(i.toString(), it.line) })
                    if (packed.headerOverBudget || packed.includedIds.isEmpty()) { discard("prompt_over_budget"); break }
                    val inPass = packed.includedIds.map { pending[it.toInt()] }
                    pending = packed.droppedIds.map { pending[it.toInt()] }
                    passes++
                    prompts.append(if (prompts.isEmpty()) "" else "\n\n").append(packed.text)

                    val reply = ask(engine, packed.text)
                    outputs.append(if (outputs.isEmpty()) "" else "\n\n").append(reply)

                    val ids = PromptIds.forPairs(
                        inPass.filterIsInstance<PassItem.Emoji>().mapTo(HashSet()) { it.c.emoji },
                        inPass.filterIsInstance<PassItem.PairItem>().map { it.c },
                    )
                    val parsed = ProposalLineParser.parse(reply, ids, maxAccepted = s.maxProposals - made)
                    for ((reason, n) in parsed.discardCounts) discard(reason.name.lowercase(), n)
                    for (p in parsed.accepted) {
                        if (made >= s.maxProposals) { discard("over_proposal_cap"); continue }
                        val ok = when (p.kind) {
                            ProposalKind.EMOJI_MEANING -> {
                                val c = emoji.firstOrNull { it.emoji == p.targetKey }
                                if (c == null) { discard("unknown_target"); false } else record(runId, p, evidence(c.messageIds, c.reactionIds), c.latestEvidenceAt, now, ::discard)
                            }
                            else -> {
                                val pair = pairs.firstOrNull { p.noteIds.all { id -> id == it.older.id || id == it.newer.id } }
                                if (pair == null) { discard("unknown_target"); false } else tidyUp(runId, p, pair, now, ::discard)
                            }
                        }
                        if (ok) made++
                    }
                }
                if (pending.isNotEmpty()) discard("left_for_next_run", pending.size)
                outcome = DreamOutcome.COMPLETED
            }
        } catch (e: TimeoutCancellationException) {
            outcome = DreamOutcome.TIMED_OUT
        } catch (e: CancellationException) {
            outcome = if (preempted()) DreamOutcome.CANCELLED_BY_CHAT else DreamOutcome.CANCELLED
            error = cancelReason()
            throw e
        } catch (e: Exception) {
            outcome = DreamOutcome.FAILED
            error = (e.message ?: e.javaClass.simpleName).take(200)
        } finally {
            withContext(NonCancellable) {
                store.finishRun(
                    runId,
                    DreamRunRecord(
                        startedAt = startedAt,
                        endedAt = clock(),
                        trigger = trigger,
                        engine = engine.id.name,
                        constraintsMet = constraintsMet,
                        promptTextSent = mask(prompts.toString()),
                        rawOutputMasked = mask(outputs.toString()),
                        inputCounts = inputCounts,
                        proposalsMade = made,
                        discardedJson = mapJson(discards),
                        outcome = outcome,
                        errorText = error,
                    ),
                )
            }
        }
        return DreamRunReport(runId, outcome, made, error)
    }

    /**
     * Journals a run that never started (the gate or the lease refused), so Settings shows why. Outcome
     * REFUSED, [reason] the refusal name, no text.
     */
    suspend fun refuse(trigger: String, engine: String, reason: String): DreamRunReport {
        val at = clock()
        val runId = store.startRun(at, trigger, engine, constraintsMet = false)
        store.finishRun(
            runId,
            DreamRunRecord(at, clock(), trigger, engine, false, "", "", "{}", 0, "{}", DreamOutcome.REFUSED, reason),
        )
        return DreamRunReport(runId, DreamOutcome.REFUSED, 0, reason)
    }

    private sealed class PassItem(val line: String) {
        class Emoji(val c: EmojiCandidate, line: String) : PassItem(line)
        class PairItem(val c: NotePairCandidate, line: String) : PassItem(line)
    }

    private suspend fun ask(engine: ChatEngine, prompt: String): String {
        val sb = StringBuilder()
        engine.stream(listOf(ChatMsg(Role.USER, prompt)), emptyList(), TurnContext(conversationId = CONVERSATION_ID, maxTokens = REPLY_TOKENS))
            .collect { ev ->
                when (ev) {
                    is ChatEvent.Token -> sb.append(ev.text)
                    is ChatEvent.Error -> throw IllegalStateException("engine: " + ev.message.take(120))
                    else -> Unit
                }
            }
        return sb.toString()
    }

    /** Stores a PENDING proposal unless the rejection rule blocks it. True when stored. */
    private suspend fun record(
        runId: Long, p: ParsedProposal, evidenceJson: String, latestEvidenceAt: Long?, now: Long,
        discard: (String, Int) -> Unit,
    ): Boolean {
        if (blocked(p, latestEvidenceAt, now, discard)) return false
        store.insertProposal(
            ProposalRow(runId, p.kind, p.targetKey, payload(p.payload), evidenceJson, p.identityHash, ProposalStatus.PENDING, now),
        )
        return true
    }

    private suspend fun tidyUp(runId: Long, p: ParsedProposal, pair: NotePairCandidate, now: Long, discard: (String, Int) -> Unit): Boolean {
        if (blocked(p, pair.latestEvidenceAt, now, discard)) return false
        val id = store.insertProposal(
            ProposalRow(runId, p.kind, p.targetKey, payload(p.payload), evidence(noteIds = p.noteIds), p.identityHash, ProposalStatus.PENDING, now),
        )
        return when (val r = store.applyTidyUp(id, p.kind, p.noteIds, p.payload, now)) {
            TidyUpResult.APPLIED -> true
            else -> { discard("tidy_up_" + r.name.lowercase(), 1); false }
        }
    }

    private suspend fun blocked(p: ParsedProposal, latestEvidenceAt: Long?, now: Long, discard: (String, Int) -> Unit): Boolean {
        // An undone tidy-up counts as rejected: the same idea is not applied again without new evidence.
        val past = store.pastProposals(p.kind, p.targetKey, p.identityHash)
            .map { if (it.status == ProposalStatus.UNDONE) it.copy(status = ProposalStatus.REJECTED) else it }
        val reason = RejectionRule.check(NewProposal(p.kind, p.targetKey, p.identityHash), past, latestEvidenceAt, now) ?: return false
        discard("blocked_" + reason.name.lowercase(), 1)
        return true
    }

    companion object {
        /** Reserved: a chat conversation id is "chat:<id>", so a dream never reuses a chat's conversation. */
        const val CONVERSATION_ID = "dream"
        const val REPLY_TOKENS = 512
        const val PROCESS_DIED = "process_died"
        private const val SNIPPET_CHARS = 120

        fun emojiLine(e: EmojiCandidate, g: DreamGatherResult): String {
            val byId = g.messages.associateBy { it.id }
            val snippets = e.messageIds.mapNotNull { byId[it]?.text }.take(2).joinToString(" / ") { PromptBudget.oneLine(it, SNIPPET_CHARS) }
            return "EMOJI ${e.emoji} used ${e.reactionCount} times on ${e.replyCount} replies, such as: $snippets"
        }

        fun pairLine(p: NotePairCandidate): String =
            "PAIR ${p.older.id},${p.newer.id} | ${p.older.id}: ${PromptBudget.oneLine(p.older.text, 180)} | ${p.newer.id}: ${PromptBudget.oneLine(p.newer.text, 180)}"

        fun payload(text: String): String = buildJsonObject { put("text", text) }.toString()

        fun evidence(messageIds: List<Long> = emptyList(), reactionIds: List<Long> = emptyList(), noteIds: List<Long> = emptyList()): String =
            buildJsonObject {
                putJsonArray("messageIds") { messageIds.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("reactionIds") { reactionIds.forEach { add(JsonPrimitive(it)) } }
                putJsonArray("noteIds") { noteIds.forEach { add(JsonPrimitive(it)) } }
            }.toString()

        fun countsJson(g: DreamGatherResult): String = buildJsonObject {
            put("messages", g.messages.size)
            put("reactions", g.reactions.size)
            put("notes", g.notes.size)
            put("records", g.records.size)
            put("wikiPages", g.wikiPages.size)
            put("excluded", JsonObject(g.excluded.mapValues { JsonPrimitive(it.value) }))
        }.toString()

        fun mapJson(m: Map<String, Int>): String = JsonObject(m.mapValues { JsonPrimitive(it.value) }).toString()
    }
}
