package dev.lattice.edge.chat

import android.database.sqlite.SQLiteConstraintException
import dev.lattice.edge.data.EmojiCount
import dev.lattice.edge.data.MessageEntity
import dev.lattice.edge.data.MessageReactionDao
import dev.lattice.edge.data.MessageReactionEntity
import dev.lattice.edge.data.SettingsRepository
import dev.lattice.edge.data.memory.MemoryStoreRepository
import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.EmojiLexicon
import dev.lattice.edge.memory.LexiconEntry
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryCreateRequest
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemoryResult
import dev.lattice.edge.memory.MemorySourceType
import dev.lattice.edge.memory.MemoryUpdateRequest
import dev.lattice.edge.memory.ReactionContextMode
import dev.lattice.edge.memory.ReactionEffect
import dev.lattice.edge.memory.ReactionTurn
import dev.lattice.edge.model.Role
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicInteger

/**
 * Emoji reactions on chat replies and the emoji lexicon (phase 1). Reactions live in Room
 * (message_reactions); lexicon entries are Memory Store records in [EmojiLexicon.NAMESPACE], so they
 * pass the same gates, show in Memory, back up and restore with it, and honour `local-only`. Skips of
 * the first-use sheet are counted in settings, not in the Memory Store. The Debug panel gets counts
 * and outcomes only, never an emoji meaning (#61).
 */
