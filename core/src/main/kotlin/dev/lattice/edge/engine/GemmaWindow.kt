package dev.lattice.edge.engine

import kotlinx.coroutines.CancellationException

/**
 * The LiteRT-LM window ladder (PR 249 M1): Gemma first tries [FULL] tokens and, if that init fails,
 * retries once at [REDUCED] on the same backend before the caller moves to another backend or records
 * an NPU failure. A model or backend that cannot hold the larger KV cache still loads, at the smaller window.
 */
object GemmaWindow {
    const val FULL = 8192
    const val REDUCED = 4096
    val LADDER: List<Int> = listOf(FULL, REDUCED)

    /** The window before a load proves the real one: the smaller rung, so the first fit never overflows. */
    const val UNLOADED = REDUCED

    /**
     * The turn budget for [loadedWindow]. The engine passes the window it actually got, not [FULL]:
     * after a reduced load, a budget built on [FULL] can exceed the model's real context.
     */
    fun turnWindow(loadedWindow: Int, maxTokens: Int?): ContextBudget.Window =
        ContextBudget.windowFor(loadedWindow, maxTokens)

    /** What loaded and at which window. */
    data class Loaded<T>(val value: T, val window: Int)

    /**
     * Calls [attempt] with each window in [ladder] until one succeeds. A cancellation is rethrown at once.
     * When every window fails, the last failure is thrown with the earlier ones added as suppressed, so the
     * caller classifies the failure at the smallest window, not the one the larger window caused.
     */
    fun <T> load(ladder: List<Int> = LADDER, attempt: (Int) -> T): Loaded<T> {
        require(ladder.isNotEmpty()) { "ladder must not be empty" }
        val failures = mutableListOf<Throwable>()
        for (window in ladder) {
            try {
                return Loaded(attempt(window), window)
            } catch (t: Throwable) {
                if (t is CancellationException) throw t
                failures += t
            }
        }
        val last = failures.last()
        failures.dropLast(1).forEach { if (it !== last) last.addSuppressed(it) }
        throw last
    }
}
