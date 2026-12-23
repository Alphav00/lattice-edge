package dev.lattice.edge.ui

import dev.lattice.edge.data.memory.MemoryEmbedder
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The R2 shadow contract (Chi, locked 2026-12-21): one read-only similarity score between a tile and the
 * note the on-phone model drafted for it. Nothing in this file may change a draft, a tile, or an Accept
 * or a Reject, and nothing here may wait on the chat model.
 */
internal object PhiShadowContract {
    /** The MRL output size asked of the embedder. A vector of any other size is refused, never reshaped. */
    const val DIM = 256

    /** The trained prefix, the same on both sides, because the pair is two peer texts. */
    const val PREFIX = "task: sentence similarity | query: "

    /** A pass that takes longer than this is reported as TIMEOUT; the draft never waits for it. */
    const val TIMEOUT_MS = 5_000L

    /** How far from unit length a vector may be and still count as normalized. */
    const val NORM_TOLERANCE = 0.01f
}

/** How one shadow pass ended. None of these may change what the board shows or stores. */
internal enum class ShadowStatus {
    /** A cosine was computed. */
    OK,

    /** No embedder on this phone, or nothing to compare. */
    UNAVAILABLE,

    /** The embedder threw, or gave a vector the contract does not accept. */
    ERROR,

    /** The pass ran out of time. */
    TIMEOUT,

    /** An earlier pass was still draining its native call, so this one never started. */
    SKIPPED_SHADOW_BUSY,
}

/** One finished shadow pass. Immutable: it is read and never written back into anything. */
internal data class ShadowScore(
    val tileId: String,
    val status: ShadowStatus,
    val cosine: Float?,
    val dim: Int,
    val latencyMs: Long,
    val epoch: Long,
    val detail: String?,
)

/** The one seam the scorer talks to. A JVM test gives it a deterministic fake; the phone gives it LiteRT-LM. */
internal interface ShadowEmbedder {
    /** What would produce the vectors, or null when nothing on this phone can embed. */
    suspend fun signature(): String?

    /** One L2-normalized vector of [PhiShadowContract.DIM] floats, or null when nothing ran. */
    suspend fun embed(text: String): FloatArray?
}

/** The default: nothing can embed, so every pass is UNAVAILABLE and the draft never notices. */
internal object UnavailableShadowEmbedder : ShadowEmbedder {
    override suspend fun signature(): String? = null
    override suspend fun embed(text: String): FloatArray? = null
}

/**
 * Adapts the app's existing AICore-backed [MemoryEmbedder] (`AppGraph.memoryEmbedder`, EmbeddingGemma 2 via
 * ML Kit GenAI Embeddings) to [ShadowEmbedder]. Never triggers a download, pairs the active dimension with
 * the model signature, and L2-normalizes MRL-truncated [PhiShadowContract.DIM] vectors. Returns null on any
 * unavailability or malformed vector so callers cleanly fall back to [ShadowStatus.UNAVAILABLE].
 */
internal class MemoryShadowEmbedder(
    private val delegate: MemoryEmbedder,
    private val dim: Int = PhiShadowContract.DIM,
) : ShadowEmbedder {
    override suspend fun signature(): String? =
        delegate.signature()?.takeIf { it.isNotBlank() }?.let { "$it@$dim" }

    override suspend fun embed(text: String): FloatArray? {
        val raw = delegate.embed(text, title = null) ?: return null
        if (raw.size < dim) return null
        val slice = if (raw.size == dim) raw else raw.copyOf(dim)
        var sumSq = 0.0
        for (v in slice) {
            if (!v.isFinite()) return null
            sumSq += v.toDouble() * v.toDouble()
        }
        if (sumSq == 0.0) return null
        val norm = sqrt(sumSq).toFloat()
        return FloatArray(dim) { i -> slice[i] / norm }
    }
}

/** The contract's pure parts: what is sent to the embedder, and how two vectors become one score. */
internal object PhiShadowMath {
    /** The tile's own words: its title and sub, then its current note when it has one. */
    fun tileText(title: String, sub: String, note: String): String = buildString {
        append(title.trim())
        if (sub.isNotBlank()) append(" — ").append(sub.trim())
        if (note.isNotBlank()) append("\nnote: ").append(note.trim())
    }

