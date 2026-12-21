package dev.lattice.edge.screen

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lends a picture (a bitmap) to an on-device model call and frees it only when nobody can still be reading it.
 *
 * Gemini audit (Features phase 2, Decide reason): the model runtime keeps reading the bitmap on its own
 * threads after our coroutine stops waiting. Freeing it in a `finally` after a timeout or a cancel can free
 * it under a live read. So: [release] runs when [block] finished (with a result, null, or an ordinary
 * error); after a timeout or a cancel it does NOT run and the picture is left to the garbage collector.
 */
object PictureLease {
    /** What happened to one lent picture; for the debug log and for tests. */
    enum class End { FINISHED, FAILED, TIMED_OUT, CANCELLED }

    suspend fun <T : Any> describe(
        timeoutMs: Long,
        release: () -> Unit,
        onEnd: (End) -> Unit = {},
        block: suspend () -> T?,
    ): T? {
        var finished = false
        val out = try {
            withTimeoutOrNull(timeoutMs) { block().also { finished = true } }
        } catch (e: CancellationException) {
            onEnd(End.CANCELLED)
            throw e
        } catch (e: Exception) {
            // The call ended (it threw), so nothing reads the picture any more.
            release()
            onEnd(End.FAILED)
            return null
        }
        if (finished) {
            release()
            onEnd(End.FINISHED)
        } else {
            onEnd(End.TIMED_OUT)
        }
        return out
    }
}
