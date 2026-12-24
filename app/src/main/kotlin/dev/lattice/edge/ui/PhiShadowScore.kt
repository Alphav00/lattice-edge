package dev.lattice.edge.ui

import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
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

    /** No embedder on this phone, scorer closed, or nothing to compare. */
    UNAVAILABLE,

    /** The embedder threw, or gave a vector the contract does not accept. */
    ERROR,

    /** The pass ran out of time. */
    TIMEOUT,

    /** An earlier pass is still within its await window, or all bounded worker threads are saturated. */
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

private const val MAX_SHADOW_WORKERS = 2

/**
 * Bounded workers for blocking native embedding. Two daemon threads are enough for the single in-flight
 * pass plus one replacement while a timed-out native call is still draining. Combined with
 * [ShadowScorer.maxConcurrentWorkers], both thread count and in-flight work are strictly bounded so a
 * native call that ignores cancellation can never spawn unbounded threads, queue unbounded tasks, or hold
 * the UI or Gemma lane.
 */
private val ShadowWorker: CoroutineDispatcher by lazy {
    val count = AtomicInteger()
    Executors.newFixedThreadPool(MAX_SHADOW_WORKERS) { r ->
        Thread(r, "phi-shadow-${count.incrementAndGet()}").apply { isDaemon = true }
    }.asCoroutineDispatcher()
}

/**
 * Runs one shadow pass and lets nothing else feel it.
 *
 * The [mutex] guards the caller await window and is released in [finally] on completion or timeout, so
 * [ShadowStatus.SKIPPED_SHADOW_BUSY] from the mutex spans only an active await. Separate from the mutex,
 * [activeWorkers] caps concurrent worker executions at [maxConcurrentWorkers]: if all bounded worker threads
 * are already saturated draining timed-out native calls, additional passes fail fast with
 * [ShadowStatus.SKIPPED_SHADOW_BUSY] instead of queueing unboundedly on [dispatcher].
 *
 * Lifecycle ownership: the caller or screen/controller that creates a [ShadowScorer] owns its lifecycle and
 * should call [close] when tearing down to cancel [workerScope]. Late worker results after timeout are
 * discarded; late worker exceptions thrown after the caller has timed out are surfaced to [onWorkerError]
 * rather than silently swallowed in an unawaited [Deferred].
 */
