package dev.lattice.edge.dream

import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryWiki
import dev.lattice.edge.screen.LocalOnlyRows
import java.text.Normalizer
import java.util.Locale

/** One chat row as the dream gather sees it (plain data; the caller maps Room rows into it). */
data class DreamMessage(
    val id: Long,
    val sessionId: Long,
    val role: String,
    val text: String,
    val createdAt: Long,
    /** The row was written in Private mode (messages.private, v7). */
    val isPrivate: Boolean,
    val routeReason: String? = null,
    val isError: Boolean = false,
    /** The model's reasoning text. Never checked by masking, so a cloud gather drops it (null on every kept message). */
    val reasoning: String? = null,
    /** Tool calls and results as JSON. Never checked by masking, so a cloud gather drops it (null on every kept message). */
    val toolCallsJson: String? = null,
)

data class DreamReaction(val id: Long, val messageId: Long, val emoji: String, val createdAt: Long)

data class DreamNote(
    val id: Long,
    val text: String,
    /** A NoteSource wire value: tool, pin or user. */
    val source: String,
    val isPrivate: Boolean,
    val createdAt: Long,
    val updatedAt: Long? = null,
    val deletedAt: Long? = null,
    val sourceMessageId: Long? = null,
    /**
     * Source message ids inherited through a dream merge (notes.derivedFrom, resolved recursively by the
     * caller). Every rule that checks [sourceMessageId] checks each of these too, so a merged note is
     * excluded when any parent's source would be.
     */
    val lineageSourceIds: List<Long> = emptyList(),
)

/**
 * The flags of the chat row a note was pinned from ([DreamNote.sourceMessageId]). The caller loads one
 * for every source id the notes name, also when that row is outside the gather window.
 */
data class SourceFlags(
    val isPrivate: Boolean,
    val routeReason: String? = null,
    val sessionId: Long,
    val createdAt: Long,
)

/** A Memory Store record reduced to what a dream pass may read. [expired] is decided by the caller (updated_at plus ttl). */
data class DreamRecord(
    val recordId: String,
    val namespace: String,
    val key: String,
    val text: String,
    val tags: List<String> = emptyList(),
    val active: Boolean = true,
    val expired: Boolean = false,
    /** Verification status is VERIFIED (MemoryContext keeps only these). Unverified records never enter a pass. */
    val verified: Boolean = false,
)

/** A wiki page reduced to what a dream pass may read. A page tagged local-only never reaches a cloud pass, title included. */
data class DreamWikiPage(
    val slug: String,
    val title: String,
    val body: String,
    val tags: List<String> = emptyList(),
    val active: Boolean = true,
    val expired: Boolean = false,
    /** Verification status is VERIFIED (MemoryContext keeps only these). Unverified pages never enter a pass. */
    val verified: Boolean = false,
)

/** Everything a pass could read before filtering, and the rules that filter it. */
data class DreamGatherInput(
    val messages: List<DreamMessage>,
    val reactions: List<DreamReaction>,
    val notes: List<DreamNote>,
    val records: List<DreamRecord>,
    val wikiPages: List<DreamWikiPage>,
    /** Sessions with sessions.noDream = 1. */
    val noDreamSessionIds: Set<Long> = emptySet(),
    /**
     * The dream cutoff watermark: every message whose id is at or below it is left out, and so is every
     * note pinned from such a message. History from before v7 has no private flag (Chi's decision). The
     * app stores it once, at the first start after the v7 upgrade, as the largest message id at that
     * moment (SettingsRepository.ensureDreamCutoff). An id, not a time, so a clock change cannot move rows.
     * Null (not yet stored, or the write failed) means the gather refuses to run: it returns an empty
     * result with [DreamGatherResult.refusedReason] set. Null is never treated as 0.
     */
    val cutoffMessageId: Long?,
    /** True for a pass whose text would leave the phone. Every dream runs on the phone now, so callers pass false. */
    val cloud: Boolean,
    /**
     * Extra values to mask, for example MemoryContextBlocks.localOnlyValues. Optional: on a cloud pass
     * the gather also builds the masking set itself from [records], [wikiPages] and [notes] (see
     * [DreamGather.cloudMaskValues]). Any text that contains a value is dropped whole.
     */
    val localOnlyValues: List<String> = emptyList(),
    /** Rows marked on-device only ([LocalOnlyRows]) stay out unless this is true and the pass is on-device. */
    val allowOnDeviceOnlyRows: Boolean = false,
    /** Private notes stay out unless this is true and the pass is on-device. */
    val allowPrivateNotesOnDevice: Boolean = false,
    /** Message id to flags, for every [DreamNote.sourceMessageId] the notes name. */
    val sourceMessages: Map<Long, SourceFlags> = emptyMap(),
)

