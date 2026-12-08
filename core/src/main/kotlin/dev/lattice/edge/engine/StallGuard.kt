package dev.lattice.edge.engine

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Thrown by [stallGuard] when a stream stops producing. Deliberately not a CancellationException,
 * so a stall is never mistaken for the collector being cancelled.
 */
class StreamStalledException(val kind: Kind, val afterMs: Long) : Exception("Stream stalled ($kind) after $afterMs ms") {
    enum class Kind { FIRST, IDLE, TOTAL }
}

/**
 * Re-emits the upstream items and fails with [StreamStalledException] when it stalls: no first item
 * within [firstMs] (FIRST), no next item within [idleMs] of the previous one (IDLE), or [totalMs]
 * elapsed since collection began (TOTAL). A stream that keeps producing is never cut off before
 * [totalMs]. The upstream is cancelled when the guard throws. Upstream errors, normal completion and
 * cancellation of the collector pass through unchanged. [now] is a clock in milliseconds.
 */
fun <T> Flow<T>.stallGuard(firstMs: Long, idleMs: Long, totalMs: Long, now: () -> Long): Flow<T> {
    val upstream = this
    return flow {
        val start = now()
        coroutineScope {
            val channel = upstream.produceIn(this)
            var gotFirst = false
            try {
                while (true) {
                    val totalLeft = totalMs - (now() - start)
                    if (totalLeft <= 0L) throw StreamStalledException(StreamStalledException.Kind.TOTAL, now() - start)
                    val phaseMs = if (gotFirst) idleMs else firstMs
                    val totalWins = totalLeft <= phaseMs
                    val waitMs = if (totalWins) totalLeft else phaseMs
                    val result = withTimeoutOrNull(waitMs) { channel.receiveCatching() }
                    if (result == null) {
                        val kind = when {
                            totalWins -> StreamStalledException.Kind.TOTAL
                            gotFirst -> StreamStalledException.Kind.IDLE
                            else -> StreamStalledException.Kind.FIRST
                        }
                        throw StreamStalledException(kind, now() - start)
                    }
                    if (result.isClosed) {
                        val cause = result.exceptionOrNull()
                        if (cause != null) throw cause
                        break
                    }
                    gotFirst = true
                    emit(result.getOrThrow())
                }
            } finally {
                channel.cancel()
            }
        }
    }
}
