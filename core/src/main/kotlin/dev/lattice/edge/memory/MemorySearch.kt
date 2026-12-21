package dev.lattice.edge.memory

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.sqrt

/** One stored embedding: the vector of a record's [MemorySearch.docText], made by model [stamp]. */
class MemoryVector(val stamp: String, val values: FloatArray)

/**
 * Semantic search over Memory Store records: pure rules, no model and no Android. A record is embedded
 * once, when it is new or changed ([stale]); a turn embeds only the question and compares it with the
 * stored vectors ([relevance]). Nothing here runs between turns.
 *
 * The index is a cache of derived data. It can be deleted at any time: the next turn rebuilds it, and
 * until then (or when no embedding model is on the phone) the memory block keeps its newest-first order.
 */
object MemorySearch {
    /**
     * Records at or above this cosine similarity to the question move ahead of the newest-first order.
     * Measured with the public EmbeddingGemma-300m weights (scripts/memory_search_eval.py, 17 records,
     * pages and reactions, 20 questions): 0.30 keeps 88% of true matches with 2 false hits in 324 pairs.
     */
    const val MIN_SCORE = 0.30f

    /** Records embedded per turn at most, so a large import is indexed over several turns, not one long wait. */
    const val MAX_INDEX_PER_TURN = 24

    /** The longest wait for the question's embedding before the turn goes on without search. */
    const val QUERY_TIMEOUT_MS = 1_500L

    /** The longest wait for one turn's indexing work. */
    const val INDEX_TIMEOUT_MS = 4_000L

    /** Characters of a question or record text handed to the embedding model. */
    const val MAX_TEXT_CHARS = 600

    /** Vectors kept at most; the newest records win. */
    const val MAX_VECTORS = 2_000

    private const val MAGIC = 0x4C454D56 // "LEMV"
    private const val FORMAT = 1
    private const val MAX_DIM = 4_096