/** What a pass may use, and how many items each rule removed (counts only, for the journal). */
data class DreamGatherResult(
    val messages: List<DreamMessage>,
    val reactions: List<DreamReaction>,
    val notes: List<DreamNote>,
    val records: List<DreamRecord>,
    val wikiPages: List<DreamWikiPage>,
    /** Reason to number of items dropped for it. An item is counted under the first rule that dropped it. */
    val excluded: Map<String, Int>,
    /** Set when the gather refused to run (for example [DreamGather.REFUSED_NO_CUTOFF]); every list is then empty. */
    val refusedReason: String? = null,
)

/**
 * The privacy filter of a dream pass: the one place that decides which stored text may enter a prompt
 * or the journal. Pure; every rule runs before any text is built.
 *
 * Messages are dropped when: at or below the cutoff id, in a no-dream session, written in Private
 * mode, an error row, marked on-device only (unless allowed and on-device), or (cloud) holding a
 * local-only value; on a cloud pass a kept message loses its reasoning and tool-call text. Reactions survive only on a kept message. Notes are dropped when deleted, private
 * (unless allowed and on-device), pinned from a message that would be dropped (cutoff, no-dream,
 * private, on-device only; on cloud also when that message is unknown) or (cloud) holding a local-only value.
 *
 * Masking on a cloud pass: text is compared after [norm] (NFKC, lower case, bidi and zero-width
 * characters removed, every run of spaces and line separators one space). A value of at least
 * [MemoryContext.REDACT_MIN_CHARS] characters drops text that contains it; a shorter one drops text
 * that contains it as a whole word. Records and wiki pages are
 * dropped when inactive, unverified, expired, tagged no-ai, tagged local-only (cloud only) or (cloud) holding a
 * local-only value.
 */
object DreamGather {
    const val EX_BEFORE_CUTOFF = "before_v7_cutoff"
    const val EX_NO_DREAM_SESSION = "session_no_dream"
    const val EX_PRIVATE = "private"
    const val EX_ERROR_ROW = "error_row"
    const val EX_ON_DEVICE_ONLY = "on_device_only"
    const val EX_LOCAL_ONLY_VALUE = "local_only_value"
    const val EX_REACTION_ON_DROPPED = "reaction_on_dropped_message"
    const val EX_DELETED = "deleted"
    const val EX_INACTIVE = "inactive"
    const val EX_EXPIRED = "expired"
    const val EX_NO_AI = "no_ai"
    const val EX_LOCAL_ONLY_TAG = "local_only"
    const val EX_SOURCE_EXCLUDED = "source_message_excluded"
    const val EX_SOURCE_MISSING = "source_message_missing"
    const val EX_UNVERIFIED = "unverified"
    const val REFUSED_NO_CUTOFF = "no_dream_cutoff"

    private val INVISIBLE = Regex("[\\u061C\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFEFF]")
    private val SPACES = Regex("[\\p{Z}\\s\\u0085]+")
    private const val WORD = "[\\p{L}\\p{N}]"

