package dev.lattice.edge.data.memory

import dev.lattice.edge.debug.DebugLog
import dev.lattice.edge.memory.MemoryContext
import dev.lattice.edge.memory.MemoryRecord
import dev.lattice.edge.memory.MemorySearch
import dev.lattice.edge.memory.MemoryVector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Turns text into a vector with an embedding model on this phone. Nothing leaves the phone. */
interface MemoryEmbedder {
    /** The model's identity (a changed one makes every stored vector stale), or null when none can be used now. */
    suspend fun signature(): String?

    /** The vector of [text]: a question when [title] is null, otherwise a record with that title. Null on failure. */
    suspend fun embed(text: String, title: String?): FloatArray?
}

/**
 * Semantic search for the chat memory block (rules in [MemorySearch]). A turn embeds the question and
 * compares it with the vectors already stored; records that are new or changed are embedded after the
 * turn, in [scope], at most [MemorySearch.MAX_INDEX_PER_TURN] at a time. Nothing runs between turns.
 *
 * The vectors live in [file], a cache that can be deleted at any time. Every failure (no model, a
 * timeout, a damaged file) ends in null, and the memory block keeps its newest-first order. The Debug
 * panel and [status] get counts and model names only, never memory or question text.
 */
class MemorySearchIndex(
    private val file: File,
    private val embedder: MemoryEmbedder,
    private val scope: CoroutineScope,
    private val debugLog: DebugLog? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) {
    private val mutex = Mutex()
    private var index: Map<String, MemoryVector>? = null
    private val indexing = AtomicBoolean(false)

    @Volatile private var missUntilMs = 0L
    private val _status = MutableStateFlow("Not used yet (runs on the next chat turn with memory on)")

    /** One plain line for Status > Debug. */
    val status: StateFlow<String> = _status

    /**
     * Record id to similarity with [question], or null when search cannot run this turn. The whole
     * call, finding the model included, is over within [MemorySearch.QUERY_TIMEOUT_MS].
     */
    suspend fun relevance(records: List<MemoryRecord>, question: String, now: Instant): Map<String, Float>? {
        val text = MemorySearch.cutText(question)
        if (text.isEmpty()) return null
        return try {
            var finished = false
            val scores = withTimeoutOrNull(MemorySearch.QUERY_TIMEOUT_MS) { score(records, text, now).also { finished = true } }
            if (!finished) {
                _status.value = "On, but the phone's embedding model did not answer in time: newest memories first this turn"
                debugLog?.add("memory", detail = "search: timed out")
            }
            scores
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _status.value = "Off after an error (${e.javaClass.simpleName}): newest memories first"
            debugLog?.add("memory", detail = "search failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** The scores for one turn, or null (with [status] saying why) when the model or the question's vector is missing. */
    private suspend fun score(records: List<MemoryRecord>, text: String, now: Instant): Map<String, Float>? {
        val eligible = MemoryContext.searchable(records, now)
        if (eligible.isEmpty()) return null
        val signature = signatureOrNull()
        if (signature == null) {
            _status.value = "Off: no embedding model on this phone, newest memories first"
            return null
        }
        val current = mutex.withLock { load() }
        val stale = MemorySearch.stale(eligible, current, signature, limit = Int.MAX_VALUE).size
        if (stale > 0) indexLater(eligible, signature)
        val query = embedder.embed(text, title = null)
        if (query == null) {
            _status.value = "On, but the question could not be embedded: newest memories first this turn"
            debugLog?.add("memory", detail = "search: question not embedded")
            return null
        }
        val scores = MemorySearch.relevance(eligible, current, signature, query)
        val hits = scores.values.count { it >= MemorySearch.MIN_SCORE }
        val top = String.format(Locale.ROOT, "%.2f", scores.values.maxOrNull() ?: 0f)
        _status.value = "On: $signature, ${eligible.size - stale} of ${eligible.size} memories, pages and reactions indexed, " +
            "$hits matched the last question (best score $top, bar ${MemorySearch.MIN_SCORE})"
        debugLog?.add("memory", detail = "search: ${scores.size} scored, $hits matched, top $top, $stale to index")
        return scores
    }

    /** The model's signature; after a miss the model is not looked for again for [MISS_RETRY_MS]. */
    private suspend fun signatureOrNull(): String? {
        val nowMs = clockMs()
        if (nowMs < missUntilMs) return null
        return embedder.signature().also { if (it == null) missUntilMs = nowMs + MISS_RETRY_MS }
    }

    /** Embeds a bounded batch of new or changed records after the turn; one batch at a time. */
    private fun indexLater(eligible: List<MemoryRecord>, signature: String) {
        if (!indexing.compareAndSet(false, true)) return
        scope.launch {
            try {
                var added = 0
                withTimeoutOrNull(MemorySearch.INDEX_TIMEOUT_MS) {
                    val todo = mutex.withLock { MemorySearch.stale(eligible, load(), signature) }
                    for (r in todo) {
                        val vector = embedder.embed(MemorySearch.docText(r), title = MemorySearch.titleOf(r)) ?: continue
                        mutex.withLock { index = load() + (r.recordId to MemoryVector(MemorySearch.stamp(r, signature), vector)) }
                        added++
                    }
                }
                if (added > 0) {
                    mutex.withLock {
                        val pruned = MemorySearch.prune(eligible, load())
                        index = pruned
                        save(pruned)
                    }
                    debugLog?.add("memory", detail = "search: indexed $added")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                debugLog?.add("memory", detail = "search index failed: ${e.javaClass.simpleName}")
            } finally {
                indexing.set(false)
            }
        }
    }

    /** The index, read from [file] once. Call with [mutex] held. */
    private suspend fun load(): Map<String, MemoryVector> = index ?: withContext(io) {
        runCatching { if (file.isFile) MemorySearch.decode(file.readBytes()) else emptyMap() }.getOrDefault(emptyMap())
    }.also { index = it }

    /** Writes the index to a temporary file, then renames it over [file]. Call with [mutex] held. */
    private suspend fun save(value: Map<String, MemoryVector>) = withContext(io) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(MemorySearch.encode(value))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private companion object {
        /** How long a missing embedding model is taken as still missing. */
        const val MISS_RETRY_MS = 60_000L
    }
}