    /**
     * The text embedded for [record], cut to [MAX_TEXT_CHARS]: a wiki page as "title: body", a lexicon
     * entry as "emoji = meaning", any other record as its block line without the bullet.
     */
    fun docText(record: MemoryRecord): String {
        MemoryWiki.pageOf(record)?.let { return cutText("${it.title}: ${it.body}") }
        if (record.namespace == EmojiLexicon.NAMESPACE) {
            EmojiLexicon.entryOf(record)?.let { return cutText("${it.emoji} = ${it.meaning}") }
        }
        val value = (record.value as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            ?: MemoryCanonicalizer.canonicalJsonString(record.value)
        return cutText("${record.key}: $value")
    }

    /** The title handed to the embedding model with [docText]: a page's title, an entry's emoji, else the key. */
    fun titleOf(record: MemoryRecord): String =
        cutText(MemoryWiki.pageOf(record)?.title ?: record.key)

    /** [text] on one line, trimmed, at most [MAX_TEXT_CHARS]; never splits a surrogate pair. */
    fun cutText(text: String): String {
        val flat = text.replace('\n', ' ').replace('\r', ' ').trim()
        if (flat.length <= MAX_TEXT_CHARS) return flat
        var end = MAX_TEXT_CHARS
        if (Character.isHighSurrogate(flat[end - 1])) end -= 1
        return flat.substring(0, end).trimEnd()
    }

    /**
     * What a stored vector must match to be current: the embedding model ([signature], with its output
     * size) and the record's content hash. A changed value, key, tag or model makes the vector stale.
     */
    fun stamp(record: MemoryRecord, signature: String): String = "$signature|${record.provenance.stateHash}"

    /** Records of [records] with no current vector in [index], in the given order, at most [limit]. */
    fun stale(records: List<MemoryRecord>, index: Map<String, MemoryVector>, signature: String, limit: Int = MAX_INDEX_PER_TURN): List<MemoryRecord> =
        records.asSequence().filter { index[it.recordId]?.stamp != stamp(it, signature) }.take(limit.coerceAtLeast(0)).toList()

    /** [index] without vectors of records that are gone, cut to [MAX_VECTORS] (kept in [records] order). */
    fun prune(records: List<MemoryRecord>, index: Map<String, MemoryVector>): Map<String, MemoryVector> {
        val out = LinkedHashMap<String, MemoryVector>()
        for (r in records) {
            if (out.size >= MAX_VECTORS) break
            index[r.recordId]?.let { out[r.recordId] = it }
        }
        return out
    }

    /** Cosine similarity in -1..1; 0 for empty, unequal-length or zero vectors, and for any non-finite result. */
    fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.isEmpty() || a.size != b.size) return 0f
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i].toDouble() * b[i]
            na += a[i].toDouble() * a[i]
            nb += b[i].toDouble() * b[i]
        }
        if (na <= 0.0 || nb <= 0.0) return 0f
        val c = (dot / (sqrt(na) * sqrt(nb))).toFloat()
        return if (c.isNaN() || c.isInfinite()) 0f else c.coerceIn(-1f, 1f)
    }

    /**
     * Score per record id for the records of [records] that have a current vector. Stale vectors are
     * left out, so an edited record is never ranked by its old text.
     */
    fun relevance(records: List<MemoryRecord>, index: Map<String, MemoryVector>, signature: String, query: FloatArray): Map<String, Float> {
        val out = HashMap<String, Float>()
        for (r in records) {
            val v = index[r.recordId] ?: continue
            if (v.stamp != stamp(r, signature)) continue
            out[r.recordId] = cosine(query, v.values)
        }
        return out
    }

    /**
     * [picked] (already pinned first, then newest) with the records that match the question moved up.
     * Pinned records stay first and in their order. After them come records scoring at least
     * [minScore], best first; the rest follow in their old order. A null or empty [relevance] changes nothing.
     */
    fun rerank(picked: List<MemoryRecord>, relevance: Map<String, Float>?, isPinned: (MemoryRecord) -> Boolean, minScore: Float = MIN_SCORE): List<MemoryRecord> =
        rerankBy(picked, relevance, { it.recordId }, isPinned, minScore)

    /** [rerank] for any item that stands for one record ([idOf]): wiki pages and lexicon entries. */
    fun <T> rerankBy(picked: List<T>, relevance: Map<String, Float>?, idOf: (T) -> String, isPinned: (T) -> Boolean, minScore: Float = MIN_SCORE): List<T> {
        if (relevance.isNullOrEmpty()) return picked
        val pinned = picked.filter(isPinned)
        val rest = picked.filterNot(isPinned)
        val hits = rest.withIndex()
            .filter { (relevance[idOf(it.value)] ?: Float.NEGATIVE_INFINITY) >= minScore }
            .sortedWith(compareByDescending<IndexedValue<T>> { relevance.getValue(idOf(it.value)) }.thenBy { it.index })
            .map { it.value }
        if (hits.isEmpty()) return picked
        val hitIds = hits.mapTo(HashSet()) { idOf(it) }
        return pinned + hits + rest.filterNot { idOf(it) in hitIds }
    }

    /** The index as bytes for the cache file. */
    fun encode(index: Map<String, MemoryVector>): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(FORMAT)
            out.writeInt(index.size)
            for ((id, v) in index) {
                out.writeUTF(id)
                out.writeUTF(v.stamp)
                out.writeInt(v.values.size)
                for (f in v.values) out.writeFloat(f)
            }
        }
        return bytes.toByteArray()
    }

    /** The index read back from [bytes]; empty for anything that is not a whole, well-formed cache file. */
    fun decode(bytes: ByteArray): Map<String, MemoryVector> = try {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readInt() != MAGIC || input.readInt() != FORMAT) return emptyMap()
            val count = input.readInt()
            if (count < 0 || count > MAX_VECTORS) return emptyMap()
            val out = LinkedHashMap<String, MemoryVector>()
            repeat(count) {
                val id = input.readUTF()
                val stamp = input.readUTF()
                val dim = input.readInt()
                if (dim <= 0 || dim > MAX_DIM) return emptyMap()
                val values = FloatArray(dim) { input.readFloat() }
                out[id] = MemoryVector(stamp, values)
            }
            out
        }
    } catch (e: java.io.IOException) {
        emptyMap()
    }
}
