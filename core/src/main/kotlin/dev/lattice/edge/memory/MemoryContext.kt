package dev.lattice.edge.memory

import dev.lattice.edge.model.EngineId
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import java.util.Locale

/** Which Memory Store records go into a chat turn, and how much text they may take. */
data class MemoryContextPolicy(
    /** Each entry allows that namespace and its children (`user` allows `user` and `user.*`). */
    val namespaces: List<String> = MemoryContext.DEFAULT_NAMESPACES,
    /** The whole block, header included, stays within this many characters. */
    val maxChars: Int = MemoryContext.LOCAL_MAX_CHARS,
    /**
     * False for a block that leaves the phone: records tagged [MemoryContext.TAG_LOCAL_ONLY] are left out.
     * Only those records are dropped: a local-only value that another record quotes is not masked
     * (the Open WebUI block from [MemoryContext.blocks] masks it).
     */
    val includeLocalOnly: Boolean = true,
) {
    init {
        require(maxChars > 0) { "maxChars must be positive" }
    }
}

/**
 * Rendered memory text for one destination. [text] is empty when it holds no record and no
 * reaction lines; it can hold reaction lines only ([used] 0).
 */
data class MemoryContextBlock(
    val text: String,
    /** Records in [text]. */
    val used: Int,
    /** Records that were selected but did not fit in the character cap. */
    val omitted: Int,
    /** Lexicon entries in [text] (see [MemoryContext.lexiconLines]). */
    val lexiconUsed: Int = 0,
    /** Wiki pages in [text] (also counted in [used]). */
    val wikiUsed: Int = 0,
) {
    val isEmpty: Boolean get() = text.isEmpty()

    companion object {
        val EMPTY = MemoryContextBlock("", 0, 0)
    }
}

/**
 * The memory blocks of one chat turn. The Router attaches the one for the engine it streams to
 * ([forEngine]), again on every fallback, so a `local-only` record never reaches Open WebUI.
 */
data class MemoryContextBlocks(
    /** Every selected record, at Gemini Nano's smaller cap. */
    val nano: MemoryContextBlock,
    /** Every selected record, for Gemma and GGUF. */
    val local: MemoryContextBlock,
    /**
     * The same selection without `local-only` records and pages, for Open WebUI. Each record's key and
     * value, each wiki page's title and body and each lexicon meaning are masked ([redact]) before they are
     * cut and counted against the cap, and each joined line once more, so a record or page that quotes a
     * local-only value does not carry it there.
     * The header is never masked.
     */
    val cloud: MemoryContextBlock,
    /**
     * Values of the selected `local-only` records (as rendered, at least [MemoryContext.REDACT_MIN_CHARS]
     * long), whether or not they fit a block. The Router masks them in every message it sends to Open
     * WebUI, so an earlier on-device reply that quoted one does not carry it there (see [redact]).
     */
    val localOnlyValues: Set<String> = emptySet(),
    /** True when the "Chi reacted (emoji) to your last reply." line is in the blocks. */
    val lastReaction: Boolean = false,
) {
    fun forEngine(id: EngineId): MemoryContextBlock = when (id) {
        EngineId.NANO -> nano
        EngineId.GEMMA, EngineId.GGUF -> local
        EngineId.OWUI -> cloud
    }

    /** These blocks with [values] added to [localOnlyValues] (private scratch pad notes, see [MemoryContext.privateNoteValues]). */
    fun withMasked(values: Set<String>): MemoryContextBlocks =
        if (values.isEmpty()) this else copy(localOnlyValues = localOnlyValues + values)

    /** [text] with every [localOnlyValues] entry (any case) replaced by [MemoryContext.REDACTED]; longest first. */
    fun redact(text: String): String = MemoryContext.redact(text, localOnlyValues)
}

/**
 * What a chat turn says about reactions. Null (or [lexicon] false and no [lastReaction]) adds nothing.
 * [useCounts] (normalised emoji to times used) orders the lexicon so the most used entries fit the cap.
 */
