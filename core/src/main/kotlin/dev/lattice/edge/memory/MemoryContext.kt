package dev.lattice.edge.memory

import dev.lattice.edge.model.EngineId
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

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
) {
    fun forEngine(id: EngineId): MemoryContextBlock = when (id) {
        EngineId.NANO -> nano
        EngineId.GEMMA, EngineId.GGUF -> local
        EngineId.OWUI -> cloud
    }
}

/**
 * Picks Memory Store records for a chat turn and renders them as one block of text (pure, deterministic).
 * Kept: active, VERIFIED, not expired, in an allowed namespace, not tagged `no-ai`. Order: tag `pinned`
 * first, then newest `updated_at`, then (namespace, key). One line per record, `- key: value`.
 */
object MemoryContext {
    const val HEADER = "Things Chi has asked you to remember (use when relevant, do not repeat back unprompted):"
    const val TAG_NO_AI = "no-ai"
    const val TAG_PINNED = "pinned"
    const val TAG_LOCAL_ONLY = "local-only"
    const val VALUE_MAX_CHARS = 200
    const val NANO_MAX_CHARS = 800
    const val LOCAL_MAX_CHARS = 2_400
    const val CLOUD_MAX_CHARS = 4_000
    val DEFAULT_NAMESPACES = listOf("user")

    fun select(records: List<MemoryRecord>, now: Instant, policy: MemoryContextPolicy = MemoryContextPolicy()): MemoryContextBlock {
        val picked = records
            .filter { it.active && it.verification.status == MemoryVerificationStatus.VERIFIED && !isExpired(it, now) }
            .filter { r -> policy.namespaces.any { ns -> r.namespace == ns || r.namespace.startsWith("$ns.") } }
            .filter { TAG_NO_AI !in it.tags }
            .filter { policy.includeLocalOnly || TAG_LOCAL_ONLY !in it.tags }
            .sortedWith(
                compareBy<MemoryRecord> { if (TAG_PINNED in it.tags) 0 else 1 }
                    .thenByDescending { parseInstant(it.updatedAt) ?: Instant.EPOCH }
                    .thenBy { it.namespace }
                    .thenBy { it.key },
            )
        val sb = StringBuilder(HEADER)
        var used = 0
        for (r in picked) {
            val line = "\n- ${r.key}: ${valueText(r)}"
            if (sb.length + line.length > policy.maxChars) break
            sb.append(line)
            used++
        }
        return if (used == 0) MemoryContextBlock("", 0, picked.size) else MemoryContextBlock(sb.toString(), used, picked.size - used)
    }

    /** The three blocks of one turn: Nano, Gemma/GGUF and Open WebUI, each at its own cap. */
    fun blocks(records: List<MemoryRecord>, now: Instant, namespaces: List<String> = DEFAULT_NAMESPACES): MemoryContextBlocks =
        MemoryContextBlocks(
            nano = select(records, now, MemoryContextPolicy(namespaces, NANO_MAX_CHARS)),
            local = select(records, now, MemoryContextPolicy(namespaces, LOCAL_MAX_CHARS)),
            cloud = select(records, now, MemoryContextPolicy(namespaces, CLOUD_MAX_CHARS, includeLocalOnly = false)),
        )

    /** A string value as is, anything else as canonical JSON; on one line, at most [VALUE_MAX_CHARS]. */
    private fun valueText(r: MemoryRecord): String {
        val v = r.value
        val raw = if (v is JsonPrimitive && v.isString) v.content else MemoryCanonicalizer.canonicalJsonString(v)
        val flat = raw.replace('\n', ' ').replace('\r', ' ')
        return if (flat.length <= VALUE_MAX_CHARS) flat else flat.take(VALUE_MAX_CHARS - 1) + "…"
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
