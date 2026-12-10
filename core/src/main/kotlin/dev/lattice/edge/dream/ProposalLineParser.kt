package dev.lattice.edge.dream

import dev.lattice.edge.memory.EmojiKey
import dev.lattice.edge.memory.MemoryWiki

/** The ids a prompt showed the model. A proposal naming any other id is discarded. */
data class PromptIds(
    /** Emoji keys ([EmojiKey.normalize]) the prompt listed. */
    val emoji: Set<String> = emptySet(),
    /** Note ids the prompt listed for merging or dropping. */
    val noteIds: Set<Long> = emptySet(),
    /**
     * The duplicate pairs the pre-pass found (CandidateFinders.duplicateNotePairs), each as (lower id,
     * higher id). MERGE must name one of them; DROP must name a member of one.
     */
    val pairs: Set<Pair<Long, Long>> = emptySet(),
) {
    companion object {
        /** [PromptIds] for these note pairs: [noteIds] and [pairs] filled from them. */
        fun forPairs(emoji: Set<String>, pairs: List<NotePairCandidate>): PromptIds {
            val ps = pairs.mapTo(LinkedHashSet()) { sortedPair(it.older.id, it.newer.id) }
            return PromptIds(emoji, ps.flatMapTo(HashSet()) { listOf(it.first, it.second) }, ps)
        }

        fun sortedPair(a: Long, b: Long): Pair<Long, Long> = if (a <= b) a to b else b to a
    }
}

/** One proposal that passed every check. [payload] is the model's text (meaning, merged text or reason), or the code-made title of a PROMOTE. */
data class ParsedProposal(
    val kind: String,
    val targetKey: String,
    val payload: String,
    /** The note ids named, sorted; empty for an emoji proposal. */
    val noteIds: List<Long>,
    val identityHash: String,
)

enum class DiscardReason {
    NOT_A_PROPOSAL_LINE,
    UNKNOWN_KIND,
    KIND_NOT_ALLOWED,
    WRONG_FIELD_COUNT,
    EMPTY_PAYLOAD,
    PAYLOAD_TOO_LONG,
    BAD_TARGET,
    ID_NOT_IN_PROMPT,
    DUPLICATE_IN_RUN,
    OVER_PROPOSAL_CAP,
    CONTROL_CHARACTERS,

    /** MERGE of two notes that are not a pair from the pre-pass, or DROP of a note in no such pair. */
    PAIR_NOT_IN_PROMPT,

    /** DROP of a note whose pair partner was already dropped in this run: one of the two must stay. */
    PARTNER_ALSO_DROPPED,
}

data class DiscardedLine(val lineNumber: Int, val reason: DiscardReason)

data class ParseResult(val accepted: List<ParsedProposal>, val discarded: List<DiscardedLine>) {
    /** Discards per reason, for the journal (counts only, never line text). */
    val discardCounts: Map<DiscardReason, Int>
        get() = discarded.groupingBy { it.reason }.eachCount()
}

/**
 * Reads the model's reply: one proposal per line, never JSON (a small model cannot be trusted with it).
 *
 * Format, fields separated by the vertical bar. Only the first two bars split, so the last field may
 * contain more bars. Leading and trailing spaces of every field are ignored. Keywords are upper case.
 *
 * ```
 * EMOJI|<emoji>|<meaning, 1 to 80 characters>
 * MERGE|<id>,<id>|<merged text, 1 to 500 characters>
 * DROP|<id>|<reason, 1 to 120 characters>
 * NONE
 * ```
 *
 * Rules, each failing line is discarded with a [DiscardReason] and the rest still count:
 * - a blank line and a line that is exactly NONE are ignored (not counted as discards);
 * - EMOJI names one emoji key that [PromptIds.emoji] lists;
 * - MERGE names two different note ids from [PromptIds.noteIds] that form one of [PromptIds.pairs];
 * - DROP names one note id from [PromptIds.noteIds] that is in one of [PromptIds.pairs], and its
 *   partner in that pair has not been dropped by an earlier line of the same reply;
 * - PROMOTE is never accepted from the model (KIND_NOT_ALLOWED): a promote proposal is built in code
 *   by [promote], and the note is never put in a model prompt;
 * - the line has no control characters and no bidi controls, and the payload is within its cap;
 * - a proposal with the same identity as an earlier accepted one is discarded;
 * - once [maxAccepted] proposals are accepted the others are discarded.
 *
 * Nothing the model says is trusted beyond this: the app still shows every proposal to Chi.
 */