data class ReactionTurn(
    val lexicon: Boolean,
    val lastReaction: List<String> = emptyList(),
    val useCounts: Map<String, Int> = emptyMap(),
)

/**
 * Picks Memory Store records for a chat turn and renders them as one block of text (pure, deterministic).
 * Kept: active, VERIFIED, not expired, in an allowed namespace, not tagged `no-ai`. Order: tag `pinned`
 * first, then newest `updated_at`, then (namespace, key). One line per record, `- key: value`.
 * Tags match after [normTag] (case, `_` and spaces ignored), so `Local_Only` counts as `local-only`.
 *
 * [blocks] also adds wiki pages tagged `in-chat` ([MemoryWiki]) as `- <title>: <excerpt>` lines after
 * the pinned facts. When a block is over its cap, what stays is, in order: pinned facts, the reaction
 * lines (lexicon, last reaction), in-chat wiki pages, other facts.
 */
object MemoryContext {
    const val HEADER = "Things Chi has asked you to remember (use when relevant, do not repeat back unprompted):"
    const val TAG_NO_AI = "no-ai"
    const val TAG_PINNED = "pinned"
    const val TAG_LOCAL_ONLY = "local-only"
    const val VALUE_MAX_CHARS = 200
    const val KEY_MAX_CHARS = 80
    /** Shorter local-only values are not masked: they would match ordinary words. */
    const val REDACT_MIN_CHARS = 4
    /**
     * Shorter local-only lexicon meanings are not masked. Meanings are short everyday words ("good",
     * "thanks", "love it"), and masking them as substrings would corrupt the Open WebUI history
     * ("good" inside "goodbye"). They only ever appear in the on-device memory block anyway.
     */
    const val LEXICON_REDACT_MIN_CHARS = 12
    /**
     * A private note's lines are masked one by one only from this length, so a quote that reflows the
     * note still gets masked while a short line ("milk", "call mum") cannot corrupt ordinary words.
     */
    const val NOTE_LINE_REDACT_MIN_CHARS = 12
    const val REDACTED = "[local-only memory]"
    const val NANO_MAX_CHARS = 800
    const val LOCAL_MAX_CHARS = 2_400
    const val CLOUD_MAX_CHARS = 4_000
    val DEFAULT_NAMESPACES = listOf("user")
    const val LEXICON_PREFIX = "Chi's reactions: "
    /** The lexicon line, prefix included, stays within this many characters. */
    const val LEXICON_MAX_CHARS = 300
    const val LEXICON_MEANING_MAX_CHARS = 80
    /** At most this many emoji in the "Chi reacted" line. */
    const val LAST_REACTION_MAX = 8

    /**
     * One block for [policy]. With [MemoryContextPolicy.includeLocalOnly] false, local-only records are left
     * out but other records are not masked; use [blocks] for the Open WebUI block.
     */
    fun select(records: List<MemoryRecord>, now: Instant, policy: MemoryContextPolicy = MemoryContextPolicy()): MemoryContextBlock =
        render(pick(records, now, policy.namespaces).filter { policy.includeLocalOnly || !isLocalOnly(it) }, policy.maxChars)

    /** The records a memory block may show, in block order: what [MemorySearch] indexes and ranks. */
    fun eligible(records: List<MemoryRecord>, now: Instant, namespaces: List<String> = DEFAULT_NAMESPACES): List<MemoryRecord> =
        pick(records, now, namespaces)

    /**
     * Everything [MemorySearch] indexes and ranks: the [eligible] records, then the in-chat wiki pages
     * ([wikiPick]), then the lexicon entries the block may show. Order decides which vectors are kept
     * when the cache is full ([MemorySearch.prune]).
     */
    fun searchable(records: List<MemoryRecord>, now: Instant, namespaces: List<String> = DEFAULT_NAMESPACES): List<MemoryRecord> =
        (pick(records, now, namespaces) + wikiPick(records, now).map { it.record } + lexiconPick(records, now).map { it.record })
            .distinctBy { it.recordId }

