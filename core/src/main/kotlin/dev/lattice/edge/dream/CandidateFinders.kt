package dev.lattice.edge.dream

import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.MemoryWiki
import java.text.Normalizer
import java.util.Locale

/** An emoji Chi uses often enough to ask what it means. */
data class EmojiCandidate(
    /** The normalised key ([EmojiKey.normalize]). */
    val emoji: String,
    val reactionCount: Int,
    val replyCount: Int,
    val reactionIds: List<Long>,
    val messageIds: List<Long>,
    /** The newest reaction time, the evidence time for the rejection rule. */
    val latestEvidenceAt: Long,
)

enum class NoteMatch { EXACT, NEAR }

/** Two live notes that say nearly the same thing. [older] has the lower id. */
data class NotePairCandidate(
    val older: DreamNote,
    val newer: DreamNote,
    val match: NoteMatch,
    val similarity: Double,
) {
    val latestEvidenceAt: Long get() = maxOf(older.updatedAt ?: older.createdAt, newer.updatedAt ?: newer.createdAt)
}

/**
 * A pinned note old enough to offer as a wiki page. The page text is the note and the title is
 * [CandidateFinders.promoteTitle] of it: no model prose, so a PROMOTE never goes into a model prompt.
 */
data class PromoteCandidate(val note: DreamNote, val ageDays: Long) {
    val title: String get() = CandidateFinders.promoteTitle(note.text)
}

/**
 * The deterministic pre-pass of a dream (brief F3): what to ask the model about is decided here, in
 * plain code, so correctness never depends on the model. Input is already filtered by [DreamGather].
 */
object CandidateFinders {
    const val MIN_EMOJI_REACTIONS = 5
    const val MIN_EMOJI_REPLIES = 3
    const val NEAR_DUPLICATE_JACCARD = 0.8
    const val DEFAULT_PROMOTE_AGE_DAYS = 14
    const val MAX_NOTES_COMPARED = 300
    const val PIN_SOURCE = "pin"
    private const val DAY_MILLIS = 24L * 60 * 60 * 1000

    /**
     * Emoji used in at least [MIN_EMOJI_REACTIONS] reactions on at least [MIN_EMOJI_REPLIES] distinct
     * replies, leaving out [knownEmoji] (keys that already have a lexicon entry). Most used first, then by key.
     */
    fun emojiMeaning(
        reactions: List<DreamReaction>,
        knownEmoji: Set<String>,
        limit: Int = 5,
    ): List<EmojiCandidate> {
        val known = knownEmoji.mapTo(HashSet()) { EmojiKey.normalize(it) }
        val byEmoji = reactions
            .filter { it.emoji.isNotBlank() }
            .groupBy { EmojiKey.normalize(it.emoji) }
            .filterKeys { it.isNotEmpty() && it !in known }
        val out = ArrayList<EmojiCandidate>()
        for ((key, rs) in byEmoji) {
            val messages = rs.map { it.messageId }.distinct().sorted()
            if (rs.size < MIN_EMOJI_REACTIONS || messages.size < MIN_EMOJI_REPLIES) continue
            out.add(
                EmojiCandidate(
                    emoji = key,
                    reactionCount = rs.size,
                    replyCount = messages.size,
                    reactionIds = rs.map { it.id }.sorted(),
                    messageIds = messages,
                    latestEvidenceAt = rs.maxOf { it.createdAt },
                ),
            )
        }
        return out.sortedWith(compareByDescending<EmojiCandidate> { it.reactionCount }.thenBy { it.emoji }).take(limit)
    }

    /**
     * The wiki page title for a promoted note, decided in code: the first non-blank line, on one line,
     * cut to [ProposalLineParser.PROMOTE_TITLE_MAX_CHARS] characters. Empty when the note has no text.
     */
    fun promoteTitle(text: String): String {
        val first = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return ""
        return PromptBudget.oneLine(first, ProposalLineParser.PROMOTE_TITLE_MAX_CHARS).trim()
    }

    /** [text] in NFC, lower case, every run of non letters and digits one space, trimmed. */
    fun normaliseNoteText(text: String): String =
        NON_WORD.replace(Normalizer.normalize(text, Normalizer.Form.NFC).lowercase(Locale.ROOT), " ").trim()