    /** The locked prefix in front of one trimmed text. */
    fun prefixed(text: String): String = PhiShadowContract.PREFIX + text.trim()

    /** True when [vector] is exactly [PhiShadowContract.DIM] long and unit length. */
    fun isContractVector(vector: FloatArray): Boolean {
        if (vector.size != PhiShadowContract.DIM) return false
        var sum = 0.0
        for (v in vector) sum += v.toDouble() * v.toDouble()
        return abs(sqrt(sum) - 1.0) <= PhiShadowContract.NORM_TOLERANCE
    }

    /** Cosine of two same-length vectors; null when the sizes differ or one of them is all zeros. */
    fun cosine(a: FloatArray, b: FloatArray): Float? {
        if (a.size != b.size || a.isEmpty()) return null
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            na += x * x
            nb += y * y
        }
        if (na == 0.0 || nb == 0.0) return null
        return (dot / (sqrt(na) * sqrt(nb))).toFloat()
    }
}

/**
 * Runs one shadow pass and lets nothing else feel it.
 *
 * The [mutex] is the single lane: while a pass is still draining a native call, the next one is reported as
 * [ShadowStatus.SKIPPED_SHADOW_BUSY] instead of queueing behind it. A pass whose epoch is no longer the
 * caller's current one is dropped, so a late answer never lands on a newer turn.
 */
internal class ShadowScorer(
    private val embedder: ShadowEmbedder,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val timeoutMs: Long = PhiShadowContract.TIMEOUT_MS,
) {
    private val mutex = Mutex()

    /**
     * Scores [tileText] against [noteText] for [tileId]. Returns null when the pass is stale by the time it
     * finishes, so the caller stores nothing. It never throws and never holds the caller longer than
     * [timeoutMs]; a native call that ignores cancellation keeps the lane busy and the next pass skips.
     */
    suspend fun score(
        tileId: String,
        tileText: String,
        noteText: String,
        epoch: Long,
        currentEpoch: () -> Long,
    ): ShadowScore? {
        if (tileText.isBlank() || noteText.isBlank()) {
            return ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "nothing to compare")
        }
        if (!mutex.tryLock()) {
            return ShadowScore(tileId, ShadowStatus.SKIPPED_SHADOW_BUSY, null, PhiShadowContract.DIM, 0L, epoch, "an earlier pass is still running")
        }
        val started = System.nanoTime()
        try {
            val raw = withContext(dispatcher) {
                withTimeoutOrNull(timeoutMs) {
                    if (embedder.signature() == null) {
                        return@withTimeoutOrNull ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "no embedder on this phone")
                    }
                    val a = embedder.embed(PhiShadowMath.prefixed(tileText))
                    val b = embedder.embed(PhiShadowMath.prefixed(noteText))
                    if (a == null || b == null) {
                        return@withTimeoutOrNull ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "the embedder returned nothing")
                    }
                    if (!PhiShadowMath.isContractVector(a) || !PhiShadowMath.isContractVector(b)) {
                        return@withTimeoutOrNull ShadowScore(tileId, ShadowStatus.ERROR, null, PhiShadowContract.DIM, 0L, epoch, "a vector is not " + PhiShadowContract.DIM + "d and unit length")
                    }
                    val cos = PhiShadowMath.cosine(a, b)
                        ?: return@withTimeoutOrNull ShadowScore(tileId, ShadowStatus.ERROR, null, PhiShadowContract.DIM, 0L, epoch, "cosine is undefined for these vectors")
                    ShadowScore(tileId, ShadowStatus.OK, cos, PhiShadowContract.DIM, 0L, epoch, null)
                } ?: ShadowScore(tileId, ShadowStatus.TIMEOUT, null, PhiShadowContract.DIM, 0L, epoch, "the pass ran out of time")
            }
            val finished = raw.copy(latencyMs = (System.nanoTime() - started) / 1_000_000L)
            return if (currentEpoch() == epoch) finished else null
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // OutOfMemoryError and UnsatisfiedLinkError land here too: a shadow pass never takes the board down.
            val failed = ShadowScore(tileId, ShadowStatus.ERROR, null, PhiShadowContract.DIM, (System.nanoTime() - started) / 1_000_000L, epoch, t.javaClass.simpleName)
            return if (currentEpoch() == epoch) failed else null
        } finally {
            mutex.unlock()
        }
    }
}