    /** Kept records in block order (every rule except the local-only one and the cap). */
    private fun pick(records: List<MemoryRecord>, now: Instant, namespaces: List<String>): List<MemoryRecord> = records
        .filter { it.active && it.verification.status == MemoryVerificationStatus.VERIFIED && !isExpired(it, now) }
        .filter { r -> namespaces.any { ns -> r.namespace == ns || r.namespace.startsWith("$ns.") } }
        .filter { !hasTag(it, TAG_NO_AI) }
        .sortedWith(
            compareBy<MemoryRecord> { if (hasTag(it, TAG_PINNED)) 0 else 1 }
                .thenByDescending { parseInstant(it.updatedAt) ?: Instant.EPOCH }
                .thenBy { it.namespace }
                .thenBy { it.key },
        )

    /** [text] with every [values] entry (any case) replaced by [REDACTED]; longest first. */
    internal fun redact(text: String, values: Set<String>): String =
        if (values.isEmpty()) text else redactInOrder(text, values.sortedByDescending { it.length })

    /** [redact] with [values] already sorted longest first. */
    private fun redactInOrder(text: String, values: List<String>): String {
        var out = text
        for (v in values) {
            if (out.contains(v, ignoreCase = true)) out = out.replace(v, REDACTED, ignoreCase = true)
        }
        return out
    }

    /**
     * [mask] applies to each key and value before it is cut, and again to the joined "key: value" (a
     * masked value can span the join), so the cap holds for the masked text. The header is not masked.
     */
    private fun render(picked: List<MemoryRecord>, maxChars: Int, mask: (String) -> String = { it }): MemoryContextBlock {
        val sb = StringBuilder(HEADER)
        var used = 0
        for (r in picked) {
            val line = "\n- " + mask("${keyText(r, mask)}: ${valueText(r, mask)}")
            if (sb.length + line.length > maxChars) break
            sb.append(line)
            used++
        }
        return if (used == 0) MemoryContextBlock("", 0, picked.size) else MemoryContextBlock(sb.toString(), used, picked.size - used)
    }

    /** A tag in canonical form: trimmed, lower case, runs of spaces or `_` as one `-`. */
    fun normTag(tag: String): String = tag.trim().lowercase(Locale.ROOT).replace(TAG_SEPARATORS, "-")

    private val TAG_SEPARATORS = Regex("[\\s_]+")

    private fun hasTag(r: MemoryRecord, tag: String): Boolean = r.tags.any { normTag(it) == tag }

    private fun isLocalOnly(r: MemoryRecord): Boolean = hasTag(r, TAG_LOCAL_ONLY)

