package dev.lattice.edge.dream

import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.screen.LocalOnlyRows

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
)

/** A wiki page reduced to what a dream pass may read. A page tagged local-only never reaches a cloud pass, title included. */
data class DreamWikiPage(
    val slug: String,
    val title: String,
    val body: String,
    val tags: List<String> = emptyList(),
    val active: Boolean = true,
    val expired: Boolean = false,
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
    /** Every message created before this time is left out: history from before v7 has no private flag (Chi's decision). */
    val v7CutoffMillis: Long,
    /** True when the dream engine is Open WebUI. */
    val cloud: Boolean,
    /**
     * Values of local-only records, as the memory block renders them. On a cloud pass any text that
     * contains one is dropped (values shorter than [MemoryContext.REDACT_MIN_CHARS] are not used).
     */
    val localOnlyValues: List<String> = emptyList(),
    /** Rows marked on-device only ([LocalOnlyRows]) stay out unless this is true and the pass is on-device. */
    val allowOnDeviceOnlyRows: Boolean = false,
    /** Private notes stay out unless this is true and the pass is on-device. */
    val allowPrivateNotesOnDevice: Boolean = false,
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
)

/**
 * The privacy filter of a dream pass: the one place that decides which stored text may enter a prompt
 * or the journal. Pure; every rule runs before any text is built.
 *
 * Messages are dropped when: created before the v7 cutoff, in a no-dream session, written in Private
 * mode, an error row, marked on-device only (unless allowed and on-device), or (cloud) holding a
 * local-only value. Reactions survive only on a kept message. Notes are dropped when deleted, private
 * (unless allowed and on-device) or (cloud) holding a local-only value. Records and wiki pages are
 * dropped when inactive, expired, tagged no-ai, tagged local-only (cloud only) or (cloud) holding a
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

    fun gather(input: DreamGatherInput): DreamGatherResult {
        val excluded = LinkedHashMap<String, Int>()
        fun drop(reason: String) { excluded[reason] = (excluded[reason] ?: 0) + 1 }

        val secrets = if (input.cloud) {
            input.localOnlyValues.map { it.trim() }.filter { it.length >= MemoryContext.REDACT_MIN_CHARS }
        } else emptyList()
        fun leaks(vararg texts: String): Boolean =
            secrets.isNotEmpty() && texts.any { t -> secrets.any { s -> t.contains(s, ignoreCase = true) } }

        val onDeviceRowsOk = input.allowOnDeviceOnlyRows && !input.cloud
        val privateNotesOk = input.allowPrivateNotesOnDevice && !input.cloud

        val messages = ArrayList<DreamMessage>()
        for (m in input.messages) {
            val reason = when {
                m.createdAt < input.v7CutoffMillis -> EX_BEFORE_CUTOFF
                m.sessionId in input.noDreamSessionIds -> EX_NO_DREAM_SESSION
                m.isPrivate -> EX_PRIVATE
                m.isError -> EX_ERROR_ROW
                !onDeviceRowsOk && LocalOnlyRows.isMarked(m.routeReason) -> EX_ON_DEVICE_ONLY
                leaks(m.text) -> EX_LOCAL_ONLY_VALUE
                else -> null
            }
            if (reason == null) messages.add(m) else drop(reason)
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
                leaks(n.text) -> EX_LOCAL_ONLY_VALUE
                else -> null
            }
            if (reason == null) notes.add(n) else drop(reason)
        }

        val records = ArrayList<DreamRecord>()
        for (r in input.records) {
            val reason = recordReason(r.active, r.expired, r.tags, input.cloud) ?: if (leaks(r.key, r.text)) EX_LOCAL_ONLY_VALUE else null
            if (reason == null) records.add(r) else drop(reason)
        }

        val pages = ArrayList<DreamWikiPage>()
        for (p in input.wikiPages) {
            val reason = recordReason(p.active, p.expired, p.tags, input.cloud) ?: if (leaks(p.slug, p.title, p.body)) EX_LOCAL_ONLY_VALUE else null
            if (reason == null) pages.add(p) else drop(reason)
        }

        return DreamGatherResult(messages, reactions, notes, records, pages, excluded)
    }

    private fun recordReason(active: Boolean, expired: Boolean, tags: List<String>, cloud: Boolean): String? {
        val norm = tags.map { MemoryContext.normTag(it) }
        return when {
            !active -> EX_INACTIVE
            expired -> EX_EXPIRED
            MemoryContext.TAG_NO_AI in norm -> EX_NO_AI
            cloud && MemoryContext.TAG_LOCAL_ONLY in norm -> EX_LOCAL_ONLY_TAG
            else -> null
        }
    }
}