    private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

    fun tokens(text: String): Set<String> {
        val n = normaliseNoteText(text)
        return if (n.isEmpty()) emptySet() else n.split(' ').toSet()
    }

    fun jaccard(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return inter.toDouble() / union
    }

    /**
     * Pairs of live notes whose normalised text is equal (EXACT) or whose token sets have a Jaccard
     * similarity of at least [NEAR_DUPLICATE_JACCARD] (NEAR). The newest [MAX_NOTES_COMPARED] notes are
     * compared. A note appears in at most one pair (the best match first), so a merge never overlaps another.
     * A private note is never paired with a public one, so a merge can never make private text public.
     */
    fun duplicateNotePairs(notes: List<DreamNote>, limit: Int = 10): List<NotePairCandidate> {
        val live = notes.filter { it.deletedAt == null }.sortedByDescending { it.id }.take(MAX_NOTES_COMPARED).sortedBy { it.id }
        val norm = live.map { normaliseNoteText(it.text) }
        val toks = live.map { tokens(it.text) }
        val all = ArrayList<NotePairCandidate>()
        for (i in live.indices) {
            if (toks[i].isEmpty()) continue
            for (j in i + 1 until live.size) {
                if (toks[j].isEmpty() || live[i].isPrivate != live[j].isPrivate) continue
                if (norm[i] == norm[j]) {
                    all.add(NotePairCandidate(live[i], live[j], NoteMatch.EXACT, 1.0))
                } else {
                    val sim = jaccard(toks[i], toks[j])
                    if (sim >= NEAR_DUPLICATE_JACCARD) all.add(NotePairCandidate(live[i], live[j], NoteMatch.NEAR, sim))
                }
            }
        }
        val ordered = all.sortedWith(
            compareByDescending<NotePairCandidate> { it.similarity }.thenBy { it.older.id }.thenBy { it.newer.id },
        )
        val used = HashSet<Long>()
        val out = ArrayList<NotePairCandidate>()
        for (p in ordered) {
            if (p.older.id in used || p.newer.id in used) continue
            used.add(p.older.id)
            used.add(p.newer.id)
            out.add(p)
            if (out.size >= limit) break
        }
        return out
    }

    /**
     * Live pin notes (source [PIN_SOURCE]) at least [minAgeDays] days old that are not in
     * [alreadyPromoted] and are not private. Oldest first.
     */
    fun promotePinned(
        notes: List<DreamNote>,
        now: Long,
        minAgeDays: Int = DEFAULT_PROMOTE_AGE_DAYS,
        alreadyPromoted: Set<Long> = emptySet(),
        limit: Int = 5,
    ): List<PromoteCandidate> =
        notes
            .filter { it.source == PIN_SOURCE && it.deletedAt == null && !it.isPrivate && it.id !in alreadyPromoted && it.text.isNotBlank() }
            .filter { MemoryWiki.slugify(promoteTitle(it.text)).isNotEmpty() }
            .filter { now - it.createdAt >= minAgeDays * DAY_MILLIS }
            .sortedWith(compareBy<DreamNote> { it.createdAt }.thenBy { it.id })
            .take(limit)
            .map { PromoteCandidate(it, (now - it.createdAt) / DAY_MILLIS) }

    /** [emojiMeaning] over a filtered gather: the dream pass calls only these result-taking forms. */
    fun emojiMeaning(gathered: DreamGatherResult, knownEmoji: Set<String>, limit: Int = 5): List<EmojiCandidate> =
        emojiMeaning(gathered.reactions, knownEmoji, limit)

    /** [duplicateNotePairs] over a filtered gather. */
    fun duplicateNotePairs(gathered: DreamGatherResult, limit: Int = 10): List<NotePairCandidate> =
        duplicateNotePairs(gathered.notes, limit)

    /** [promotePinned] over a filtered gather. */
    fun promotePinned(
        gathered: DreamGatherResult,
        now: Long,
        minAgeDays: Int = DEFAULT_PROMOTE_AGE_DAYS,
        alreadyPromoted: Set<Long> = emptySet(),
        limit: Int = 5,
    ): List<PromoteCandidate> = promotePinned(gathered.notes, now, minAgeDays, alreadyPromoted, limit)
}