    /**
     * The three blocks of one turn: Nano, Gemma/GGUF and Open WebUI, each at its own cap. With
     * [reactions], the lexicon line and the last-reaction line close each block and count toward its
     * cap (records get what is left); the Open WebUI block leaves out `local-only` lexicon entries.
     */
    fun blocks(
        records: List<MemoryRecord>,
        now: Instant,
        namespaces: List<String> = DEFAULT_NAMESPACES,
        reactions: ReactionTurn? = null,
        relevance: Map<String, Float>? = null,
    ): MemoryContextBlocks {
        // With [relevance] (record id to similarity with the question, see [MemorySearch]) the records
        // that match the question move ahead of the newest-first order; pinned records stay first.
        val picked = MemorySearch.rerank(pick(records, now, namespaces), relevance, { hasTag(it, TAG_PINNED) })
        val localOnly = picked.filter { isLocalOnly(it) }
        // In-chat wiki pages that match the question move ahead the same way (pinned pages stay first).
        val wiki = MemorySearch.rerankBy(wikiPick(records, now), relevance, { it.record.recordId }, { hasTag(it.record, TAG_PINNED) })
        val withLexicon = reactions?.lexicon == true
        val counts = reactions?.useCounts.orEmpty()
        val lexLocal = if (withLexicon) lexiconRender(records, now, includeLocalOnly = true, useCounts = counts, relevance = relevance) else LexiconText.NONE
        val last = reactions?.let { lastReactionLine(it.lastReaction) }
        val localOnlyMeanings = if (withLexicon) {
            lexiconPick(records, now).filter { it.localOnly }
                .map { cut(flatten(it.meaning), LEXICON_MEANING_MAX_CHARS).removeSuffix("…").trim() }
                .filter { it.length >= LEXICON_REDACT_MIN_CHARS }
        } else emptyList()
        // A local-only page is masked on the same terms as a local-only record value: whole and as shown.
        val localOnlyPages = wiki.filter { it.localOnly }.flatMap { p ->
            listOf(flatten(p.body), MemoryWiki.excerpt(p.body).removeSuffix("…")).map { it.trim() }
        }
        val localOnlyValues = (
            localOnly.flatMap { r ->
                // The whole value, and the cut form a block shows when it is long.
                listOf(flatValue(r), valueText(r).removeSuffix("…")).map { it.trim() }
            } + localOnlyMeanings + localOnlyPages
            ).filter { it.length >= REDACT_MIN_CHARS }.toSet()
        // Another record or page can quote a local-only value: the cloud block masks it as the Router masks the history.
        val redactOrder = localOnlyValues.sortedByDescending { it.length }
        val mask: (String) -> String = { redactInOrder(it, redactOrder) }
        val lexCloud = if (withLexicon) lexiconRender(records, now, includeLocalOnly = false, useCounts = counts, mask = mask, relevance = relevance) else LexiconText.NONE
        val cloudWiki = wiki.filter { !it.localOnly }
        val nano = renderWith(picked, wiki, NANO_MAX_CHARS, lexLocal, last)
        val local = renderWith(picked, wiki, LOCAL_MAX_CHARS, lexLocal, last)
        val cloud = renderWith(picked.filter { !isLocalOnly(it) }, cloudWiki, CLOUD_MAX_CHARS, lexCloud, last, mask)
        return MemoryContextBlocks(
            nano = nano,
            local = local,
            cloud = cloud,
            localOnlyValues = localOnlyValues,
            lastReaction = last != null && listOf(nano, local, cloud).any { it.text.contains(last) },
        )
    }

    /**
     * The masking set for private scratch pad notes ([texts]: live notes only). Each whole note
     * (trimmed, at least [REDACT_MIN_CHARS] long, the rule for local-only record values) and each of its
     * lines of at least [NOTE_LINE_REDACT_MIN_CHARS]. The Router masks them in every message to Open
     * WebUI, so an on-device reply that quoted a recalled private note does not carry it there.
     */
    fun privateNoteValues(texts: List<String>): Set<String> = texts.flatMap { t ->
        listOf(t.trim()).filter { it.length >= REDACT_MIN_CHARS } +
            t.lines().map { it.trim() }.filter { it.length >= NOTE_LINE_REDACT_MIN_CHARS }
    }.toSet()

    /** In-chat wiki pages for the memory block: active, VERIFIED, not expired, not `no-ai`; pinned first, then newest. */
    fun wikiPick(records: List<MemoryRecord>, now: Instant): List<WikiPage> = records
        .filter { it.namespace == MemoryWiki.NAMESPACE }
        .filter { it.active && it.verification.status == MemoryVerificationStatus.VERIFIED && !isExpired(it, now) }
        .filter { !hasTag(it, TAG_NO_AI) }
        .mapNotNull { MemoryWiki.pageOf(it) }
        .filter { it.inChat && it.body.isNotBlank() }
        .sortedWith(
            compareBy<WikiPage> { if (hasTag(it.record, TAG_PINNED)) 0 else 1 }
                .thenByDescending { parseInstant(it.record.updatedAt) ?: Instant.EPOCH }
                .thenBy { it.slug },
        )

