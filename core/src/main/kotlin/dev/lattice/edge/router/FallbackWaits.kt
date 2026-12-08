package dev.lattice.edge.router

import dev.lattice.edge.engine.GemmaBackend
import dev.lattice.edge.model.EngineId

/**
 * Per-engine first-reply waits layered over the single configured wait ([FallbackPolicy.waitMillis]).
 * Pure: the Router sees only [FallbackPolicy.waitFor]; callers decide which overrides apply.
 */
object FallbackWaits {
    /**
     * First estimate, pending a device measurement (#68): on a Pixel 10 Gemma on NPU gave no first
     * token inside the 20 s default. Replace with a measured value once NPU first-token time is known.
     */
    const val GEMMA_NPU_WAIT_MILLIS = 60_000L

    /**
     * Returns [base] with Gemma's wait raised to [GEMMA_NPU_WAIT_MILLIS] when Gemma is on a slow path:
     * [backend] is NPU, or [onCpuFallback] (the engine fell back to CPU after GPU or NPU failed to
     * initialise; CPU is known to miss the default wait). If the user's own wait is already longer,
     * the user's wait is kept (the larger of the two wins). Every other engine keeps the configured wait.
     */
    fun forGemma(base: FallbackPolicy, backend: GemmaBackend, onCpuFallback: Boolean): FallbackPolicy =
        if (backend != GemmaBackend.NPU && !onCpuFallback) base
        else base.copy(
            engineWaitMillis = base.engineWaitMillis +
                (EngineId.GEMMA to maxOf(base.waitMillis, GEMMA_NPU_WAIT_MILLIS)),
        )
}