object ProposalLineParser {
    const val EMOJI_MEANING_MAX_CHARS = 80
    const val MERGE_TEXT_MAX_CHARS = 500
    const val DROP_REASON_MAX_CHARS = 120
    const val PROMOTE_TITLE_MAX_CHARS = 120
    const val DEFAULT_MAX_ACCEPTED = 10

    private const val KW_EMOJI = "EMOJI"
    private const val KW_MERGE = "MERGE"
    private const val KW_DROP = "DROP"
    private const val KW_PROMOTE = "PROMOTE"
    private const val KW_NONE = "NONE"

    fun parse(
        reply: String,
        ids: PromptIds,
        allowedKinds: Set<String> = ProposalKind.ALL.toSet(),
        maxAccepted: Int = DEFAULT_MAX_ACCEPTED,
    ): ParseResult {
        val accepted = ArrayList<ParsedProposal>()
        val discarded = ArrayList<DiscardedLine>()
        val seen = HashSet<String>()
        val dropped = HashSet<Long>()
        val lines = reply.split('\n')
        for (i in lines.indices) {
            val lineNo = i + 1
            val line = lines[i].trim()
            if (line.isEmpty() || line == KW_NONE) continue
            when (val r = parseLine(line, ids, allowedKinds)) {
                is LineResult.Bad -> discarded.add(DiscardedLine(lineNo, r.reason))
                is LineResult.Good -> {
                    val p = r.proposal
                    val partner = if (p.kind == ProposalKind.NOTE_DROP) partnerOf(p.noteIds[0], ids.pairs) else null
                    when {
                        p.identityHash in seen -> discarded.add(DiscardedLine(lineNo, DiscardReason.DUPLICATE_IN_RUN))
                        partner != null && partner in dropped -> discarded.add(DiscardedLine(lineNo, DiscardReason.PARTNER_ALSO_DROPPED))
                        accepted.size >= maxAccepted -> discarded.add(DiscardedLine(lineNo, DiscardReason.OVER_PROPOSAL_CAP))
                        else -> {
                            seen.add(p.identityHash)
                            if (p.kind == ProposalKind.NOTE_DROP) dropped.add(p.noteIds[0])
                            accepted.add(p)
                        }
                    }
                }
            }
        }
        return ParseResult(accepted, discarded)
    }

    /**
     * The PROMOTE_TO_WIKI proposal for [candidate], made in code: the title is [PromoteCandidate.title]
     * (from the note, never from a model). Null when the title gives no slug.
     */
    fun promote(candidate: PromoteCandidate): ParsedProposal? {
        val title = candidate.title
        if (title.isEmpty() || MemoryWiki.slugify(title).isEmpty()) return null
        val target = ProposalIdentity.noteTarget(listOf(candidate.note.id))
        return ParsedProposal(
            ProposalKind.PROMOTE_TO_WIKI, target, title, listOf(candidate.note.id),
            ProposalIdentity.identityHash(ProposalKind.PROMOTE_TO_WIKI, target, title),
        )
    }

    private fun partnerOf(id: Long, pairs: Set<Pair<Long, Long>>): Long? =
        pairs.firstOrNull { it.first == id || it.second == id }?.let { if (it.first == id) it.second else it.first }

    /** Bidi embedding, override and isolate controls, and the marks a review card would not show. */
    private fun isBidiControl(c: Char): Boolean =
        c == '\u061C' || c == '\u200E' || c == '\u200F' || c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069'

    private sealed class LineResult {
        class Good(val proposal: ParsedProposal) : LineResult()
        class Bad(val reason: DiscardReason) : LineResult()
    }