    /** NFKC with bidi and zero-width marks removed; case and line breaks are kept (the journal form). */
    fun normKeepCase(text: String): String = INVISIBLE.replace(Normalizer.normalize(text, Normalizer.Form.NFKC), "")

    /**
     * The one masker for journal text, on cloud and on-device passes: [values] are [norm]ed and applied
     * longest first, case-insensitive, to [normKeepCase] of the text; a space in a value matches any run of
     * whitespace. A value shorter than [MemoryContext.REDACT_MIN_CHARS] is masked only as a whole word.
     */
    fun masker(values: Collection<String>): (String) -> String {
        val patterns = values.map { norm(it) }.filter { it.isNotEmpty() }.distinct()
            .sortedWith(compareByDescending<String> { it.length }.thenBy { it })
            .map { v ->
                val body = v.split(' ').joinToString("[\\p{Z}\\s\\u0085]+") { java.util.regex.Pattern.quote(it) }
                val re = if (v.length < MemoryContext.REDACT_MIN_CHARS) "(?<!$WORD)$body(?!$WORD)" else body
                java.util.regex.Pattern.compile(re, java.util.regex.Pattern.CASE_INSENSITIVE or java.util.regex.Pattern.UNICODE_CASE)
            }
        if (patterns.isEmpty()) return { it }
        return { text -> patterns.fold(normKeepCase(text)) { acc, p -> p.matcher(acc).replaceAll(MASK) } }
    }

    const val MASK = "[masked]"

    /** Text as masking compares it: NFKC, bidi and zero-width marks removed, lower case, spaces collapsed, trimmed. */
    fun norm(text: String): String =
        SPACES.replace(INVISIBLE.replace(Normalizer.normalize(text, Normalizer.Form.NFKC), "").lowercase(Locale.ROOT), " ").trim()

    /**
     * The masking set of a cloud pass, built from what the input holds: [DreamGatherInput.localOnlyValues];
     * the key and value of every record tagged local-only (any namespace, active or not); the title,
     * body and excerpt of every local-only wiki page; [MemoryContext.privateNoteValues] of every private
     * note, deleted ones included; the same values of every Private-mode message in the input. Values are normalised; empty ones are left out.
     */
    fun cloudMaskValues(input: DreamGatherInput): Set<String> {
        val raw = ArrayList<String>(input.localOnlyValues)
        for (r in input.records) if (isLocalOnly(r.tags)) { raw.add(r.key); raw.add(r.text) }
        for (p in input.wikiPages) if (isLocalOnly(p.tags)) {
            raw.add(p.title); raw.add(p.body); raw.add(MemoryWiki.excerpt(p.body).removeSuffix("…"))
        }
        raw.addAll(MemoryContext.privateNoteValues(input.notes.filter { it.isPrivate }.map { it.text }))
        // Private-mode replies and prompts: public text that quotes one is dropped too (audit MINOR 4 of PR 236).
        raw.addAll(MemoryContext.privateNoteValues(input.messages.filter { it.isPrivate }.map { it.text }))
        return raw.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
    }

    private fun isLocalOnly(tags: List<String>): Boolean = tags.any { MemoryContext.normTag(it) == MemoryContext.TAG_LOCAL_ONLY }

    fun gather(input: DreamGatherInput): DreamGatherResult {
        val cutoff = input.cutoffMessageId
            ?: return DreamGatherResult(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), REFUSED_NO_CUTOFF)
        val excluded = LinkedHashMap<String, Int>()
        fun drop(reason: String) { excluded[reason] = (excluded[reason] ?: 0) + 1 }

        val secrets = if (input.cloud) cloudMaskValues(input) else emptySet()
        val long = secrets.filter { it.length >= MemoryContext.REDACT_MIN_CHARS }
        val short = secrets.filter { it.length < MemoryContext.REDACT_MIN_CHARS }
            .map { Regex("(?<!$WORD)" + Regex.escape(it) + "(?!$WORD)") }
        fun leaks(vararg texts: String): Boolean {
            if (secrets.isEmpty()) return false
            return texts.any { t ->
                val n = norm(t)
                long.any { n.contains(it) } || short.any { it.containsMatchIn(n) }
            }
        }

