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
    /** False for a block that leaves the phone: records tagged [MemoryContext.TAG_LOCAL_ONLY] are left out. */
    val includeLocalOnly: Boolean = true,
) {
    init {
        require(maxChars > 0) { "maxChars must be positive" }
    }
}

/** Rendered memory text for one destination. [text] is empty when [used] is 0. */
data class MemoryContextBlock(
    val text: String,
    /** Records in [text]. */
    val used: Int,
    /** Records that were selected but did not fit in the character cap. */
    val omitted: Int,
) {
    val isEmpty: Boolean get() = used == 0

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
    /** The same selection without `local-only` records, for Open WebUI. */
    val cloud: MemoryContextBlock,
    /**
     * Values of the selected `local-only` records (as rendered, at least [MemoryContext.REDACT_MIN_CHARS]
     * long), whether or not they fit a block. The Router masks them in every message it sends to Open
     * WebUI, so an earlier on-device reply that quoted one does not carry it there (see [redact]).
     */
    val localOnlyValues: Set<String> = emptySet(),
) {
    fun forEngine(id: EngineId): MemoryContextBlock = when (id) {
        EngineId.NANO -> nano
        EngineId.GEMMA, EngineId.GGUF -> local
        EngineId.OWUI -> cloud
    }

    /** [text] with every [localOnlyValues] entry (any case) replaced by [MemoryContext.REDACTED]; longest first. */
    fun redact(text: String): String {
        if (localOnlyValues.isEmpty()) return text
        var out = text
        for (v in localOnlyValues.sortedByDescending { it.length }) {
            if (out.contains(v, ignoreCase = true)) out = out.replace(v, MemoryContext.REDACTED, ignoreCase = true)
        }
        return out
    }
}

/**
 * Picks Memory Store records for a chat turn and renders them as one block of text (pure, deterministic).
 * Kept: active, VERIFIED, not expired, in an allowed namespace, not tagged `no-ai`. Order: tag `pinned`
 * first, then newest `updated_at`, then (namespace, key). One line per record, `- key: value`.
 * Tags match after [normTag] (case, `_` and spaces ignored), so `Local_Only` counts as `local-only`.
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
    const val REDACTED = "[local-only memory]"
    const val NANO_MAX_CHARS = 800
    const val LOCAL_MAX_CHARS = 2_400
    const val CLOUD_MAX_CHARS = 4_000
    val DEFAULT_NAMESPACES = listOf("user")

    fun select(records: List<MemoryRecord>, now: Instant, policy: MemoryContextPolicy = MemoryContextPolicy()): MemoryContextBlock =
        render(pick(records, now, policy.namespaces).filter { policy.includeLocalOnly || !isLocalOnly(it) }, policy.maxChars)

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

    private fun render(picked: List<MemoryRecord>, maxChars: Int): MemoryContextBlock {
        val sb = StringBuilder(HEADER)
        var used = 0
        for (r in picked) {
            val line = "\n- ${keyText(r)}: ${valueText(r)}"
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

    /** The three blocks of one turn: Nano, Gemma/GGUF and Open WebUI, each at its own cap. */
    fun blocks(records: List<MemoryRecord>, now: Instant, namespaces: List<String> = DEFAULT_NAMESPACES): MemoryContextBlocks {
        val picked = pick(records, now, namespaces)
        val localOnly = picked.filter { isLocalOnly(it) }
        return MemoryContextBlocks(
            nano = render(picked, NANO_MAX_CHARS),
            local = render(picked, LOCAL_MAX_CHARS),
            cloud = render(picked.filter { !isLocalOnly(it) }, CLOUD_MAX_CHARS),
            localOnlyValues = localOnly.flatMap { r ->
                // The whole value, and the cut form a block shows when it is long.
                listOf(flatValue(r), valueText(r).removeSuffix("…")).map { it.trim() }
            }.filter { it.length >= REDACT_MIN_CHARS }.toSet(),
        )
    }

    /** A string value as is, anything else as canonical JSON, on one line. */
    private fun flatValue(r: MemoryRecord): String {
        val v = r.value
        val raw = if (v is JsonPrimitive && v.isString) v.content else MemoryCanonicalizer.canonicalJsonString(v)
        return flatten(raw)
    }

    /** [flatValue] at most [VALUE_MAX_CHARS]. */
    private fun valueText(r: MemoryRecord): String = cut(flatValue(r), VALUE_MAX_CHARS)

    /** The key on one line, at most [KEY_MAX_CHARS] (an imported key can hold line breaks). */
    private fun keyText(r: MemoryRecord): String = cut(flatten(r.key).trim(), KEY_MAX_CHARS)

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