    /**
     * The lexicon as one line: "Chi's reactions: 👍 = good answer; 👎 = bad answer", at most [maxChars]
     * with whole entries only, most used first ([useCounts]), then by emoji. Empty when nothing fits.
     * Kept: active, VERIFIED, not expired, in [EmojiLexicon.NAMESPACE], not `no-ai`, a non-blank meaning;
     * `local-only` entries only when [includeLocalOnly] (never for Open WebUI).
     */
    fun lexiconLines(
        records: List<MemoryRecord>,
        now: Instant,
        includeLocalOnly: Boolean,
        useCounts: Map<String, Int> = emptyMap(),
        maxChars: Int = LEXICON_MAX_CHARS,
    ): String = lexiconRender(records, now, includeLocalOnly, useCounts, maxChars).text

    /** "Chi reacted 👎 to your last reply.", or null when [emojis] holds none. */
    fun lastReactionLine(emojis: List<String>): String? {
        val shown = emojis.map { flatten(it).trim() }.filter { it.isNotEmpty() }.distinct().take(LAST_REACTION_MAX)
        return if (shown.isEmpty()) null else "Chi reacted ${shown.joinToString(" ")} to your last reply."
    }

    private data class LexiconText(val text: String, val used: Int) {
        companion object {
            val NONE = LexiconText("", 0)
        }
    }

    private fun lexiconPick(records: List<MemoryRecord>, now: Instant): List<LexiconEntry> = records
        .filter { it.active && it.verification.status == MemoryVerificationStatus.VERIFIED && !isExpired(it, now) }
        .filter { it.namespace == EmojiLexicon.NAMESPACE && !hasTag(it, TAG_NO_AI) }
        .mapNotNull { EmojiLexicon.entryOf(it) }
        .filter { it.emoji.isNotEmpty() && it.meaning.isNotBlank() }
        .distinctBy { it.emoji }

    private fun lexiconRender(
        records: List<MemoryRecord>,
        now: Instant,
        includeLocalOnly: Boolean,
        useCounts: Map<String, Int>,
        maxChars: Int = LEXICON_MAX_CHARS,
        mask: (String) -> String = { it },
        relevance: Map<String, Float>? = null,
    ): LexiconText {
        // Most used first; entries that match the question (see [MemorySearch]) go ahead of that order.
        val byUse = lexiconPick(records, now)
            .filter { includeLocalOnly || !it.localOnly }
            .sortedWith(compareByDescending<LexiconEntry> { useCounts[it.emoji] ?: 0 }.thenBy { it.emoji })
        val entries = MemorySearch.rerankBy(byUse, relevance, { it.record.recordId }, { false })
        val sb = StringBuilder(LEXICON_PREFIX)
        var used = 0
        for (e in entries) {
            val part = (if (used == 0) "" else "; ") + "${e.emoji} = ${cut(mask(flatten(e.meaning).trim()), LEXICON_MEANING_MAX_CHARS)}"
            if (sb.length + part.length > maxChars) continue
            sb.append(part)
            used++
        }
        return if (used == 0) LexiconText.NONE else LexiconText(sb.toString(), used)
    }