        val onDeviceRowsOk = input.allowOnDeviceOnlyRows && !input.cloud
        val privateNotesOk = input.allowPrivateNotesOnDevice && !input.cloud

        val messages = ArrayList<DreamMessage>()
        for (m in input.messages) {
            val reason = when {
                m.id <= cutoff -> EX_BEFORE_CUTOFF
                m.sessionId in input.noDreamSessionIds -> EX_NO_DREAM_SESSION
                m.isPrivate -> EX_PRIVATE
                m.isError -> EX_ERROR_ROW
                !onDeviceRowsOk && LocalOnlyRows.isMarked(m.routeReason) -> EX_ON_DEVICE_ONLY
                leaks(m.text) -> EX_LOCAL_ONLY_VALUE
                else -> null
            }
            if (reason == null) messages.add(if (input.cloud) m.copy(reasoning = null, toolCallsJson = null) else m) else drop(reason)
        }
        val keptIds = messages.mapTo(HashSet()) { it.id }
        val reactions = ArrayList<DreamReaction>()
        for (r in input.reactions) {
            if (r.messageId in keptIds) reactions.add(r) else drop(EX_REACTION_ON_DROPPED)
        }

        val notes = ArrayList<DreamNote>()
        for (n in input.notes) {
            val reason = when {
                n.deletedAt != null -> EX_DELETED
                n.isPrivate && !privateNotesOk -> EX_PRIVATE
                sourcesOf(n).any { sourceExcluded(it, cutoff, input, onDeviceRowsOk) } -> EX_SOURCE_EXCLUDED
                input.cloud && sourcesOf(n).any { it !in input.sourceMessages } -> EX_SOURCE_MISSING
                leaks(n.text) -> EX_LOCAL_ONLY_VALUE
                else -> null
            }
            if (reason == null) notes.add(n) else drop(reason)
        }

        val records = ArrayList<DreamRecord>()
        for (r in input.records) {
            val reason = recordReason(r.active, r.verified, r.expired, r.tags, input.cloud) ?: if (leaks(r.key, r.text)) EX_LOCAL_ONLY_VALUE else null
            if (reason == null) records.add(r) else drop(reason)
        }

        val pages = ArrayList<DreamWikiPage>()
        for (p in input.wikiPages) {
            val reason = recordReason(p.active, p.verified, p.expired, p.tags, input.cloud) ?: if (leaks(p.slug, p.title, p.body)) EX_LOCAL_ONLY_VALUE else null
            if (reason == null) pages.add(p) else drop(reason)
        }

        return DreamGatherResult(messages, reactions, notes, records, pages, excluded)
    }

    private fun sourcesOf(n: DreamNote): List<Long> = listOfNotNull(n.sourceMessageId) + n.lineageSourceIds

    private fun sourceExcluded(id: Long, cutoff: Long, input: DreamGatherInput, onDeviceRowsOk: Boolean): Boolean {
        if (id <= cutoff) return true
        val f = input.sourceMessages[id] ?: return false
        return f.isPrivate || f.sessionId in input.noDreamSessionIds || (!onDeviceRowsOk && LocalOnlyRows.isMarked(f.routeReason))
    }

    private fun recordReason(active: Boolean, verified: Boolean, expired: Boolean, tags: List<String>, cloud: Boolean): String? {
        val norm = tags.map { MemoryContext.normTag(it) }
        return when {
            !active -> EX_INACTIVE
            !verified -> EX_UNVERIFIED
            expired -> EX_EXPIRED
            MemoryContext.TAG_NO_AI in norm -> EX_NO_AI
            cloud && MemoryContext.TAG_LOCAL_ONLY in norm -> EX_LOCAL_ONLY_TAG
            else -> null
        }
    }
}