class ChatReactions(
    private val dao: MessageReactionDao,
    private val memory: MemoryStoreRepository,
    private val settings: SettingsRepository,
    private val debugLog: DebugLog? = null,
) {
    private val seeding = Mutex()

    /** What a tap on an emoji did. */
    sealed interface Toggle {
        /** Added. [entry] is the lexicon entry, if any; [ask] says the first-use sheet should open. */
        data class Added(val key: String, val entry: LexiconEntry?, val ask: Boolean) : Toggle
        data object Removed : Toggle
        /** Not an emoji, or the message is gone; nothing stored. */
        data object Refused : Toggle
    }

    /** Reactions in [session] by message id, oldest first. */
    fun observeSession(session: Long): Flow<Map<Long, List<String>>> =
        dao.observeSession(session).map { rows -> rows.groupBy({ it.messageId }, { it.emoji }) }

    /** Active lexicon entries. */
    fun observeLexicon(): Flow<List<LexiconEntry>> =
        memory.observeActive().map { records -> records.mapNotNull(EmojiLexicon::entryOf) }

    /** Uses per normalised emoji, across every chat. */
    fun observeUseCounts(): Flow<Map<String, Int>> = dao.observeCounts().map { byKey(it) }

    suspend fun useCounts(): Map<String, Int> = byKey(dao.counts())

    suspend fun lexicon(): List<LexiconEntry> = memory.list(EmojiLexicon.NAMESPACE).mapNotNull(EmojiLexicon::entryOf)

    suspend fun entryFor(key: String): LexiconEntry? = lexicon().firstOrNull { it.emoji == key }

    /** Adds [raw] to [messageId], or removes it when the message already has it (any variation selector). */
    suspend fun toggle(messageId: Long, raw: String): Toggle {
        if (!EmojiKey.looksLikeEmoji(raw)) return Toggle.Refused
        val key = EmojiKey.normalize(raw)
        val existing = dao.forMessage(messageId).firstOrNull { EmojiKey.normalize(it.emoji) == key }
        if (existing != null) {
            dao.delete(existing.id)
            debugLog?.add("reaction", detail = "removed")
            return Toggle.Removed
        }
        try {
            dao.insert(MessageReactionEntity(messageId = messageId, emoji = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)))
        } catch (_: SQLiteConstraintException) {
            // INSERT OR IGNORE does not ignore a foreign-key failure: the reply was deleted (its chat
            // cleared) between the tap and the insert. Nothing to react to; no crash.
            debugLog?.add("reaction", detail = "refused: message gone")
            return Toggle.Refused
        }
        // A tap can only come from an open react row; this closes the race with the seeding that opening it started.
        seedDefaultsOnce()
        val entry = entryFor(key)
        val asks = settings.reactionAsks()[key] ?: 0
        val ask = EmojiLexicon.shouldAsk(entry != null, asks)
        debugLog?.add("reaction", detail = "added; lexicon ${if (entry != null) "hit" else "miss"}; asks $asks")
        return Toggle.Added(key, entry, ask)
    }

    /**
     * Writes the five default entries the first time Chi opens the react row (explicit_user_input,
     * source_ref [EmojiLexicon.SOURCE_REF_DEFAULT]). Runs once: a default Chi deletes stays deleted.
     * An emoji that already has an entry is left alone.
     */
    suspend fun seedDefaultsOnce() {
        seeding.withLock { seedLocked() }
    }

    private suspend fun seedLocked() {
        if (settings.reactionDefaultsSeeded()) return
        val have = lexicon().map { it.emoji }.toSet()
        var written = 0
        var failed = 0
        for (d in EmojiLexicon.DEFAULTS) {
            val key = EmojiKey.normalize(d.emoji)
            if (key in have) continue
            val res = memory.create(
                MemoryCreateRequest(
                    namespace = EmojiLexicon.NAMESPACE,
                    key = key,
                    value = EmojiLexicon.value(d.meaning, d.effect, asked = 0),
                    sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                    sourceRef = EmojiLexicon.SOURCE_REF_DEFAULT,
                    actorRole = ACTOR,
                ),
            )
            if (res is MemoryResult.Success) written++ else failed++
        }
        if (failed == 0) settings.setReactionDefaultsSeeded()
        debugLog?.add("reaction", detail = "defaults seeded $written, failed $failed")
    }

    /** Saves Chi's meaning for [key] (new entry, or an update of the existing one) and forgets its skips. */
    suspend fun saveMeaning(key: String, meaning: String, effect: ReactionEffect, localOnly: Boolean = false): MemoryResult<MemoryRecord> {
        val existing = entryFor(key)
        val res = if (existing != null) {
            update(existing, meaning, effect, localOnly)
        } else {
            val asks = settings.reactionAsks()[key] ?: 0
            memory.create(
                MemoryCreateRequest(
                    namespace = EmojiLexicon.NAMESPACE,
                    key = key,
                    value = EmojiLexicon.value(meaning, effect, asked = asks + 1),
                    tags = if (localOnly) listOf(MemoryContext.TAG_LOCAL_ONLY) else emptyList(),
                    sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                    sourceRef = EmojiLexicon.SOURCE_REF_USER,
                    actorRole = ACTOR,
                ),
            )
        }
        if (res is MemoryResult.Success) settings.clearReactionAsk(key)
        debugLog?.add("reaction", detail = "meaning ${if (existing != null) "updated" else "saved"}: ${if (res is MemoryResult.Success) "ok" else "rejected"}")
        return res
    }

    /** Edits an entry from the lexicon screen; other tags are kept, `local-only` follows [localOnly]. */
    suspend fun update(entry: LexiconEntry, meaning: String, effect: ReactionEffect, localOnly: Boolean): MemoryResult<MemoryRecord> {
        val tags = entry.record.tags.filter { MemoryContext.normTag(it) != MemoryContext.TAG_LOCAL_ONLY } +
            (if (localOnly) listOf(MemoryContext.TAG_LOCAL_ONLY) else emptyList())
        return memory.update(
            MemoryUpdateRequest(
                recordId = entry.record.recordId,
                expectedVersion = entry.record.version,
                value = EmojiLexicon.value(meaning, effect, entry.asked),
                tags = tags,
                ttlSeconds = entry.record.ttlSeconds,
                sourceType = MemorySourceType.EXPLICIT_USER_INPUT,
                sourceRef = EmojiLexicon.SOURCE_REF_USER,
                actorRole = ACTOR,
            ),
        )
    }

    /** Moves the entry to Memory > Deleted (it can be restored there). Reactions that used it stay. */
    suspend fun delete(entry: LexiconEntry): MemoryResult<MemoryRecord> =
        memory.softDelete(entry.record.recordId, entry.record.version, ACTOR)

    /** Chi skipped the first-use sheet for [key]; after [EmojiLexicon.MAX_ASKS] skips it is not asked again. */
    suspend fun skip(key: String) = settings.bumpReactionAsk(key)

    /**
     * What the next turn says about reactions, from Settings > "Tell the model about reactions":
     * null when Off; the lexicon; and with the default mode, the reactions on the newest assistant row.
     */
    suspend fun turnContext(): ReactionTurn? {
        val s = settings.snapshot()
        return when (s.reactionContext) {
            ReactionContextMode.OFF -> null
            ReactionContextMode.LEXICON -> ReactionTurn(lexicon = true, useCounts = useCounts())
            ReactionContextMode.LEXICON_AND_LAST -> ReactionTurn(
                lexicon = true,
                lastReaction = if (s.currentSessionId > 0) dao.onLastAssistant(s.currentSessionId) else emptyList(),
                useCounts = useCounts(),
            )
        }
    }

    private fun byKey(counts: List<EmojiCount>): Map<String, Int> =
        counts.groupBy({ EmojiKey.normalize(it.emoji) }, { it.uses }).mapValues { (_, v) -> v.sum() }

    private companion object {
        const val ACTOR = "user"
    }
}