    /**
     * One block at [maxChars]. Lines are taken in priority order (pinned facts, then the reaction
     * section, then wiki pages, then other facts); within a group they stop at the first line that
     * does not fit. The text shows the header, pinned facts, wiki pages and other facts, then a blank
     * line and the reaction section (lexicon line, last-reaction line).
     *
     * [mask] applies to each record's key and value and each page's title and body before they are cut,
     * and again to the joined line (a masked value can span the join), so the cap holds for the masked
     * text. The header is not masked; [lexicon] comes already masked from [lexiconRender].
     */
    private fun renderWith(
        picked: List<MemoryRecord>,
        wiki: List<WikiPage>,
        maxChars: Int,
        lexicon: LexiconText,
        last: String?,
        mask: (String) -> String = { it },
    ): MemoryContextBlock {
        val section = listOf(lexicon.text, last.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n")
        val pinnedLines = picked.filter { hasTag(it, TAG_PINNED) }.map { recordLine(it, mask) }
        val otherLines = picked.filter { !hasTag(it, TAG_PINNED) }.map { recordLine(it, mask) }
        val wikiLines = wiki.map { MemoryWiki.contextLine(it, mask) }

        // Length of the record part so far: the header plus "\n" and each line taken.
        var length = HEADER.length
        fun take(lines: List<String>, room: Int): List<String> {
            val kept = ArrayList<String>()
            for (line in lines) {
                if (length + 1 + line.length > room) break
                kept += line
                length += 1 + line.length
            }
            return kept
        }
        val pinned = take(pinnedLines, maxChars)
        // The section and the blank line before it; when there are no record lines it stands alone.
        val sectionCost = if (section.isEmpty()) 0 else section.length + 2
        val keepSection = section.isNotEmpty() && (
            if (pinned.isEmpty()) section.length <= maxChars else length + sectionCost <= maxChars
            )
        val room = maxChars - if (keepSection) sectionCost else 0
        val pages = take(wikiLines, room)
        val others = take(otherLines, room)

        val lines = pinned + pages + others
        val recordsText = if (lines.isEmpty()) "" else (listOf(HEADER) + lines).joinToString("\n")
        val text = when {
            !keepSection -> recordsText
            recordsText.isEmpty() -> section
            else -> recordsText + "\n\n" + section
        }
        val used = pinned.size + others.size + pages.size
        val total = picked.size + wiki.size
        return MemoryContextBlock(
            text = text,
            used = used,
            omitted = total - used,
            lexiconUsed = if (keepSection) lexicon.used else 0,
            wikiUsed = pages.size,
        )
    }

    /** `- key: value`; [mask] applies to the key and value before they are cut, and again to the joined text. */
    private fun recordLine(r: MemoryRecord, mask: (String) -> String = { it }): String =
        "- " + mask("${keyText(r, mask)}: ${valueText(r, mask)}")

    /** A string value as is, anything else as canonical JSON, on one line. */
    private fun flatValue(r: MemoryRecord): String {
        val v = r.value
        val raw = if (v is JsonPrimitive && v.isString) v.content else MemoryCanonicalizer.canonicalJsonString(v)
        return flatten(raw)
    }

    /** [flatValue] after [mask], at most [VALUE_MAX_CHARS]. */
    private fun valueText(r: MemoryRecord, mask: (String) -> String = { it }): String = cut(mask(flatValue(r)), VALUE_MAX_CHARS)

    /** The key on one line after [mask], at most [KEY_MAX_CHARS] (an imported key can hold line breaks). */
    private fun keyText(r: MemoryRecord, mask: (String) -> String = { it }): String = cut(mask(flatten(r.key).trim()), KEY_MAX_CHARS)

    private fun flatten(s: String): String = s.replace('\n', ' ').replace('\r', ' ')

    /** [s] at most [max] chars, ending in "…" when cut; never splits a surrogate pair. */
    internal fun cut(s: String, max: Int): String {
        if (s.length <= max) return s
        var end = max - 1
        if (end > 0 && s[end - 1].isHighSurrogate()) end--
        return s.substring(0, end) + "…"
    }

    /** Same rule as the Memory screens (memoryExpiryOf): updated_at + ttl_seconds before [now]. */
    private fun isExpired(r: MemoryRecord, now: Instant): Boolean {
        val ttl = r.ttlSeconds ?: return false
        val updated = parseInstant(r.updatedAt) ?: return false
        return updated.plusSeconds(ttl.toLong()).isBefore(now)
    }

    private fun parseInstant(value: String): Instant? = try {
        OffsetDateTime.parse(value).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }
}