internal class ShadowScorer(
    private val embedder: ShadowEmbedder,
    dispatcher: CoroutineDispatcher = ShadowWorker,
    private val timeoutMs: Long = PhiShadowContract.TIMEOUT_MS,
    private val maxConcurrentWorkers: Int = MAX_SHADOW_WORKERS,
    private val onWorkerError: (Throwable) -> Unit = { t ->
        System.err.println("ShadowScorer late worker failure: ${t.javaClass.simpleName}: ${t.message}")
    },
) : Closeable {
    private val mutex = Mutex()
    private val workerScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val activeWorkers = AtomicInteger(0)
    private val closed = AtomicBoolean(false)

    /** Number of worker slots currently occupied (including timed-out native calls still draining). */
    internal val activeWorkerCount: Int
        get() = activeWorkers.get()

    /**
     * Cancels [workerScope] and prevents further passes from starting. Any native call already blocked on
     * a worker thread drains on its daemon thread and its late result is ignored.
     */
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            workerScope.cancel()
        }
    }

    private fun tryAcquireWorkerSlot(): Boolean {
        while (true) {
            val current = activeWorkers.get()
            if (current >= maxConcurrentWorkers) return false
            if (activeWorkers.compareAndSet(current, current + 1)) return true
        }
    }

    /**
     * Scores [tileText] against [noteText] for [tileId]. Returns null when the pass is stale by the time it
     * finishes, so the caller stores nothing. It never throws and never holds the caller longer than
     * [timeoutMs]. The lane is released in [finally], so a timed-out native call cannot block later passes
     * unless all [maxConcurrentWorkers] slots are saturated.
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
        if (closed.get()) {
            return ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "shadow scorer closed")
        }
        if (!mutex.tryLock()) {
            return ShadowScore(tileId, ShadowStatus.SKIPPED_SHADOW_BUSY, null, PhiShadowContract.DIM, 0L, epoch, "an earlier pass is still running")
        }
        val started = System.nanoTime()
        var work: Deferred<ShadowScore>? = null
        val callerDone = AtomicBoolean(false)
        try {
            if (closed.get()) {
                return ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "shadow scorer closed")
            }
            if (!tryAcquireWorkerSlot()) {
                return ShadowScore(
                    tileId,
                    ShadowStatus.SKIPPED_SHADOW_BUSY,
                    null,
                    PhiShadowContract.DIM,
                    0L,
                    epoch,
                    "shadow worker pool saturated ($maxConcurrentWorkers workers draining)",
                )
            }
            val slotReleased = AtomicBoolean(false)
            fun releaseSlot() {
                if (slotReleased.compareAndSet(false, true)) {
                    activeWorkers.decrementAndGet()
                }
            }
            work = workerScope.async {
                try {
                    compute(tileId, tileText, noteText, epoch)
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    if (callerDone.get()) {
                        runCatching { onWorkerError(t) }
                    }
                    throw t
                } finally {
                    releaseSlot()
                }
            }
            work.invokeOnCompletion { releaseSlot() }
            val raw = withTimeoutOrNull(timeoutMs) { work.await() }
                ?: ShadowScore(tileId, ShadowStatus.TIMEOUT, null, PhiShadowContract.DIM, 0L, epoch, "the pass ran out of time")
            val finished = raw.copy(latencyMs = (System.nanoTime() - started) / 1_000_000L)
            return if (currentEpoch() == epoch) finished else null
        } catch (c: CancellationException) {
            if (closed.get()) {
                return ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, (System.nanoTime() - started) / 1_000_000L, epoch, "shadow scorer closed")
            }
            throw c
        } catch (t: Throwable) {
            // OutOfMemoryError and UnsatisfiedLinkError land here too: a shadow pass never takes the board down.
            val failed = ShadowScore(tileId, ShadowStatus.ERROR, null, PhiShadowContract.DIM, (System.nanoTime() - started) / 1_000_000L, epoch, t.javaClass.simpleName)
            return if (currentEpoch() == epoch) failed else null
        } finally {
            // Mark caller done before cancelling so any late exception thrown by a draining native call
            // is surfaced via onWorkerError rather than silently dropped inside an unawaited Deferred.
            callerDone.set(true)
            if (work?.isActive == true) work.cancel()
            mutex.unlock()
        }
    }

    /**
     * Runs entirely on the bounded worker, so no native call touches the caller's dispatcher.
     *
     * Note: declared `suspend` to satisfy the [ShadowEmbedder] interface, but real native embedder calls
     * block the worker thread without cooperating with coroutine cancellation. Callers must not rely on
     * cooperative cancellation inside this method.
     */
    private suspend fun compute(tileId: String, tileText: String, noteText: String, epoch: Long): ShadowScore {
        if (embedder.signature() == null) {
            return ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "no embedder on this phone")
        }
        val a = embedder.embed(PhiShadowMath.prefixed(tileText))
        val b = embedder.embed(PhiShadowMath.prefixed(noteText))
        if (a == null || b == null) {
            return ShadowScore(tileId, ShadowStatus.UNAVAILABLE, null, PhiShadowContract.DIM, 0L, epoch, "the embedder returned nothing")
        }
        if (!PhiShadowMath.isContractVector(a) || !PhiShadowMath.isContractVector(b)) {
            return ShadowScore(tileId, ShadowStatus.ERROR, null, PhiShadowContract.DIM, 0L, epoch, "a vector is not " + PhiShadowContract.DIM + "d and unit length")
        }
        val cos = PhiShadowMath.cosine(a, b)
            ?: return ShadowScore(tileId, ShadowStatus.ERROR, null, PhiShadowContract.DIM, 0L, epoch, "cosine is undefined for these vectors")
        return ShadowScore(tileId, ShadowStatus.OK, cos, PhiShadowContract.DIM, 0L, epoch, null)
    }
}