/**
 * The user turn a Retry reaction re-sends: the newest user message before [assistantId] in
 * [messages] (one session, oldest first). Null when there is none or it is blank. Retry is only
 * offered on the newest reply, so this is the last user turn.
 */
fun userTurnBefore(messages: List<MessageEntity>, assistantId: Long): String? {
    val at = messages.indexOfFirst { it.id == assistantId }
    if (at <= 0) return null
    return messages.subList(0, at).lastOrNull { it.role == Role.USER.name }?.content?.takeIf { it.isNotBlank() }
}

/** Why Retry and Explain are not offered on [messageId], or null when they are: newest assistant reply, nothing streaming. */
fun retryBlockReason(newestAssistantId: Long?, messageId: Long, streaming: Boolean): String? = when {
    streaming -> RetryGate.WAIT
    newestAssistantId != messageId -> RetryGate.NEWEST_ONLY
    else -> null
}

/** The id of the newest assistant row in [messages] (one session, oldest first), or null. */
fun newestAssistantId(messages: List<MessageEntity>): Long? = messages.lastOrNull { it.role == Role.ASSISTANT.name }?.id

/**
 * Guards the Retry and Explain effects against a double send. Every turn Chat starts (Send and Retry) holds the gate
 * while it runs ([beginSend] / [tryRetry], then [end]). A Retry is taken only when no such turn is in
 * flight and no reply streams, and only for the newest assistant reply; otherwise it is dropped with a
 * short reason. A Send is never dropped (it is what Chi typed); one tapped while a Retry is starting
 * waits for it on ChatRepository's lock, so the two run one after the other, never together.
 */
class RetryGate {
    private val inFlight = AtomicInteger(0)

    sealed interface Decision {
        /** Re-send [text]; call [end] when that send returns. */
        data class Go(val text: String) : Decision
        data class Blocked(val reason: String) : Decision
    }

    fun beginSend() {
        inFlight.incrementAndGet()
    }

    fun end() {
        inFlight.updateAndGet { if (it > 0) it - 1 else 0 }
    }

    /**
     * Takes the gate for an Explain on [messageId]: the same rules as Retry (newest reply only, nothing
     * streaming or starting). [Decision.Go] carries [EXPLAIN_PROMPT], sent as a new user turn.
     */
    fun tryExplain(messages: List<MessageEntity>, messageId: Long, streaming: Boolean): Decision {
        retryBlockReason(newestAssistantId(messages), messageId, streaming)?.let { return Decision.Blocked(it) }
        if (!inFlight.compareAndSet(0, 1)) return Decision.Blocked(WAIT)
        return Decision.Go(EXPLAIN_PROMPT)
    }

    /** Takes the gate for a Retry of [messageId] in [messages], or says why not. */
    fun tryRetry(messages: List<MessageEntity>, messageId: Long, streaming: Boolean): Decision {
        retryBlockReason(newestAssistantId(messages), messageId, streaming)?.let { return Decision.Blocked(it) }
        val text = userTurnBefore(messages, messageId) ?: return Decision.Blocked(NO_TURN)
        if (!inFlight.compareAndSet(0, 1)) return Decision.Blocked(WAIT)
        return Decision.Go(text)
    }

    companion object {
        const val WAIT = "Retry and Explain wait until the reply finishes."
        const val NEWEST_ONLY = "Retry and Explain work on the newest reply only."
        const val NO_TURN = "Nothing to retry."

        /** What the Explain effect sends. */
        const val EXPLAIN_PROMPT = "Explain your last answer."
    }
}

/** Emoji whose effect starts a new turn (Retry, Explain): the react row disables them where [RetryGate] would refuse. */
fun gatedEffectKeys(lexicon: List<LexiconEntry>): Set<String> =
    lexicon.filter { it.effect == ReactionEffect.RETRY || it.effect == ReactionEffect.EXPLAIN }.map { it.emoji }.toSet()