    private fun parseLine(line: String, ids: PromptIds, allowedKinds: Set<String>): LineResult {
        if (line.any { it.isISOControl() || isBidiControl(it) || it == '\u2028' || it == '\u2029' }) return LineResult.Bad(DiscardReason.CONTROL_CHARACTERS)
        val keyword = line.substringBefore('|').trim()
        val kind = when (keyword) {
            KW_EMOJI -> ProposalKind.EMOJI_MEANING
            KW_MERGE -> ProposalKind.NOTE_MERGE
            KW_DROP -> ProposalKind.NOTE_DROP
            KW_PROMOTE -> return LineResult.Bad(DiscardReason.KIND_NOT_ALLOWED)
            else -> return LineResult.Bad(
                if (keyword.isNotEmpty() && keyword.all { it.isUpperCase() } && '|' in line) DiscardReason.UNKNOWN_KIND
                else DiscardReason.NOT_A_PROPOSAL_LINE,
            )
        }
        if (kind !in allowedKinds) return LineResult.Bad(DiscardReason.KIND_NOT_ALLOWED)
        val fields = line.split('|', limit = 3).map { it.trim() }
        if (fields.size != 3) return LineResult.Bad(DiscardReason.WRONG_FIELD_COUNT)
        val rawTarget = fields[1]
        val payload = fields[2]
        if (payload.isEmpty()) return LineResult.Bad(DiscardReason.EMPTY_PAYLOAD)
        val cap = when (kind) {
            ProposalKind.EMOJI_MEANING -> EMOJI_MEANING_MAX_CHARS
            ProposalKind.NOTE_MERGE -> MERGE_TEXT_MAX_CHARS
            else -> DROP_REASON_MAX_CHARS
        }
        if (payload.length > cap) return LineResult.Bad(DiscardReason.PAYLOAD_TOO_LONG)

        val target: String
        val noteIds: List<Long>
        when (kind) {
            ProposalKind.EMOJI_MEANING -> {
                val key = EmojiKey.normalize(rawTarget)
                // The key has no U+FE0F, which "‼️" and the like need to pass; display() puts it back.
                // The bare key is still tried: display() can push a 16-code-point key past the cap.
                if (key.isEmpty() || !(EmojiKey.looksLikeEmoji(key) || EmojiKey.looksLikeEmoji(EmojiKey.display(key)))) {
                    return LineResult.Bad(DiscardReason.BAD_TARGET)
                }
                if (key !in ids.emoji) return LineResult.Bad(DiscardReason.ID_NOT_IN_PROMPT)
                target = key
                noteIds = emptyList()
            }
            ProposalKind.NOTE_MERGE -> {
                val parsed = parseIds(rawTarget) ?: return LineResult.Bad(DiscardReason.BAD_TARGET)
                if (parsed.size != 2 || parsed.toSet().size != 2) return LineResult.Bad(DiscardReason.BAD_TARGET)
                if (parsed.any { it !in ids.noteIds }) return LineResult.Bad(DiscardReason.ID_NOT_IN_PROMPT)
                if (PromptIds.sortedPair(parsed[0], parsed[1]) !in ids.pairs) return LineResult.Bad(DiscardReason.PAIR_NOT_IN_PROMPT)
                noteIds = parsed.sorted()
                target = ProposalIdentity.noteTarget(noteIds)
            }
            else -> {
                val parsed = parseIds(rawTarget) ?: return LineResult.Bad(DiscardReason.BAD_TARGET)
                if (parsed.size != 1) return LineResult.Bad(DiscardReason.BAD_TARGET)
                if (parsed[0] !in ids.noteIds) return LineResult.Bad(DiscardReason.ID_NOT_IN_PROMPT)
                if (partnerOf(parsed[0], ids.pairs) == null) return LineResult.Bad(DiscardReason.PAIR_NOT_IN_PROMPT)
                noteIds = parsed
                target = ProposalIdentity.noteTarget(noteIds)
            }
        }
        val hash = ProposalIdentity.identityHash(kind, target, payload)
        return LineResult.Good(ParsedProposal(kind, target, payload, noteIds, hash))
    }

    /** Positive decimal ids separated by commas; null when anything else is there. */
    private fun parseIds(raw: String): List<Long>? {
        if (raw.isEmpty()) return null
        val out = ArrayList<Long>()
        for (part in raw.split(',')) {
            val p = part.trim()
            if (p.isEmpty() || p.length > 18 || !p.all { it in '0'..'9' }) return null
            val v = p.toLong()
            if (v <= 0) return null
            out.add(v)
        }
        return out
    }
}
