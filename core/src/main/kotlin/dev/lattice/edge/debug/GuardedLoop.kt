package dev.lattice.edge.debug

import kotlinx.coroutines.delay
import kotlin.coroutines.cancellation.CancellationException

/**
 * Runs [body] again and again for as long as the calling coroutine lives (hardening H7). A failed pass is
 * reported through [report] (the app sends it to Status > Debug) and retried after [retryMs]; it never ends
 * the loop and never escapes into a scope where it would crash the app. Cancellation ends the loop at once.
 * [body] does its own waiting between passes.
 */
suspend fun guardedLoop(
    name: String,
    report: (String) -> Unit,
    retryMs: Long = DEFAULT_RETRY_MS,
    body: suspend () -> Unit,
): Nothing {
    while (true) {
        try {
            body()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            runCatching { report("$name failed: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(MAX_MESSAGE)}") }
            delay(retryMs)
        }
    }
}

/** A failing pass waits this long before the next, so a loop that fails at once cannot spin. */
const val DEFAULT_RETRY_MS = 5_000L

private const val MAX_MESSAGE = 160
